package com.aidevos.orchestrator.planner;

import com.aidevos.orchestrator.taskcenter.ExecutionMode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SELF-HOSTING-GATE-BLOCKER-01-FIX：
 * targeted test 提取必须 fail-closed——只有明确测试类才生成 testClass。
 */
class NaturalGoalClassifierTest {

	/** 1. 显式测试文件 → 提取正确测试类（保持既有行为） */
	@Test
	void explicitTestFileProducesTarget() {
		assertEquals("V1FinalGateSmokeTest",
			NaturalGoalClassifier.extractTestTarget(
				"新增 V1FinalGateSmokeTest.java 冒烟测试文件并运行对应测试").orElseThrow());
		assertEquals("FooServiceTest",
			NaturalGoalClassifier.extractTestTarget("运行 FooServiceTest").orElseThrow());
		assertEquals("PricingIT",
			NaturalGoalClassifier.extractTestTarget("执行 PricingIT.java").orElseThrow());
	}

	/** 2. 普通 coding goal → 无 testClass（不出现 WRIT/API 等伪目标） */
	@Test
	void ordinaryReadOnlyApiGoalProducesNoTestTarget() {
		String goal = "在 services/orchestrator 中增加一个只读 API：\n\nGET /api/system/version\n\n"
			+ "返回：\n{\n  \"name\": \"AI Dev OS\",\n  \"version\": \"v1\"\n}\n\n"
			+ "要求：\n- 不修改现有核心调度逻辑\n- 增加最小测试\n- 使用 READ_WRITE\n"
			+ "- FAST validation\n- 不自动 merge";
		assertTrue(NaturalGoalClassifier.extractTestTarget(goal).isEmpty(),
			"普通 coding goal 绝不产出伪 testClass");
		// 防回归：WRITE/EXIT/COMMIT 等普通英文词不得因 IT 后缀被误提取
		assertTrue(NaturalGoalClassifier.extractTestTarget("请 READ_WRITE 模式下修改").isEmpty());
		assertTrue(NaturalGoalClassifier.extractTestTarget("完成后退出 EXIT 状态").isEmpty());
		assertTrue(NaturalGoalClassifier.extractTestTarget("请提交 COMMIT 修改").isEmpty());
		assertTrue(NaturalGoalClassifier.extractTestTarget("增加一个 API 接口").isEmpty());
		assertTrue(NaturalGoalClassifier.extractTestTarget("在 services/orchestrator 中").isEmpty());
	}

	// ==================== READ-ONLY-TASK-ROUTING-FIX：goal→mode 推断 ====================

	/** 1. 明确只读目标（audit/盘点/禁止修改）→ READ_ONLY，即使文本含“修改”字样 */
	@Test
	void explicitReadOnlyGoalInfersReadOnlyMode() {
		assertEquals(ExecutionMode.READ_ONLY,
			NaturalGoalClassifier.inferExecutionMode(
				"RUNTIME-BLOCKING-POINT-AUDIT：只读盘点阻塞点，禁止修改任何代码"));
		assertEquals(ExecutionMode.READ_ONLY,
			NaturalGoalClassifier.inferExecutionMode(
				"Read-only audit of all long-blocking points; do not modify any code"));
		assertEquals(ExecutionMode.READ_ONLY,
			NaturalGoalClassifier.inferExecutionMode("诊断 CI polling 可靠性，不得修改代码"));
	}

	/** 2. code change 目标 → READ_WRITE（行为不变） */
	@Test
	void codeChangeGoalInfersReadWriteMode() {
		assertEquals(ExecutionMode.READ_WRITE,
			NaturalGoalClassifier.inferExecutionMode("修复 UserService 中的 bug 并编译"));
		assertEquals(ExecutionMode.READ_WRITE,
			NaturalGoalClassifier.inferExecutionMode("implement the migration"));
	}

	/** 3. 中性目标 → null（调用方按默认策略决策） */
	@Test
	void neutralGoalInfersNullMode() {
		assertEquals(null, NaturalGoalClassifier.inferExecutionMode("了解系统架构"));
		assertEquals(null, NaturalGoalClassifier.inferExecutionMode(null));
	}

	/** 4. 只读目标仍产出 AI 执行 intent（分析/盘点需要执行），但不因“修改”字样被当 code change */
	@Test
	void readOnlyGoalKeepsAiIntentButNeverCodeChangeSemantics() {
		var intents = NaturalGoalClassifier.classify(
			"只读盘点所有阻塞点，禁止修改任何代码");
		assertTrue(intents.stream()
			.anyMatch(i -> i.kind() == NaturalGoalClassifier.Kind.AI),
			"只读目标需要 AI 分析步骤");
	}

