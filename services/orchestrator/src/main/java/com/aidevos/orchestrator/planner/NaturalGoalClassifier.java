package com.aidevos.orchestrator.planner;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.aidevos.orchestrator.taskcenter.ExecutionMode;

/**
 * Rule-based classification of a natural language goal into deterministic
 * step intents. No NLP framework: simple, stable, explainable keyword rules.
 *
 * The goal only proposes steps; the backend still enforces the tool allowlist,
 * workspace boundary and execution limits at validation/execution time.
 * Anything unrecognized falls back to a single AI_STEP.
 */
public final class NaturalGoalClassifier {

	public enum Kind {
		AI,
		TOOL,
		HUMAN_GATE
	}

	public record StepIntent(Kind kind, String toolName, String command) {
	}

	private record Candidate(String keyword, Kind kind, String toolName, String command,
			boolean wordBoundary) {
	}

	private record Matched(StepIntent intent, int index, String keyword) {
	}

	private static final List<Candidate> CANDIDATES = List.of(
		new Candidate("git status", Kind.TOOL, "git", "status", false),
		new Candidate("git diff --check", Kind.TOOL, "validation", "diff_check", false),
		new Candidate("git diff", Kind.TOOL, "git", "diff", false),
		new Candidate("git log", Kind.TOOL, "git", "log", false),
		new Candidate("git branch", Kind.TOOL, "git", "branch", false),
		new Candidate("git rev-parse", Kind.TOOL, "git", "rev-parse", false),
		new Candidate("current head", Kind.TOOL, "git", "rev-parse", false),
		new Candidate("git head", Kind.TOOL, "git", "rev-parse", false),
		new Candidate("编译", Kind.TOOL, "maven", "compile", false),
		new Candidate("compile", Kind.TOOL, "maven", "compile", true),
		new Candidate("单元测试", Kind.TOOL, "maven", "test", false),
		new Candidate("unit test", Kind.TOOL, "maven", "test", false),
		new Candidate("测试", Kind.TOOL, "maven", "test", false),
		new Candidate("test", Kind.TOOL, "maven", "test", true),
		new Candidate("npm build", Kind.TOOL, "npm", "build", false),
		new Candidate("npm test", Kind.TOOL, "npm", "test", false),
		new Candidate("pnpm build", Kind.TOOL, "npm", "build", false),
		new Candidate("pnpm test", Kind.TOOL, "npm", "test", false),
		new Candidate("前端构建", Kind.TOOL, "npm", "build", false),
		new Candidate("前端 build", Kind.TOOL, "npm", "build", false),
		new Candidate("build 前端", Kind.TOOL, "npm", "build", false),
		new Candidate("health", Kind.TOOL, "http", "health", true),
		new Candidate("readiness", Kind.TOOL, "http", "health", true),
		new Candidate("健康检查", Kind.TOOL, "http", "health", false),
		new Candidate("curl", Kind.TOOL, "http", "health", true),
		new Candidate("检查文件", Kind.TOOL, "fs", "exists", false),
		new Candidate("文件是否存在", Kind.TOOL, "fs", "exists", false),
		new Candidate("检查目录", Kind.TOOL, "fs", "exists", false),
		new Candidate("目录是否存在", Kind.TOOL, "fs", "exists", false),
		new Candidate("file exists", Kind.TOOL, "fs", "exists", false),
		new Candidate("是否存在", Kind.TOOL, "fs", "exists", false),
		// TOOL-FIRST-CODE-NAVIGATION-V1：代码导航类确定性操作。
		// 明确动作词（列出/读取/搜索/查找）→ 对应 fs.list / fs.read / search / find；
		// “分析/解释/根因”类推理目标不匹配这些词，保持 AI_STEP。
		new Candidate("列出目录", Kind.TOOL, "fs", "list", false),
		new Candidate("list directory", Kind.TOOL, "fs", "list", false),
		new Candidate("list files", Kind.TOOL, "fs", "list", false),
		new Candidate("列出", Kind.TOOL, "fs", "list", false),
		new Candidate("读取文件", Kind.TOOL, "fs", "read", false),
		new Candidate("read file", Kind.TOOL, "fs", "read", false),
		new Candidate("读取", Kind.TOOL, "fs", "read", false),
		new Candidate("搜索", Kind.TOOL, "search", "search", false),
		new Candidate("grep", Kind.TOOL, "search", "search", true),
		new Candidate("search", Kind.TOOL, "search", "search", true),
		new Candidate("查找文件", Kind.TOOL, "search", "find", false),
		new Candidate("find file", Kind.TOOL, "search", "find", false),
		new Candidate("find files", Kind.TOOL, "search", "find", false),
		new Candidate("查找", Kind.TOOL, "search", "find", false),
		new Candidate("人工确认", Kind.HUMAN_GATE, null, null, false),
		new Candidate("人工审核", Kind.HUMAN_GATE, null, null, false),
		new Candidate("审批", Kind.HUMAN_GATE, null, null, false),
		new Candidate("review", Kind.HUMAN_GATE, null, null, true),
		new Candidate("等待人工", Kind.HUMAN_GATE, null, null, false));

