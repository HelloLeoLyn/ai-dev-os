package com.aidevos.orchestrator.planner;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.aidevos.orchestrator.plan.AgentAssignment;
import com.aidevos.orchestrator.plan.ArtifactReference;
import com.aidevos.orchestrator.plan.Dependency;
import com.aidevos.orchestrator.plan.ExpectedArtifact;
import com.aidevos.orchestrator.plan.FailurePolicy;
import com.aidevos.orchestrator.plan.PlanSnapshot;
import com.aidevos.orchestrator.plan.PlanStep;
import com.aidevos.orchestrator.plan.RetryPolicy;
import com.aidevos.orchestrator.plan.StepExecutionType;
import com.aidevos.orchestrator.plan.StepStatus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
		PlanStep analysis = draft.steps().stream().filter(s -> "analyze-project".equals(s.id()))
			.findFirst().orElseThrow();
		assertEquals(List.of("search-source", "read-source", "analyze-project"),
			draft.steps().stream().map(PlanStep::id).toList());
		assertEquals(StepExecutionType.TOOL_STEP, draft.steps().get(0).executionType());
		assertEquals("search", draft.steps().get(0).toolName());
		assertEquals(StepExecutionType.TOOL_STEP, draft.steps().get(1).executionType());
		assertEquals("fs", draft.steps().get(1).toolName());
		assertEquals(2, analysis.inputArtifacts().size());
		assertEquals("analysis-result", analysis.expectedArtifacts().getFirst().type());
		assertEquals("analysis-result.json", analysis.expectedArtifacts().getFirst().name());
		assertEquals("application/json", analysis.expectedArtifacts().getFirst().mediaType());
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

	/** 7. READ_WRITE → STRUCTURED-CODE-CHANGE-EXECUTOR-V1：AI_STEP 只产 Proposal（只读），patch.apply 承担写入。 */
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
		assertFalse(ai.requiresWorkspaceChange(),
			"READ_WRITE AI_STEP 不再要求 workspace change（只产 Proposal）");
		assertEquals("read-only", ai.parameters().get("sandbox"));
		assertEquals("code-change-proposal", ai.parameters().get("outputSchema"));
		PlanStep patch = draft.steps().stream()
			.filter(s -> s.executionType() == StepExecutionType.TOOL_STEP
				&& "patch".equals(s.toolName()))
			.findFirst().orElseThrow(() -> new AssertionError("READ_WRITE 需要 patch.apply TOOL_STEP"));
		assertTrue(patch.requiresWorkspaceChange(),
			"requiresWorkspaceChange 必须移到 patch.apply TOOL_STEP");
	}

	// ==================== CODE-CHANGE-INTENT-COVERAGE-FIX-V1：混合链 + Plan 完整性 ====================

	private static PlanningRequest readWriteRequest(String goal) {
		return new PlanningRequest("task-x", goal, HermesPlanner.NAME, null, "prompt-v1",
			Map.of(), snapshot(), Map.of("executionMode", "READ_WRITE"));
	}

	/** 混合链：READ_WRITE + 维护型 goal → search/read TOOL_STEP + AI_STEP(Proposal) + patch.apply。 */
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
		assertFalse(ai.requiresWorkspaceChange(), "AI_STEP 不再要求 workspace change");
		assertTrue(draft.steps().stream().anyMatch(s ->
				s.executionType() == StepExecutionType.TOOL_STEP
					&& "patch".equals(s.toolName()) && s.requiresWorkspaceChange()),
			"patch.apply TOOL_STEP 必须存在且承担 requiresWorkspaceChange");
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

	// ==================== TOOL-AI-ARTIFACT-HANDOFF-FIX-V1：阶段排序 + artifact contract ====================

	/** 场景 1：goal 关键词顺序不影响执行顺序 —— AI intent 在开头也必须排在 search/read 之后。 */
	@Test
	void mixedGoalOrderedByExecutionPhaseNotKeywordOrder() {
		PlanDraft draft = planner.plan(readWriteRequest(
			"修改错误提示，搜索 ToolExecutionService，读取 execution/tool/ToolExecutionService.java，然后编译和 git diff --check"));

		List<String> order = draft.steps().stream()
			.map(step -> step.executionType() + ":" + step.toolName() + ":"
				+ (step.toolArguments().get("command") == null ? "" : step.toolArguments().get("command")))
			.toList();
		assertEquals(List.of(
				"TOOL_STEP:search:search",
				"TOOL_STEP:fs:read",
				"AI_STEP:null:",
				"TOOL_STEP:patch:apply",
				"TOOL_STEP:maven:compile",
				"TOOL_STEP:validation:diff_check",
				"SYSTEM_STEP:null:"),
			order, "mixed plan 必须按 Search→Read→Proposal→Patch→Compile→DiffCheck→bookkeeping 排序");
	}

	/** 场景 2：Search/Read 的 expectedArtifacts 非空（producer contract）。 */
	@Test
	void preAiToolsDeclareExpectedArtifacts() {
		PlanDraft draft = planner.plan(readWriteRequest(
			"修改错误提示，搜索 ToolExecutionService，读取 execution/tool/ToolExecutionService.java，然后编译"));

		PlanStep search = draft.steps().stream()
			.filter(s -> isToolStep(s, "search", "search")).findFirst().orElseThrow();
		assertFalse(search.expectedArtifacts().isEmpty(), "search 必须声明 expectedArtifacts");
		assertEquals("search-results", search.expectedArtifacts().getFirst().type());

		PlanStep read = draft.steps().stream()
			.filter(s -> isToolStep(s, "fs", "read")).findFirst().orElseThrow();
		assertFalse(read.expectedArtifacts().isEmpty(), "fs.read 必须声明 expectedArtifacts");
		assertEquals("source-context", read.expectedArtifacts().getFirst().type());
	}

	/** 场景 3：AI Modify.inputArtifacts 包含 PRE_AI 工具的 artifacts（consumer contract；不含 AI 之后的 patch）。 */
	@Test
	void aiChangeDeclaresPreAiInputArtifacts() {
		PlanDraft draft = planner.plan(readWriteRequest(
			"修改错误提示，搜索 ToolExecutionService，读取 execution/tool/ToolExecutionService.java，然后编译"));

		PlanStep ai = draft.steps().stream()
			.filter(s -> s.executionType() == StepExecutionType.AI_STEP)
			.findFirst().orElseThrow();
		List<String> fromSteps = ai.inputArtifacts().stream()
			.map(ArtifactReference::fromStepId).toList();
		List<String> preAiIds = preAiStepIds(draft);
		assertTrue(fromSteps.containsAll(preAiIds),
			"AI_CHANGE inputArtifacts 必须引用全部 PRE_AI 工具步骤: " + fromSteps + " vs " + preAiIds);
	}

	/** 场景 3b（STRUCTURED-CODE-CHANGE-EXECUTOR-V1）：patch.apply 消费 AI 的 code-change-proposal。 */
	@Test
	void patchStepConsumesAiProposalArtifact() {
		PlanDraft draft = planner.plan(readWriteRequest(
			"修改错误提示，搜索 ToolExecutionService，读取 execution/tool/ToolExecutionService.java，然后编译"));

		PlanStep ai = draft.steps().stream()
			.filter(s -> s.executionType() == StepExecutionType.AI_STEP)
			.findFirst().orElseThrow();
		PlanStep patch = draft.steps().stream()
			.filter(s -> s.executionType() == StepExecutionType.TOOL_STEP
				&& "patch".equals(s.toolName()))
			.findFirst().orElseThrow();
		assertEquals(1, patch.inputArtifacts().size());
		ArtifactReference reference = patch.inputArtifacts().getFirst();
		assertEquals(ai.id(), reference.fromStepId());
		assertEquals("code-change-proposal", reference.artifactType());
		assertEquals("code-change-proposal.json", reference.artifactName());
		assertEquals("proposal", reference.inputKey());
		assertTrue(reference.required());
		assertEquals("code-change-proposal", ai.expectedArtifacts().getFirst().type());
		assertTrue(draft.dependencies().contains(new Dependency(ai.id(), patch.id(), true)),
			"AI→patch 必须存在 required dependency");
	}

	private static List<String> preAiStepIds(PlanDraft draft) {
		List<String> ids = new java.util.ArrayList<>();
		boolean seenAi = false;
		for (PlanStep step : draft.steps()) {
			if (step.executionType() == StepExecutionType.AI_STEP) {
				seenAi = true;
				continue;
			}
			if (!seenAi && step.executionType() == StepExecutionType.TOOL_STEP
					&& !step.expectedArtifacts().isEmpty()) {
				ids.add(step.id());
			}
		}
		return ids;
	}

	/** 场景 4：AI 修改 step 的 dependencies 指向 PRE_AI steps（required=true）。 */
	@Test
	void aiChangeDependsOnPreAiSteps() {
		PlanDraft draft = planner.plan(readWriteRequest(
			"修改错误提示，搜索 ToolExecutionService，读取 execution/tool/ToolExecutionService.java，然后编译"));

		PlanStep ai = draft.steps().stream()
			.filter(s -> s.executionType() == StepExecutionType.AI_STEP)
			.findFirst().orElseThrow();
		List<String> preAiIds = preAiStepIds(draft);
		for (String preAiId : preAiIds) {
			assertTrue(draft.dependencies().contains(
				new com.aidevos.orchestrator.plan.Dependency(preAiId, ai.id(), true)),
				"AI_CHANGE 必须有到 PRE_AI " + preAiId + " 的 required dependency");
		}
	}

	/** 场景 5+6：Compile / diff_check 依赖在 AI 修改之后（顺序保证 + 链式依赖）。 */
	@Test
	void postAiValidationOrderedAfterAiChange() {
		PlanDraft draft = planner.plan(readWriteRequest(
			"修改错误提示，搜索 ToolExecutionService，读取 execution/tool/ToolExecutionService.java，然后编译和 git diff --check"));

		List<PlanStep> steps = draft.steps();
		int aiIndex = -1;
		for (int i = 0; i < steps.size(); i++) {
			if (steps.get(i).executionType() == StepExecutionType.AI_STEP) {
				aiIndex = i;
				break;
			}
		}
		assertTrue(aiIndex >= 0, "必须存在 AI_STEP");
		for (int i = aiIndex + 1; i < steps.size(); i++) {
			if (steps.get(i).executionType() == StepExecutionType.TOOL_STEP) {
				String command = String.valueOf(steps.get(i).toolArguments().get("command"));
				assertTrue(List.of("apply", "compile", "diff_check").contains(command),
					"AI 之后的 TOOL_STEP 只能是 patch.apply / POST_AI validation: " + command);
			}
		}
	}

	/** 场景 7：纯 READ_ONLY Tool plan 行为不变（顺序 = intent 顺序，无 AI）。 */
	@Test
	void pureReadOnlyToolPlanUnchanged() {
		PlanningRequest request = new PlanningRequest("task-x",
			"搜索 ToolExecutionService 并读取 execution/tool/ToolExecutionService.java",
			HermesPlanner.NAME, null, "prompt-v1", Map.of(), snapshot(),
			Map.of("executionMode", "READ_ONLY"));

		PlanDraft draft = planner.plan(request);

		assertEquals(List.of("TOOL_STEP", "TOOL_STEP", "SYSTEM_STEP"),
			draft.steps().stream().map(s -> s.executionType().name()).toList(),
			"纯 READ_ONLY Tool plan 必须保持 search→read→bookkeeping（无 AI_STEP、无重排）");
	}

	/** 场景 8：纯 AI READ_WRITE plan → AI_STEP(Proposal) → patch.apply → bookkeeping。 */
	@Test
	void pureAiReadWritePlanUnchanged() {
		PlanDraft draft = planner.plan(readWriteRequest(
			"修复 UserService 的导入错误"));

		assertEquals(List.of("AI_STEP", "TOOL_STEP", "SYSTEM_STEP"),
			draft.steps().stream().map(s -> s.executionType().name()).toList(),
			"纯 AI READ_WRITE plan = AI_STEP(Proposal)→patch.apply→bookkeeping");
		assertFalse(draft.steps().getFirst().requiresWorkspaceChange(),
			"AI_STEP 不再要求 workspace change");
		assertTrue(draft.steps().get(1).requiresWorkspaceChange(),
			"patch.apply 承担 requiresWorkspaceChange");
	}

	/** 场景 9：只有 post-validation tool + AI → AI(Proposal) → patch → validation 在后。 */
	@Test
	void postValidationOnlyOrderedAfterAi() {
		PlanDraft draft = planner.plan(readWriteRequest(
			"修复 UserService 的导入错误，然后编译"));

		assertEquals(List.of("AI_STEP", "TOOL_STEP", "TOOL_STEP", "SYSTEM_STEP"),
			draft.steps().stream().map(s -> s.executionType().name()).toList(),
			"AI(Proposal)→patch.apply→compile→bookkeeping");
	}

	/** 场景 10：fail-closed —— PRE_AI 有 artifact 但 AI_CHANGE 不消费 → 拒绝生成。 */
	@Test
	void failClosedWhenPreAiArtifactNotConsumed() {
		PlanStep search = new PlanStep("step-1", "Search", "Search",
			StepStatus.PLANNED, new AgentAssignment("coder", List.of("coding"), List.of()),
			Map.of(), List.of(), "deterministic", "search",
			Map.of("command", "search", "args", List.of("search", "ToolExecutionService")),
			List.of(new ExpectedArtifact("search-results", "search.results", "text/plain", true, 1)),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, null, false,
			StepExecutionType.TOOL_STEP);
		PlanStep ai = new PlanStep("step-2", "Modify code", "Modify",
			StepStatus.PLANNED, new AgentAssignment("coder", List.of("coding"), List.of()),
			Map.of("sandbox", "workspace-write"), List.of(), null, null, Map.of(),
			List.of(new ExpectedArtifact("git-diff", "changes.patch", "text/plain", true, 1)),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, null, true,
			StepExecutionType.AI_STEP);

		IllegalStateException error = assertThrows(IllegalStateException.class, () ->
			HermesPlanner.enforceToolAiArtifactContract(List.of(search, ai)),
			"PRE_AI 产物未被 AI_STEP 消费时必须 fail-closed");
		assertTrue(error.getMessage().contains("not consumed"), error.getMessage());
	}

	/** 场景 10b：消费完整时 fail-closed 不触发。 */
	@Test
	void failClosedPassesWhenContractSatisfied() {
		PlanStep search = new PlanStep("step-1", "Search", "Search",
			StepStatus.PLANNED, new AgentAssignment("coder", List.of("coding"), List.of()),
			Map.of(), List.of(), "deterministic", "search",
			Map.of("command", "search", "args", List.of("search", "ToolExecutionService")),
			List.of(new ExpectedArtifact("search-results", "search.results", "text/plain", true, 1)),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, null, false,
			StepExecutionType.TOOL_STEP);
		PlanStep ai = new PlanStep("step-2", "Modify code", "Modify",
			StepStatus.PLANNED, new AgentAssignment("coder", List.of("coding"), List.of()),
			Map.of("sandbox", "workspace-write"),
			List.of(new ArtifactReference("step-1", "search-results", "search.results",
				"search.results", true)),
			null, null, Map.of(),
			List.of(new ExpectedArtifact("git-diff", "changes.patch", "text/plain", true, 1)),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, null, true,
			StepExecutionType.AI_STEP);

		HermesPlanner.enforceToolAiArtifactContract(List.of(search, ai));
	}

	/** 场景 11：project-analysis / Tool-first routing 不回归。 */
	@Test
	void projectAnalysisRoutingUnaffected() {
		PlanDraft draft = planner.plan(readOnlyProjectAnalysis(
			"分析项目结构"));

		assertTrue(draft.steps().stream().anyMatch(s -> "analyze-project".equals(s.id())),
			"纯分析 goal 保持 project-analysis 行为");
	}

	// ==================== PLAN-DEPENDENCY-DEDUP-FIX-V1：同一 from/to 依赖唯一 + required=true 胜出 ====================

	/** 1. search→read→AI mixed Plan：step-2->step-3 只出现 1 次且 required=true。 */
	@Test
	void mixedPlanStep2ToStep3SingleRequired() {
		PlanDraft draft = planner.plan(readWriteRequest(
			"搜索 ToolExecutionService，读取 execution/tool/ToolExecutionService.java，做最小可维护性改进"));

		long count = draft.dependencies().stream()
			.filter(d -> "step-2".equals(d.fromStepId()) && "step-3".equals(d.toStepId()))
			.count();
		assertEquals(1, count,
			"step-2->step-3 只能出现 1 次（AI 紧邻最后 PRE_AI 时 PRE_AI→AI 与链式边合并），实际="
				+ draft.dependencies());
		assertTrue(draft.dependencies().stream()
				.filter(d -> "step-2".equals(d.fromStepId()) && "step-3".equals(d.toStepId()))
				.allMatch(Dependency::required),
			"step-2->step-3 必须保留 required=true");
	}

	/** 2. AI 依赖多个 PRE_AI：step-1->step-3 与 step-2->step-3 均 required=true 且不重复。 */
	@Test
	void aiDependsOnAllPreAiExactlyOnce() {
		PlanDraft draft = planner.plan(readWriteRequest(
			"搜索 ToolExecutionService，读取 execution/tool/ToolExecutionService.java，做最小可维护性改进"));

		assertEquals(1, draft.dependencies().stream()
			.filter(d -> "step-1".equals(d.fromStepId()) && "step-3".equals(d.toStepId()))
			.count(), "step-1->step-3 必须恰好 1 条");
		assertTrue(draft.dependencies().contains(
			new Dependency("step-1", "step-3", true)), "step-1->step-3 必须 required=true");
		assertEquals(1, draft.dependencies().stream()
			.filter(d -> "step-2".equals(d.fromStepId()) && "step-3".equals(d.toStepId()))
			.count(), "step-2->step-3 必须恰好 1 条（不重复）");
		assertTrue(draft.dependencies().contains(
			new Dependency("step-2", "step-3", true)), "step-2->step-3 必须 required=true");
	}

	/** 3. 普通链（无显式 required）：仍保留 required=false 链式依赖。 */
	@Test
	void ordinaryChainKeepsRequiredFalse() {
		PlanDraft draft = planner.plan(readWriteRequest(
			"git branch"));

		// 纯工具 goal 无 AI：链式依赖保持 required=false（不重排、无显式升级）
		assertTrue(draft.dependencies().stream()
			.anyMatch(d -> "step-1".equals(d.fromStepId())
				&& "step-bookkeeping".equals(d.toStepId()) && !d.required()),
			"普通链式依赖必须保留 required=false");
	}

	/** 4. 同一边先 required=false 后 required=true → 升级为 required=true，仅 1 条。 */
	@Test
	void addDependencyUpgradesRequiredFalseToTrue() {
		List<Dependency> deps = new java.util.ArrayList<>();
		HermesPlanner.addDependency(deps, "step-a", "step-b", false);
		HermesPlanner.addDependency(deps, "step-a", "step-b", true);

		assertEquals(1, deps.size(), "同一边只能保留 1 条");
		assertTrue(deps.getFirst().required(), "required=false 后续要求 true 必须升级");
	}

	/** 5. 先 required=true 后 required=false → 不降级。 */
	@Test
	void addDependencyDoesNotDowngradeRequiredTrue() {
		List<Dependency> deps = new java.util.ArrayList<>();
		HermesPlanner.addDependency(deps, "step-a", "step-b", true);
		HermesPlanner.addDependency(deps, "step-a", "step-b", false);

		assertEquals(1, deps.size(), "同一边只能保留 1 条");
		assertTrue(deps.getFirst().required(), "required=true 不得被后续 false 降级");
	}

	/** 6. mixed Plan 送入 PlanValidator → 不再出现 DEPENDENCY_DUPLICATE（正式校验闭环）。 */
	@Test
	void mixedPlanPassesPlanValidatorWithoutDuplicateDependency() {
		// 用带完整 agent/capability 的 snapshot，使 PlanValidator 的 agent/capability 校验
		// 也能通过（默认 snapshot() 为空会报 UNKNOWN_AGENT/UNKNOWN_CAPABILITY，与本修复无关）。
		PlanSnapshot fullSnapshot = new PlanSnapshot(
			List.of(new PlanSnapshot.AgentSnapshot("coder", "codex",
				List.of("coding", "git"), "workspace-write", true)),
			Set.of("coding", "git"), List.of(), Set.of("codex"), "policy-v1", Map.of());
		PlanningRequest request = new PlanningRequest("task-x",
			"搜索 ToolExecutionService，读取 execution/tool/ToolExecutionService.java，做最小可维护性改进，然后编译和 git diff --check",
			HermesPlanner.NAME, null, "prompt-v1", Map.of(), fullSnapshot,
			Map.of("executionMode", "READ_WRITE"));

		PlanDraft draft = planner.plan(request);

		com.aidevos.orchestrator.plan.Plan plan = draft.toPlan();
		com.aidevos.orchestrator.plan.PlanValidationResult result =
			new com.aidevos.orchestrator.plan.PlanValidator().validate(plan);

		assertTrue(result.valid(),
			"mixed Plan 必须通过 PlanValidator（不再 DEPENDENCY_DUPLICATE），errors=" + result.errors());
		assertFalse(result.errors().stream().anyMatch(e -> e.contains("DEPENDENCY_DUPLICATE")),
			"不得出现 DEPENDENCY_DUPLICATE: " + result.errors());
	}

	/** 7. Artifact contract 不回归：PRE_AI expectedArtifacts + AI inputArtifacts + required ArtifactReference。 */
	@Test
	void artifactContractStillPassesAfterDedup() {
		PlanDraft draft = planner.plan(readWriteRequest(
			"搜索 ToolExecutionService，读取 execution/tool/ToolExecutionService.java，做最小可维护性改进"));

		// PRE_AI expectedArtifacts 非空
		assertTrue(draft.steps().stream()
			.filter(s -> s.executionType() == StepExecutionType.TOOL_STEP)
			.allMatch(s -> !s.expectedArtifacts().isEmpty()),
			"PRE_AI TOOL_STEP 必须声明 expectedArtifacts");
		// AI inputArtifacts 引用前序 PRE_AI，required=true
		PlanStep ai = draft.steps().stream()
			.filter(s -> s.executionType() == StepExecutionType.AI_STEP)
			.findFirst().orElseThrow();
		assertFalse(ai.inputArtifacts().isEmpty(), "AI_STEP 必须声明 inputArtifacts");
		assertTrue(ai.inputArtifacts().stream().allMatch(ArtifactReference::required),
			"ArtifactReference 必须 required=true");
		assertTrue(ai.inputArtifacts().stream().allMatch(ref ->
			draft.steps().stream().anyMatch(s -> s.id().equals(ref.fromStepId()))),
			"ArtifactReference.fromStepId 必须指向真实 step");
	}

	// ==================== PLANNER-PIPELINE-CONSOLIDATION-V1：统一规则场景矩阵 ====================

	private static PlanSnapshot fullSnapshot() {
		return new PlanSnapshot(
			List.of(new PlanSnapshot.AgentSnapshot("coder", "codex",
				List.of("coding", "git"), "workspace-write", true)),
			Set.of("coding", "git"), List.of(), Set.of("codex"), "policy-v1", Map.of());
	}

	private static PlanningRequest readOnlyRequest(String goal) {
		return new PlanningRequest("task-x", goal, HermesPlanner.NAME, null, "prompt-v1",
			Map.of(), snapshot(), Map.of("executionMode", "READ_ONLY"));
	}

	private static List<String> stepTypes(PlanDraft draft) {
		return draft.steps().stream().map(s -> s.executionType().name()).toList();
	}

	/** 场景 A：README_ONLY + 搜索/读取/分析 → search → read → AI → bookkeeping（统一重排 + 分析词触发 AI）。 */
	@Test
	void readOnlyMixedAnalysisGoalProducesSearchReadAiChain() {
		PlanDraft draft = planner.plan(readOnlyRequest(
			"搜索 ToolExecutionService，读取 execution/tool/ToolExecutionService.java，分析错误提示"));

		assertEquals(List.of("TOOL_STEP", "TOOL_STEP", "AI_STEP", "SYSTEM_STEP"),
			stepTypes(draft),
			"README_ONLY mixed plan 必须重排为 search→read→AI→bookkeeping");
		PlanStep ai = draft.steps().stream()
			.filter(s -> s.executionType() == StepExecutionType.AI_STEP)
			.findFirst().orElseThrow();
		assertFalse(ai.requiresWorkspaceChange(), "README_ONLY AI_STEP 不得要求 workspace change");
	}

	/** 场景 B：README_ONLY + 读取并检查可维护性 → read → AI → bookkeeping（“检查”分析语义触发 AI）。 */
	@Test
	void readOnlyCheckMaintainabilityGoalProducesReadAiChain() {
		PlanDraft draft = planner.plan(readOnlyRequest(
			"读取 execution/tool/ToolExecutionService.java 并检查可维护性"));

		assertEquals(List.of("TOOL_STEP", "AI_STEP", "SYSTEM_STEP"),
			stepTypes(draft),
			"检查可维护性 → read→AI→bookkeeping");
	}

	/** 场景 C：README_ONLY + 纯工具命令 → 仍纯 TOOL，无 AI（不强制 AI）。 */
	@Test
	void readOnlyPureToolCommandGoalStaysPureTool() {
		PlanDraft draft = planner.plan(readOnlyRequest("git branch"));

		assertEquals(List.of("TOOL_STEP", "SYSTEM_STEP"), stepTypes(draft),
			"git branch → 纯 TOOL→bookkeeping，无 AI");
	}

	/** 场景 D：README_ONLY + 纯解释/分析目标（无 TOOL 词）→ AI → bookkeeping（纯 AI 不重排）。 */
	@Test
	void readOnlyPureExplanationGoalProducesAiOnly() {
		PlanDraft draft = planner.plan(readOnlyRequest("解释这个项目的整体架构"));

		assertEquals(List.of("AI_STEP", "SYSTEM_STEP"), stepTypes(draft),
			"纯解释目标 → AI→bookkeeping");
	}

	/** 场景 E：README_WRITE 修改目标 → PRE_AI → AI/Proposal → patch.apply → POST_AI/verify → bookkeeping。 */
	@Test
	void readWriteFullChainUnchanged() {
		PlanDraft draft = planner.plan(readWriteRequest(
			"搜索 ToolExecutionService，读取 execution/tool/ToolExecutionService.java，修复错误提示，然后编译和 git diff --check"));

		assertEquals(List.of("TOOL_STEP", "TOOL_STEP", "AI_STEP", "TOOL_STEP",
				"TOOL_STEP", "TOOL_STEP", "SYSTEM_STEP"), stepTypes(draft),
			"README_WRITE → search→read→AI(Proposal)→patch.apply→compile→diff_check→bookkeeping");
	}

	/** 统一规则集成：README_ONLY mixed plan 的 AI_STEP 同样消费 PRE_AI artifacts（contract 一致）。 */
	@Test
	void readOnlyMixedAiConsumesPreAiArtifacts() {
		PlanDraft draft = planner.plan(readOnlyRequest(
			"搜索 ToolExecutionService，读取 execution/tool/ToolExecutionService.java，分析错误提示"));

		PlanStep ai = draft.steps().stream()
			.filter(s -> s.executionType() == StepExecutionType.AI_STEP)
			.findFirst().orElseThrow();
		List<String> preAiIds = draft.steps().stream()
			.filter(s -> s.executionType() == StepExecutionType.TOOL_STEP)
			.filter(s -> !s.expectedArtifacts().isEmpty())
			.map(PlanStep::id).toList();
		List<String> fromSteps = ai.inputArtifacts().stream()
			.map(ArtifactReference::fromStepId).toList();
		assertTrue(fromSteps.containsAll(preAiIds),
			"README_ONLY AI_STEP 必须消费全部 PRE_AI artifacts: " + fromSteps + " vs " + preAiIds);
		assertTrue(ai.inputArtifacts().stream().allMatch(ArtifactReference::required),
			"README_ONLY inputArtifacts 同样必须 required=true");
		for (String preAiId : preAiIds) {
			assertTrue(draft.dependencies().contains(
				new com.aidevos.orchestrator.plan.Dependency(preAiId, ai.id(), true)),
				"README_ONLY 也必须存在 PRE_AI→AI required dependency: " + preAiId);
		}
	}

	/** 统一规则集成：README_ONLY mixed plan 送入 PlanValidator → valid 且无 DEPENDENCY_DUPLICATE。
	 * READ-ONLY-ANALYST-AGENT-V1：snapshot 需含 analyst（READ_ONLY AI_STEP 分配 analyst）。 */
	@Test
	void readOnlyMixedPlanPassesPlanValidator() {
		// fullSnapshot() + analyst：README_ONLY AI_STEP 现在分配 analyst（codex/analysis/read-only）
		PlanSnapshot analystSnapshot = new PlanSnapshot(
			List.of(
				new PlanSnapshot.AgentSnapshot("coder", "codex",
					List.of("coding", "git"), "standard", true),
				new PlanSnapshot.AgentSnapshot("analyst", "codex",
					List.of("analysis", "read-only"), "read-only", true)),
			Set.of("coding", "git", "analysis", "read-only"), List.of(), Set.of("codex"),
			"policy-v1", Map.of("executionMode", "READ_ONLY", "taskType", "project-analysis"));
		PlanningRequest request = new PlanningRequest("task-x",
			"搜索 ToolExecutionService，读取 execution/tool/ToolExecutionService.java，分析错误提示",
			HermesPlanner.NAME, null, "prompt-v1", Map.of(), analystSnapshot,
			Map.of("executionMode", "READ_ONLY", "taskType", "project-analysis"));

		PlanDraft draft = planner.plan(request);

		com.aidevos.orchestrator.plan.Plan plan = draft.toPlan();
		com.aidevos.orchestrator.plan.PlanValidationResult result =
			new com.aidevos.orchestrator.plan.PlanValidator().validate(plan);
		assertTrue(result.valid(),
			"README_ONLY mixed Plan 必须通过 PlanValidator，errors=" + result.errors());
		assertFalse(result.errors().stream().anyMatch(e -> e.contains("DEPENDENCY_DUPLICATE")),
			"不得出现 DEPENDENCY_DUPLICATE: " + result.errors());
	}
}
