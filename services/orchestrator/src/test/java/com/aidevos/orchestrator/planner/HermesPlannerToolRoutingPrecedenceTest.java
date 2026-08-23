package com.aidevos.orchestrator.planner;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.aidevos.orchestrator.plan.PlanSnapshot;
import com.aidevos.orchestrator.plan.PlanStep;
import com.aidevos.orchestrator.plan.StepExecutionType;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PROJECT-ANALYSIS-TOOL-ROUTING-FIX-V1：
 * READ_ONLY + workspace 的 goal 若含显式 deterministic TOOL intent，
 * 必须优先走 naturalPlan（TOOL_STEP），不得被 project-analysis 短路成
 * analyze-project AI_STEP（task-5af7e2bd 证据）；纯分析 goal 保持原 project-analysis 行为。
 */
class HermesPlannerToolRoutingPrecedenceTest {

	private final HermesPlanner planner = new HermesPlanner();

	private static PlanSnapshot snapshot() {
		return new PlanSnapshot(List.of(), Set.of(), List.of(), Set.of(),
			"policy-v1", Map.of());
	}

	/** READ_ONLY + workspace + taskType=project-analysis 的真实 structuredInput 形态。 */
	private static PlanningRequest readOnlyProjectAnalysis(String goal) {
		return new PlanningRequest("task-x", goal, HermesPlanner.NAME, null, "prompt-v1",
			Map.of("taskType", "project-analysis", "workspacePath", "/workspace"),
			snapshot(), Map.of("executionMode", "READ_ONLY"));
	}

	private static boolean isToolStep(PlanStep step, String toolName, String command) {
		return step.executionType() == StepExecutionType.TOOL_STEP
			&& toolName.equals(step.toolName())
			&& command.equals(step.toolArguments().get("command"));
	}

	/** 1. READ_ONLY + workspace + "git branch" → TOOL_STEP，非 analyze-project AI_STEP。 */
	@Test
	void readOnlyWorkspaceGitBranchRoutesToolStep() {
		PlanDraft draft = planner.plan(readOnlyProjectAnalysis("git branch"));

		assertTrue(draft.steps().stream().anyMatch(s -> isToolStep(s, "git", "branch")),
			"git branch 必须生成 TOOL_STEP git/branch");
		assertFalse(draft.steps().stream().anyMatch(s -> "analyze-project".equals(s.id())),
			"不得被 project-analysis 短路成 analyze-project AI_STEP");
	}

	/** 2. READ_ONLY + workspace + "git rev-parse HEAD" → TOOL_STEP。 */
	@Test
	void readOnlyWorkspaceGitRevParseRoutesToolStep() {
		PlanDraft draft = planner.plan(readOnlyProjectAnalysis("git rev-parse HEAD"));

		assertTrue(draft.steps().stream().anyMatch(s -> isToolStep(s, "git", "rev-parse")),
			"git rev-parse HEAD 必须生成 TOOL_STEP git/rev-parse");
		assertFalse(draft.steps().stream().anyMatch(s -> "analyze-project".equals(s.id())),
			"不得被 project-analysis 短路成 analyze-project AI_STEP");
	}

	/** 3. READ_ONLY + workspace + "git diff --check" → TOOL_STEP / VALIDATION。 */
	@Test
	void readOnlyWorkspaceGitDiffCheckRoutesValidation() {
		PlanDraft draft = planner.plan(readOnlyProjectAnalysis("git diff --check"));

		assertTrue(draft.steps().stream().anyMatch(s -> isToolStep(s, "validation", "diff_check")),
			"git diff --check 必须生成 TOOL_STEP validation/diff_check");
		assertFalse(draft.steps().stream().anyMatch(s -> isToolStep(s, "git", "diff")),
			"不得退化成普通 git diff");
	}

	/** 4. READ_ONLY + workspace + "检查 README.md 是否存在" → TOOL_STEP / fs.exists。 */
	@Test
	void readOnlyWorkspaceFileExistsRoutesFsTool() {
		PlanDraft draft = planner.plan(readOnlyProjectAnalysis("检查 README.md 是否存在"));

		assertTrue(draft.steps().stream().anyMatch(s -> isToolStep(s, "fs", "exists")),
			"检查文件存在必须生成 TOOL_STEP fs/exists");
		PlanStep fsStep = draft.steps().stream()
			.filter(s -> isToolStep(s, "fs", "exists")).findFirst().orElseThrow();
		assertEquals(List.of("README.md"), fsStep.toolArguments().get("args"),
			"fs.exists 必须携带提取出的路径参数");
	}