	/** 5. READ_ONLY/READ_WRITE 领域词不得单独决定 mode（MODE-ROUTING-PRIORITY-FIX） */
	@Test
	void readOnlyMentionIsDomainDescriptionNotModeDecision() {
		assertEquals(ExecutionMode.READ_WRITE,
			NaturalGoalClassifier.inferExecutionMode("修复 READ_ONLY routing 的优先级 bug"),
			"修复类 goal 中的 READ_ONLY 是领域描述，不得推断为 READ_ONLY");
		assertEquals(null,
			NaturalGoalClassifier.inferExecutionMode("检查 READ_ONLY routing 的任务"),
			"无强只读信号也无 code 信号 → 不推断（交给显式/默认决策）");
		assertEquals(null,
			NaturalGoalClassifier.inferExecutionMode("READ_ONLY task 的完成语义是什么"),
			"裸 READ_ONLY 字样不决定 mode");
	}

	// ==================== TOOL-FIRST-ROUTING-V1：确定性路由补齐 ====================

	/** 1. git diff --check → VALIDATION（git.diff_check），不得被普通 git diff 抢匹配 */
	@Test
	void gitDiffCheckRoutesToValidationNotPlainDiff() {
		var intents = NaturalGoalClassifier.classify("运行 git diff --check 检查空白错误");
		assertTrue(intents.stream().anyMatch(i -> i.kind() == NaturalGoalClassifier.Kind.TOOL
				&& "validation".equals(i.toolName()) && "diff_check".equals(i.command())),
			"git diff --check 应路由到 validation/diff_check");
		assertTrue(intents.stream().noneMatch(i -> i.kind() == NaturalGoalClassifier.Kind.TOOL
				&& "git".equals(i.toolName()) && "diff".equals(i.command())),
			"更具体规则优先：不得再产出普通 git diff");
	}

	/** 2. git diff → 仍是普通 deterministic git diff */
	@Test
	void gitDiffRoutesToPlainGitDiff() {
		var intents = NaturalGoalClassifier.classify("运行 git diff 查看改动");
		assertTrue(intents.stream().anyMatch(i -> i.kind() == NaturalGoalClassifier.Kind.TOOL
				&& "git".equals(i.toolName()) && "diff".equals(i.command())),
			"git diff 应保持普通 git diff 路由");
	}

	/** 3. git branch → deterministic，0 LLM */
	@Test
	void gitBranchRoutesToDeterministicTool() {
		var intents = NaturalGoalClassifier.classify("运行 git branch 查看分支");
		assertTrue(intents.stream().anyMatch(i -> i.kind() == NaturalGoalClassifier.Kind.TOOL
				&& "git".equals(i.toolName()) && "branch".equals(i.command())),
			"git branch 应路由到 deterministic git branch");
	}

	/** 4. git rev-parse HEAD → deterministic，0 LLM */
	@Test
	void gitRevParseRoutesToDeterministicTool() {
		var intents = NaturalGoalClassifier.classify("运行 git rev-parse HEAD 查看当前提交");
		assertTrue(intents.stream().anyMatch(i -> i.kind() == NaturalGoalClassifier.Kind.TOOL
				&& "git".equals(i.toolName()) && "rev-parse".equals(i.command())),
			"git rev-parse 应路由到 deterministic git rev-parse");
	}

	/** 5. 检查文件存在 → fs.exists，0 LLM */
	@Test
	void fileExistsCheckRoutesToFsTool() {
		var intents = NaturalGoalClassifier.classify("检查文件 src/main/java/Foo.java 是否存在");
		assertTrue(intents.stream().anyMatch(i -> i.kind() == NaturalGoalClassifier.Kind.TOOL
				&& "fs".equals(i.toolName()) && "exists".equals(i.command())),
			"检查文件存在应路由到 deterministic fs.exists");
		assertEquals("src/main/java/Foo.java",
			NaturalGoalClassifier.extractPath("检查文件 src/main/java/Foo.java 是否存在").orElseThrow());
	}

	/** 6. 检查目录存在 → deterministic，0 LLM */
	@Test
	void directoryExistsCheckRoutesToFsTool() {
		var intents = NaturalGoalClassifier.classify("检查目录 target/classes 是否存在");
		assertTrue(intents.stream().anyMatch(i -> i.kind() == NaturalGoalClassifier.Kind.TOOL
				&& "fs".equals(i.toolName()) && "exists".equals(i.command())),
			"检查目录存在应路由到 deterministic fs.exists");
	}

	/** 7. health/readiness URL → HTTP_HEALTH，0 LLM */
	@Test
	void healthUrlRoutesToHttpHealth() {
		var intents = NaturalGoalClassifier.classify("检查 http://localhost:8080/health 健康状态");
		assertTrue(intents.stream().anyMatch(i -> i.kind() == NaturalGoalClassifier.Kind.TOOL
				&& "http".equals(i.toolName()) && "health".equals(i.command())),
			"health URL 应路由到 deterministic HTTP_HEALTH");
		assertEquals("http://localhost:8080/health",
			NaturalGoalClassifier.extractUrl("检查 http://localhost:8080/health 健康状态").orElseThrow());
	}