	private NaturalGoalClassifier() {
	}

	/**
	 * Returns the ordered step intents for a natural language goal. An AI code
	 * step comes first whenever the goal implies code changes, followed by any
	 * recognized deterministic tool steps and human gates in occurrence order.
	 * Duplicate tool intents are emitted once.
	 */
	public static List<StepIntent> classify(String goal) {
		if (goal == null || goal.isBlank()) {
			return List.of();
		}
		String text = goal.toLowerCase();
		List<StepIntent> intents = new ArrayList<>();
		// PLANNER-PIPELINE-CONSOLIDATION-V1：AI intent 与 execution mode 语义解耦——
		// needsAiSynthesis 独立判定“是否需要 AI 综合”（分析/检查/评估/审查/审计 + 修改语义），
		// 不再与 mode 词表（isReadOnly/isCodeChange）绑定；工具命令型 goal（git branch 等）
		// 无分析/修改语义时保持纯 TOOL plan，不强制 AI。
		if (needsAiSynthesis(text)) {
			intents.add(new StepIntent(Kind.AI, null, null));
		}
		List<Matched> matches = new ArrayList<>();
		for (Candidate candidate : CANDIDATES) {
			int index = indexOf(text, candidate);
			if (index >= 0) {
				matches.add(new Matched(new StepIntent(candidate.kind(), candidate.toolName(),
					candidate.command()), index, candidate.keyword()));
			}
		}
		// TOOL-FIRST-ROUTING-V1：更具体规则优先——同一位置只保留 keyword 最长的匹配，
		// 不允许 substring 抢匹配（如 "git diff --check" 优先于 "git diff"）。
		Map<Integer, Matched> longestByIndex = new java.util.HashMap<>();
		for (Matched matched : matches) {
			Matched existing = longestByIndex.get(matched.index());
			if (existing == null || matched.keyword().length() > existing.keyword().length()) {
				longestByIndex.put(matched.index(), matched);
			}
		}
		List<Matched> ordered = new ArrayList<>(longestByIndex.values());
		ordered.sort(Comparator.comparingInt(Matched::index));
		Set<StepIntent> seen = new HashSet<>();
		for (Matched matched : ordered) {
			if (seen.add(matched.intent())) {
				intents.add(matched.intent());
			}
		}
		return intents;
	}

	/**
	 * 从自然语言 goal 推断执行模式（READ-ONLY-TASK-ROUTING-FIX）。
	 * 明确声明只读语义（审计/盘点/诊断/巡检/检查/禁止修改等）→ READ_ONLY；
	 * code change 语义 → READ_WRITE；无法确定 → null（由调用方按默认策略决策）。
	 */
	public static ExecutionMode inferExecutionMode(String goal) {
		if (goal == null || goal.isBlank()) {
			return null;
		}
		String text = goal.toLowerCase();
		if (isReadOnly(text)) {
			return ExecutionMode.READ_ONLY;
		}
		if (isCodeChange(text)) {
			return ExecutionMode.READ_WRITE;
		}
		return null;
	}