	/** 5. READ_ONLY + workspace + 纯分析 goal → 仍走 projectAnalysisPlan（analyze-project AI_STEP）。 */
	@Test
	void readOnlyWorkspacePureAnalysisGoalKeepsProjectAnalysis() {
		PlanDraft draft = planner.plan(readOnlyProjectAnalysis("分析这个项目的整体架构"));

		assertTrue(draft.steps().stream().anyMatch(s ->
			"analyze-project".equals(s.id())
				&& s.executionType() == StepExecutionType.AI_STEP),
			"纯分析 goal 必须保持 project-analysis 行为（analyze-project AI_STEP）");
	}

	/** 6. READ_ONLY + workspace + 普通代码分析 goal → 不破坏原 project-analysis 行为。 */
	@Test
	void readOnlyWorkspaceOrdinaryAnalysisGoalKeepsProjectAnalysis() {
		PlanDraft draft = planner.plan(readOnlyProjectAnalysis(
			"Read-only analysis of the project structure and dependencies"));

		assertTrue(draft.steps().stream().anyMatch(s ->
			"analyze-project".equals(s.id())
				&& s.executionType() == StepExecutionType.AI_STEP),
			"普通代码分析 goal 必须保持 project-analysis 行为");
	}

	/** 7. READ_WRITE → 不受本次修改影响。 */
	@Test
	void readWriteRoutingIsUnaffected() {
		PlanningRequest request = new PlanningRequest("task-x",
			"修复 UserService bug 并运行测试",
			HermesPlanner.NAME, null, "prompt-v1", Map.of(), snapshot(),
			Map.of("executionMode", "READ_WRITE"));

		PlanDraft draft = planner.plan(request);

		PlanStep ai = draft.steps().stream()
			.filter(s -> s.executionType() == StepExecutionType.AI_STEP)
			.findFirst().orElseThrow(() -> new AssertionError("READ_WRITE 需要 AI step"));
		assertTrue(ai.requiresWorkspaceChange(), "READ_WRITE AI step 要求 workspace change");
		assertEquals("workspace-write", ai.parameters().get("sandbox"));
	}

	// ==================== CODE-CHANGE-INTENT-COVERAGE-FIX-V1：混合链 + Plan 完整性 ====================

	private static PlanningRequest readWriteRequest(String goal) {
		return new PlanningRequest("task-x", goal, HermesPlanner.NAME, null, "prompt-v1",
			Map.of(), snapshot(), Map.of("executionMode", "READ_WRITE"));
	}

	/** 混合链：READ_WRITE + 维护型 goal → search/read TOOL_STEP + AI_STEP（修改）同时存在。 */
	@Test
	void readWriteMaintenanceGoalProducesMixedChain() {
		PlanDraft draft = planner.plan(readWriteRequest(
			"搜索 ToolExecutionService，读取 execution/tool/ToolExecutionService.java，做最小可维护性改进，然后编译"));

		assertTrue(draft.steps().stream().anyMatch(s -> isToolStep(s, "search", "search")),
			"search 必须保持 TOOL_STEP");
		assertTrue(draft.steps().stream().anyMatch(s -> isToolStep(s, "fs", "read")),
			"fs.read 必须保持 TOOL_STEP");
		PlanStep ai = draft.steps().stream()
			.filter(s -> s.executionType() == StepExecutionType.AI_STEP)
			.findFirst().orElseThrow(() -> new AssertionError("维护型 goal 必须生成 AI_STEP"));
		assertTrue(ai.requiresWorkspaceChange(), "AI_STEP 必须要求 workspace change");
	}

	/** 场景 7：READ_WRITE + code-change intent → Plan 必须含 AI_STEP（完整性保护生效）。 */
	@Test
	void readWriteMaintenanceGoalsAllProduceAiStep() {
		for (String goal : List.of(
			"对错误提示做最小可维护性改进",
			"优化这段错误处理",
			"完善异常提示",
			"调整 ToolExecutionService 的错误信息")) {
			PlanDraft draft = planner.plan(readWriteRequest(goal));
			assertTrue(draft.steps().stream().anyMatch(s ->
				s.executionType() == StepExecutionType.AI_STEP
					|| s.requiresWorkspaceChange()),
				"READ_WRITE 维护型 goal 必须含 AI_STEP/workspace-change step: " + goal);
		}
	}

	/** 场景 8：纯 deterministic READ_ONLY → 仍保持 TOOL_STEP，不受本次修改影响。 */
	@Test
	void readOnlyPureToolGoalStillAllToolSteps() {
		PlanningRequest request = new PlanningRequest("task-x",
			"git branch", HermesPlanner.NAME, null, "prompt-v1", Map.of(), snapshot(),
			Map.of("executionMode", "READ_ONLY"));

		PlanDraft draft = planner.plan(request);

		assertTrue(draft.steps().stream().allMatch(s ->
			s.executionType() != StepExecutionType.AI_STEP),
			"纯 deterministic READ_ONLY 不得产生 AI_STEP");
		assertTrue(draft.steps().stream().anyMatch(s -> isToolStep(s, "git", "branch")),
			"git branch 仍应保持 TOOL_STEP");
	}
}