	/** 8. pnpm build → deterministic frontend build，0 LLM */
	@Test
	void pnpmBuildRoutesToNpmBuild() {
		var intents = NaturalGoalClassifier.classify("执行 pnpm build 构建前端");
		assertTrue(intents.stream().anyMatch(i -> i.kind() == NaturalGoalClassifier.Kind.TOOL
				&& "npm".equals(i.toolName()) && "build".equals(i.command())),
			"pnpm build 应别名到 deterministic npm build");
	}

	/** 9. pnpm test → deterministic frontend test，0 LLM */
	@Test
	void pnpmTestRoutesToNpmTest() {
		var intents = NaturalGoalClassifier.classify("执行 pnpm test 运行前端测试");
		assertTrue(intents.stream().anyMatch(i -> i.kind() == NaturalGoalClassifier.Kind.TOOL
				&& "npm".equals(i.toolName()) && "test".equals(i.command())),
			"pnpm test 应别名到 deterministic npm test");
	}

	/** 10. 未知 shell command → 不允许任意执行（不产生任意命令 TOOL intent） */
	@Test
	void unknownShellCommandIsNotAllowedAsTool() {
		var intents = NaturalGoalClassifier.classify("运行 rm -rf / 清理环境");
		assertTrue(intents.stream().noneMatch(i -> i.kind() == NaturalGoalClassifier.Kind.TOOL
				&& "shell".equals(i.toolName())),
			"未知 shell 命令不得路由为任意执行工具");
	}

	/** 11. git commit / git push goal → 不得被新增为普通 TOOL_STEP（保持 Delivery authority 边界） */
	@Test
	void gitCommitPushStaysOutOfPlainToolRouting() {
		var commitIntents = NaturalGoalClassifier.classify("git commit -m fix 提交改动");
		assertTrue(commitIntents.stream().noneMatch(i -> i.kind() == NaturalGoalClassifier.Kind.TOOL
				&& "git".equals(i.toolName()) && "commit".equals(i.command())),
			"git commit 不得成为普通 TOOL_STEP（必须走 Delivery authority）");
		var pushIntents = NaturalGoalClassifier.classify("git push origin main 推送远程");
		assertTrue(pushIntents.stream().noneMatch(i -> i.kind() == NaturalGoalClassifier.Kind.TOOL
				&& "git".equals(i.toolName()) && "push".equals(i.command())),
			"git push 不得成为普通 TOOL_STEP（必须走 Delivery authority）");
	}

	// ==================== TOOL-FIRST-CODE-NAVIGATION-V1：代码导航确定性路由 ====================

	/** 1. 列出目录 → TOOL_STEP fs/list，0 LLM。 */
	@Test
	void listDirectoryRoutesToFsList() {
		var intents = NaturalGoalClassifier.classify(
			"列出 services/orchestrator/src/main/java/com/aidevos/orchestrator/taskcenter 目录");
		assertTrue(intents.stream().anyMatch(i -> i.kind() == NaturalGoalClassifier.Kind.TOOL
				&& "fs".equals(i.toolName()) && "list".equals(i.command())),
			"列出目录应路由到 deterministic fs.list");
		assertEquals("services/orchestrator/src/main/java/com/aidevos/orchestrator/taskcenter",
			NaturalGoalClassifier.extractListPath(
				"列出 services/orchestrator/src/main/java/com/aidevos/orchestrator/taskcenter 目录")
				.orElseThrow());
	}

	/** 2. 读取文件 → TOOL_STEP fs.read，0 LLM。 */
	@Test
	void readFileRoutesToFsRead() {
		var intents = NaturalGoalClassifier.classify(
			"读取 services/orchestrator/src/main/java/com/aidevos/orchestrator/taskcenter/TaskCenterService.java");
		assertTrue(intents.stream().anyMatch(i -> i.kind() == NaturalGoalClassifier.Kind.TOOL
				&& "fs".equals(i.toolName()) && "read".equals(i.command())),
			"读取文件应路由到 deterministic fs.read");
		assertEquals("services/orchestrator/src/main/java/com/aidevos/orchestrator/taskcenter/TaskCenterService.java",
			NaturalGoalClassifier.extractReadPath(
				"读取 services/orchestrator/src/main/java/com/aidevos/orchestrator/taskcenter/TaskCenterService.java")
				.orElseThrow());
	}