	/**
	 * 明确只读目标信号：AUDIT / ANALYSIS / DIAGNOSIS / INSPECTION 类目标与
	 * “只读/禁止修改”声明。只读是硬约束——即使文本同时含“修改”（如“禁止修改
	 * 任何代码”）也必须按只读处理，不得升级为 READ_WRITE。
	 */
	private static boolean isReadOnly(String text) {
		// MODE-ROUTING-PRIORITY-FIX：read-only/readonly/read only 与通用词
		// （检查/审查/扫描——coding 目标也常用）属领域描述，不得单独决定当前任务 mode；
		// 只保留明确只读声明/任务类型强信号。
		return contains(text, "只读") || contains(text, "盘点") || contains(text, "审计")
			|| contains(text, "诊断") || contains(text, "巡检")
			|| contains(text, "禁止修改") || contains(text, "不得修改")
			|| contains(text, "不要修改") || contains(text, "不改代码")
			|| contains(text, "禁止改动") || contains(text, "禁止写")
			|| contains(text, "audit") || contains(text, "diagnos")
			|| contains(text, "inspect") || contains(text, "analysis")
			|| contains(text, "do not modify") || contains(text, "no code change")
			|| contains(text, "no changes");
	}

	private static boolean isCodeChange(String text) {
		// 强修改信号：命中即 code-change（保持既有行为）。
		if (contains(text, "修改") || contains(text, "实现") || contains(text, "修复")
				|| contains(text, "重构") || contains(text, "开发") || contains(text, "bug")
				|| containsWord(text, "fix") || containsWord(text, "implement")
				|| containsWord(text, "refactor") || containsWord(text, "change")
				|| containsWord(text, "modify")) {
			return true;
		}
		// CODE-CHANGE-INTENT-COVERAGE-FIX-V1：维护型修改表达（改进/优化/完善/调整/更新）。
		// 命中时若处于明确分析/评估语境（如“分析有哪些可以优化的地方”）则不算代码修改，
		// 避免 READ_ONLY 分析被误判为 READ_WRITE（PLAN_MISSING_AI_STEP 根因之一）。
		if (containsAny(text, "改进", "优化", "完善", "调整", "更新")) {
			return !isAnalyticalContext(text);
		}
		return false;
	}

	/**
	 * PLANNER-PIPELINE-CONSOLIDATION-V1：语义解耦后的 AI 综合判定。
	 * 与 execution mode（isReadOnly/isCodeChange）完全独立：
	 * - 只读任务类型/声明（审计/诊断/盘点/只读/禁止修改…）→ 需要 AI 综合（分析/报告）
	 * - 通用分析词（分析/评估/审查/解释/可维护性…）→ 需要 AI 综合，但不决定 mode
	 * - “检查”：分析语义需要 AI；存在性检查（fs.exists 工具命令）除外，保持纯 TOOL
	 * - 修改类语义（isCodeChange）→ 需要 AI 修改步骤
	 */
	private static boolean needsAiSynthesis(String text) {
		if (isReadOnly(text)) {
			return true;
		}
		if (containsAny(text, "分析", "评估", "审查", "解释", "可维护性", "合理性",
				"analy", "assess", "review", "explain")) {
			return true;
		}
		if (contains(text, "检查") && !isExistenceCheck(text)) {
			return true;
		}
		return isCodeChange(text);
	}

	/**
	 * PLANNER-PIPELINE-CONSOLIDATION-V1：存在性检查模式（fs.exists 工具命令型）——
	 * “检查文件/目录…是否存在”是确定性工具操作，不强制 AI。
	 */
	private static boolean isExistenceCheck(String text) {
		return contains(text, "是否存在") || contains(text, "文件是否存在")
			|| contains(text, "目录是否存在") || contains(text, "检查文件")
			|| contains(text, "检查目录") || contains(text, "file exists");
	}

	/**
	 * CODE-CHANGE-INTENT-COVERAGE-FIX-V1：判断文本是否处于分析/评估语境。
	 * 命中维护型修改词（改进/优化/完善…）但整体是“分析/评估/盘点/有哪些”时，
	 * 语义是只读评估而非代码修改。
	 */
	private static boolean isAnalyticalContext(String text) {
		return contains(text, "分析") || contains(text, "评估") || contains(text, "盘点")
			|| contains(text, "审计") || contains(text, "诊断") || contains(text, "巡检")
			|| contains(text, "有哪些") || contains(text, "哪些地方")
			|| contains(text, "可以") || contains(text, "需要")
			|| containsWord(text, "analy") || containsWord(text, "assess")
			|| containsWord(text, "review") || containsWord(text, "inspect")
			|| containsWord(text, "audit");
	}

	private static int indexOf(String text, Candidate candidate) {
		if (candidate.wordBoundary()) {
			Pattern pattern = Pattern.compile("(?<![a-z])" + Pattern.quote(candidate.keyword())
				+ "(?![a-z])");
			var matcher = pattern.matcher(text);
			return matcher.find() ? matcher.start() : -1;
		}
		return text.indexOf(candidate.keyword());
	}

	private static boolean contains(String text, String keyword) {
		return text.contains(keyword);
	}

	private static boolean containsAny(String text, String... keywords) {
		for (String keyword : keywords) {
			if (text.contains(keyword)) {
				return true;
			}
		}
		return false;
	}

	private static boolean containsWord(String text, String word) {
		return Pattern.compile("(?<![a-z])" + Pattern.quote(word) + "(?![a-z])")
			.matcher(text).find();
	}

	private static final Pattern TEST_CLASS_PATTERN = Pattern.compile(
		"([A-Z][A-Za-z0-9]*(?:Test|Tests|Spec))\\b(?:\\.java)?"
			+ "|([A-Z][A-Za-z0-9]*IT)\\.java");

	private static final Pattern PATH_PATTERN = Pattern.compile(
		"(?:检查)?(?:文件|目录|文件夹)?\\s*([^\\s，。]+?)\\s*(?:是否)?存在"
			+ "|file\\s+([^\\s]+?)\\s+exists");

	private static final Pattern URL_PATTERN = Pattern.compile("https?://[^\\s，。]+|localhost:[0-9]+[^\\s，。]*");

	// TOOL-FIRST-CODE-NAVIGATION-V1：代码导航目标提取（列表/读取/搜索/查找）。
	private static final Pattern LIST_PATH_PATTERN = Pattern.compile(
		"(?:列出|list)\\s*(?:目录|directory)?\\s*([^\\s，。]+)(?:\\s*(?:目录|directory))?");
	private static final Pattern READ_PATH_PATTERN = Pattern.compile(
		"(?:读取|read)\\s*(?:文件|file)?\\s*([^\\s，。]+)(?:\\s*(?:文件|file))?");
	private static final Pattern SEARCH_TERM_PATTERN = Pattern.compile(
		"(?:搜索|grep|search)\\s*([^\\s，。]+)");
	private static final Pattern FIND_PATTERN_PATTERN = Pattern.compile(
		"(?:查找文件|find\\s+file|find\\s+files|查找)\\s*(?:所有|all)?\\s*([^\\s，。]+)(?:\\s*文件)?");

	/**
	 * TOOL-FIRST-ROUTING-V1：从自然语言 goal 提取相对路径（文件/目录存在检查用）。
	 * 例："检查文件 src/main/java/Foo.java 是否存在" → "src/main/java/Foo.java"。
	 * 提取不到返回 empty，调用方必须 fail-closed（不得编造路径）。
	 */
	public static java.util.Optional<String> extractPath(String goal) {
		if (goal == null || goal.isBlank()) {
			return java.util.Optional.empty();
		}
		Matcher matcher = PATH_PATTERN.matcher(goal);
		if (matcher.find()) {
			String path = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
			if (path != null && !path.isBlank()) {
				return java.util.Optional.of(path.trim());
			}
		}
		return java.util.Optional.empty();
	}