	/** 3. 搜索符号 → TOOL_STEP search/search，0 LLM。 */
	@Test
	void searchSymbolRoutesToSearch() {
		var intents = NaturalGoalClassifier.classify("在 src/main/java 中搜索 markSuccess");
		assertTrue(intents.stream().anyMatch(i -> i.kind() == NaturalGoalClassifier.Kind.TOOL
				&& "search".equals(i.toolName()) && "search".equals(i.command())),
			"搜索应路由到 deterministic search");
		assertEquals("markSuccess",
			NaturalGoalClassifier.extractSearchTerm("在 src/main/java 中搜索 markSuccess").orElseThrow());
	}

	/** 4. 查找文件 → TOOL_STEP search/find，0 LLM。 */
	@Test
	void findFileRoutesToFind() {
		var intents = NaturalGoalClassifier.classify("查找 ExecutablePlanGuard.java");
		assertTrue(intents.stream().anyMatch(i -> i.kind() == NaturalGoalClassifier.Kind.TOOL
				&& "search".equals(i.toolName()) && "find".equals(i.command())),
			"查找文件应路由到 deterministic find");
		assertEquals("ExecutablePlanGuard.java",
			NaturalGoalClassifier.extractFindPattern("查找 ExecutablePlanGuard.java").orElseThrow());
	}

	/** 10. “分析 X 为什么失败”不得被错误降级成单纯 fs.read / search。 */
	@Test
	void analysisGoalNotDegradedToPlainNavigationTool() {
		var intents = NaturalGoalClassifier.classify("分析 TaskCenterService 为什么执行失败");
		assertTrue(intents.stream().noneMatch(i -> i.kind() == NaturalGoalClassifier.Kind.TOOL
				&& (("fs".equals(i.toolName()) && "read".equals(i.command()))
					|| ("search".equals(i.toolName()) && "search".equals(i.command())))),
			"分析类目标不得被降级为纯 fs.read / search");
	}

	// ==================== CODE-CHANGE-INTENT-COVERAGE-FIX-V1：维护型修改表达 ====================

	/** 1. READ_WRITE “做最小可维护性改进” → 必须含 AI intent（code-change）。 */
	@Test
	void maintenanceImproveGoalIsCodeChange() {
		assertEquals(ExecutionMode.READ_WRITE,
			NaturalGoalClassifier.inferExecutionMode("对错误提示做最小可维护性改进"),
			"改进/优化/完善/调整/更新 应判为 code-change");
		var intents = NaturalGoalClassifier.classify("对错误提示做最小可维护性改进");
		assertTrue(intents.stream().anyMatch(i -> i.kind() == NaturalGoalClassifier.Kind.AI),
			"维护型修改 goal 必须产生 AI intent（才能生成 AI_STEP）");
	}

	/** 2. “优化这段错误处理” → code-change。 */
	@Test
	void optimizeGoalIsCodeChange() {
		assertEquals(ExecutionMode.READ_WRITE,
			NaturalGoalClassifier.inferExecutionMode("优化这段错误处理"));
	}

	/** 3. “完善异常提示” → code-change。 */
	@Test
	void improveMessageGoalIsCodeChange() {
		assertEquals(ExecutionMode.READ_WRITE,
			NaturalGoalClassifier.inferExecutionMode("完善异常提示"));
	}

	/** 4. “调整 ToolExecutionService 的错误信息” → code-change。 */
	@Test
	void adjustGoalIsCodeChange() {
		assertEquals(ExecutionMode.READ_WRITE,
			NaturalGoalClassifier.inferExecutionMode("调整 ToolExecutionService 的错误信息"));
	}

	/** 5. “分析…有哪些可以优化的地方” → 不得因“优化”误判为代码修改。 */
	@Test
	void analyticalOptimizationGoalStaysReadOnly() {
		assertEquals(null,
			NaturalGoalClassifier.inferExecutionMode(
				"分析 ToolExecutionService 有哪些可以优化的地方"),
			"分析语境中的‘优化’不得判为 code-change");
	}

	/** 6. “评估哪些地方需要改进” → 保持分析语义。 */
	@Test
	void assessmentImproveGoalStaysReadOnly() {
		assertEquals(null,
			NaturalGoalClassifier.inferExecutionMode("评估哪些地方需要改进"),
			"评估语境中的‘改进’不得判为 code-change");
	}

	/** 9. 现有强修改词 → 行为不回归。 */
	@Test
	void existingStrongCodeChangeWordsUnaffected() {
		assertEquals(ExecutionMode.READ_WRITE,
			NaturalGoalClassifier.inferExecutionMode("修改 UserService 中的 bug 并编译"));
		assertEquals(ExecutionMode.READ_WRITE,
			NaturalGoalClassifier.inferExecutionMode("修复导入并重新编译"));
		assertEquals(ExecutionMode.READ_WRITE,
			NaturalGoalClassifier.inferExecutionMode("重构 TaskCenterService 的刷新逻辑"));
		assertEquals(ExecutionMode.READ_WRITE,
			NaturalGoalClassifier.inferExecutionMode("implement the migration"));
	}
}