	/**
	 * TOOL-FIRST-CODE-NAVIGATION-V1：提取 fs.list 目标目录路径。
	 * 例："列出 services/orchestrator/src/.../taskcenter 目录" → 该相对路径。
	 * 提取不到返回 empty，调用方必须 fail-closed。
	 */
	public static java.util.Optional<String> extractListPath(String goal) {
		return extractGroup(LIST_PATH_PATTERN, goal);
	}

	/**
	 * TOOL-FIRST-CODE-NAVIGATION-V1：提取 fs.read 目标文件路径。
	 * 例："读取 services/orchestrator/.../TaskCenterService.java" → 该相对路径。
	 */
	public static java.util.Optional<String> extractReadPath(String goal) {
		return extractGroup(READ_PATH_PATTERN, goal);
	}

	/**
	 * TOOL-FIRST-CODE-NAVIGATION-V1：提取 search 关键词。
	 * 例："搜索 TaskCenterService" / "在 src/main/java 中搜索 markSuccess" → 关键词。
	 */
	public static java.util.Optional<String> extractSearchTerm(String goal) {
		return extractGroup(SEARCH_TERM_PATTERN, goal);
	}

	/**
	 * TOOL-FIRST-CODE-NAVIGATION-V1：提取 find 文件名 pattern。
	 * 例："查找 ExecutablePlanGuard.java" → "ExecutablePlanGuard.java"；
	 * "查找所有 *DeliveryPipelineService* 文件" → "*DeliveryPipelineService*"。
	 */
	public static java.util.Optional<String> extractFindPattern(String goal) {
		return extractGroup(FIND_PATTERN_PATTERN, goal);
	}

	private static java.util.Optional<String> extractGroup(Pattern pattern, String goal) {
		if (goal == null || goal.isBlank()) {
			return java.util.Optional.empty();
		}
		Matcher matcher = pattern.matcher(goal);
		if (matcher.find()) {
			String value = matcher.group(1);
			if (value != null && !value.isBlank()) {
				return java.util.Optional.of(value.trim());
			}
		}
		return java.util.Optional.empty();
	}

	/**
	 * TOOL-FIRST-ROUTING-V1：从自然语言 goal 提取 health check URL。
	 * 例："curl http://localhost:8080/health" → "http://localhost:8080/health"。
	 * 提取不到返回 empty，调用方必须 fail-closed。
	 */
	public static java.util.Optional<String> extractUrl(String goal) {
		if (goal == null || goal.isBlank()) {
			return java.util.Optional.empty();
		}
		Matcher matcher = URL_PATTERN.matcher(goal);
		return matcher.find() ? java.util.Optional.of(matcher.group(0).trim())
			: java.util.Optional.empty();
	}

	/**
	 * Structurally extracts an explicit test class name from a natural language
	 * goal, e.g. "新增 V1FinalGateSmokeTest.java" → "V1FinalGateSmokeTest".
	 * Returns empty when no concrete test class can be determined reliably;
	 * callers must fail closed instead of falling back to a full-suite run.
	 *
	 * Fail-closed 语义：
	 * - Test/Tests/Spec 结尾：需单词边界（防 "WRITE" 内回溯匹配 "WRIT"）
	 * - IT 结尾：必须显式 .java 后缀（防 EXIT/COMMIT/WRITE 等普通英文词误匹配）
	 * - 普通自然语言 goal（如 "增加一个只读 API"）绝不产出伪 testClass
	 */
	public static java.util.Optional<String> extractTestTarget(String goal) {
		if (goal == null || goal.isBlank()) {
			return java.util.Optional.empty();
		}
		var matcher = TEST_CLASS_PATTERN.matcher(goal);
		if (matcher.find()) {
			String candidate = matcher.group(1) != null ? matcher.group(1)
				: matcher.group(2);
			// 排除明显误匹配：必须不是通用词 test/testing
			if (!candidate.equalsIgnoreCase("test") && !candidate.equalsIgnoreCase("tests")
					&& !candidate.equalsIgnoreCase("testing")) {
				return java.util.Optional.of(candidate);
			}
		}
		return java.util.Optional.empty();
	}
}
