package com.aidevos.orchestrator.planner;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import com.aidevos.orchestrator.plan.ArtifactReference;
import com.aidevos.orchestrator.plan.Dependency;
import com.aidevos.orchestrator.plan.PlanSnapshot;
import com.aidevos.orchestrator.plan.PlanStep;
import com.aidevos.orchestrator.plan.StepExecutionType;
import com.aidevos.orchestrator.taskcenter.ExecutionMode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PLAN VERIFICATION HARNESS —— 场景矩阵 + 历史 blocker 反例固化（支柱 1+2）。
 *
 * 所有场景通过 PlanVerificationHarness 走"正式创建等价验证链"：
 *   HermesPlanner.plan → PlanDraft.toPlan → PlanValidator.validate
 *     → ExecutablePlanGuard.errors（runtime snapshot + TaskCenterService 等价 metadata）
 *
 * 规则：
 * - 已修复 blocker → 必须 PASS（verifyValid）
 * - 当前未修复 blocker → verifyInvalid + 明确记录 KNOWN CURRENT FAILURE（不隐藏、不 mock Guard）
 * - 不复制 Validator/Guard 规则到测试代码
 */
class PlanVerificationHarnessTest {

	private final HermesPlanner planner = new HermesPlanner();

	// ==================== 场景矩阵（A-F，参数化） ====================

	private static Stream<Arguments> scenarioMatrix() {
		return Stream.of(
			// A. READ_ONLY pure tool
			Arguments.of("A. READ_ONLY pure tool",
				"git branch", ExecutionMode.READ_ONLY, "/workspace",
				true, null,
				List.of("TOOL_STEP", "SYSTEM_STEP")),
			// B. READ_ONLY project analysis（analyst selection 统一后 → analyst → VALID）
			Arguments.of("B. READ_ONLY project analysis",
				"分析项目结构", ExecutionMode.READ_ONLY, "/workspace",
				true, null,
				List.of("AI_STEP")),
			// C. READ_ONLY mixed（search→read→AI analysis→bookkeeping → analyst → VALID）
			Arguments.of("C. READ_ONLY mixed",
				"搜索 ToolExecutionService，读取相关文件，分析错误提示",
				ExecutionMode.READ_ONLY, "/workspace",
				true, null,
				List.of("TOOL_STEP", "TOOL_STEP", "AI_STEP", "SYSTEM_STEP")),
			// D. READ_WRITE mixed（search→read→AI Proposal→patch.apply→compile→diff-check）
			Arguments.of("D. READ_WRITE mixed",
				"搜索 ToolExecutionService，读取相关文件，修复错误提示，然后编译和 git diff --check",
				ExecutionMode.READ_WRITE, "/workspace",
				true, null,
				List.of("TOOL_STEP", "TOOL_STEP", "AI_STEP", "TOOL_STEP", "TOOL_STEP",
					"TOOL_STEP", "SYSTEM_STEP")),
			// E. pure READ_WRITE AI change（AI Proposal → patch.apply → bookkeeping）
			Arguments.of("E. pure READ_WRITE AI change",
				"修复 UserService 的导入错误", ExecutionMode.READ_WRITE, "/workspace",
				true, null,
				List.of("AI_STEP", "TOOL_STEP", "SYSTEM_STEP")),
			// F. existence check（纯 TOOL，无 AI）
			Arguments.of("F. existence check",
				"检查 README.md 是否存在", ExecutionMode.READ_ONLY, "/workspace",
				true, null,
				List.of("TOOL_STEP", "SYSTEM_STEP")));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("scenarioMatrix")
	void scenarioMatrix(String name, String goal, ExecutionMode mode, String workspace,
			boolean expectValid, String expectedErrorCode, List<String> expectedStepTypes) {
		if (expectValid) {
			PlanVerificationHarness.VerificationResult result =
				PlanVerificationHarness.verifyValid(planner, goal, mode, workspace);
			assertEquals(expectedStepTypes,
				result.draft().steps().stream().map(s -> s.executionType().name()).toList(),
				name + " 步骤结构不符");
		}
		else {
			PlanVerificationHarness.VerificationResult result =
				PlanVerificationHarness.verifyInvalid(planner, goal, mode, workspace,
					expectedErrorCode);
			// KNOWN CURRENT FAILURE：结构必须仍满足目标，失败来自 agent 契约（不 mock Guard）
			assertEquals(expectedStepTypes,
				result.draft().steps().stream().map(s -> s.executionType().name()).toList(),
				name + " 步骤结构必须正确（失败仅因 agent 契约）");
		}
	}

	// ==================== 历史 blocker 反例固化 ====================

	/** 1. PROJECT_ANALYSIS_SHORT_CIRCUITS_TOOL_ROUTING（f15d1fb 修复）：TOOL intent 不得被短路成 analyze-project。 */
	@Test
	void blocker1_projectAnalysisShortCircuitsToolRouting_fixed() {
		PlanVerificationHarness.VerificationResult result =
			PlanVerificationHarness.verifyValid(planner, "git branch",
				ExecutionMode.READ_ONLY, "/workspace");
		assertTrue(result.draft().steps().stream().anyMatch(s ->
			s.executionType() == StepExecutionType.TOOL_STEP
				&& "git".equals(s.toolName())
				&& "branch".equals(s.toolArguments().get("command"))),
			"git branch 必须生成 TOOL_STEP git/branch");
		assertFalse(result.draft().steps().stream()
			.anyMatch(s -> "analyze-project".equals(s.id())),
			"不得被 project-analysis 短路成 analyze-project AI_STEP");
	}

	/** 2. PROJECT_ANALYSIS_GUARD_REJECTS_TOOL_STEPS（5e25c51 修复）：guard 只约束 AI_STEP，不拒绝 TOOL_STEP。 */
	@Test
	void blocker2_projectAnalysisGuardRejectsToolSteps_fixed() {
		// 纯 TOOL plan（git branch）→ guard 必须放行（verifyValid 内部断言 guard 无 error）
		PlanVerificationHarness.verifyValid(planner, "git branch",
			ExecutionMode.READ_ONLY, "/workspace");
		// 混合链中的 TOOL_STEP 同样不被 guard 的 analysis 契约拒绝（README_WRITE 已 PASS 于场景 D）
		PlanVerificationHarness.verifyValid(planner,
			"搜索 ToolExecutionService，读取相关文件，修复错误提示，然后编译",
			ExecutionMode.READ_WRITE, "/workspace");
	}

	/** 3. PLAN_MISSING_AI_STEP（a3aac2d 修复）：READ_WRITE + 维护型修改词必须生成 AI_STEP（fail-closed）。 */
	@Test
	void blocker3_planMissingAiStep_fixed() {
		PlanVerificationHarness.VerificationResult result =
			PlanVerificationHarness.verifyValid(planner, "对错误提示做最小可维护性改进",
				ExecutionMode.READ_WRITE, "/workspace");
		assertTrue(result.draft().steps().stream().anyMatch(s ->
			s.executionType() == StepExecutionType.AI_STEP),
			"维护型修改 goal 必须生成 AI_STEP（PLAN_MISSING_AI_STEP 回归）");
	}

	/** 4. DEPENDENCY_DUPLICATE（5e08baa 修复）：同一 from/to 依赖唯一，required=true 胜出。 */
	@Test
	void blocker4_dependencyDuplicate_fixed() {
		PlanVerificationHarness.VerificationResult result =
			PlanVerificationHarness.verifyValid(planner,
				"搜索 ToolExecutionService，读取相关文件，修复错误提示",
				ExecutionMode.READ_WRITE, "/workspace");
		assertFalse(result.allErrors().stream()
			.anyMatch(e -> e.contains("DEPENDENCY_DUPLICATE")),
			"不得出现 DEPENDENCY_DUPLICATE: " + result.allErrors());
		// step-2(read) → step-3(AI) 只能一条且 required=true
		assertEquals(1, result.draft().dependencies().stream()
			.filter(d -> "step-2".equals(d.fromStepId()) && "step-3".equals(d.toStepId()))
			.count(), "step-2->step-3 必须恰好 1 条");
		assertTrue(result.draft().dependencies().contains(
			new Dependency("step-2", "step-3", true)),
			"step-2->step-3 必须 required=true");
	}

	/** 5. TOOL_ARTIFACT_HANDOFF_MISSING（2cbc391 修复）：AI_STEP 必须消费全部 PRE_AI artifacts。 */
	@Test
	void blocker5_toolArtifactHandoffMissing_fixed() {
		PlanVerificationHarness.VerificationResult result =
			PlanVerificationHarness.verifyValid(planner,
				"搜索 ToolExecutionService，读取相关文件，修复错误提示",
				ExecutionMode.READ_WRITE, "/workspace");
		PlanStep ai = result.draft().steps().stream()
			.filter(s -> s.executionType() == StepExecutionType.AI_STEP)
			.findFirst().orElseThrow();
		// STRUCTURED-CODE-CHANGE-EXECUTOR-V1：PRE_AI 只统计第一个 AI_STEP 之前的 TOOL_STEP
		// （AI 之后的 patch.apply 自带 expectedArtifacts，不是 PRE_AI producer）。
		List<String> preAiIds = new java.util.ArrayList<>();
		boolean seenAi = false;
		for (com.aidevos.orchestrator.plan.PlanStep step : result.draft().steps()) {
			if (step.executionType() == StepExecutionType.AI_STEP) {
				seenAi = true;
				continue;
			}
			if (!seenAi && step.executionType() == StepExecutionType.TOOL_STEP
					&& !step.expectedArtifacts().isEmpty()) {
				preAiIds.add(step.id());
			}
		}
		List<String> fromSteps = ai.inputArtifacts().stream()
			.map(ArtifactReference::fromStepId).toList();
		assertTrue(fromSteps.containsAll(preAiIds),
			"AI_STEP inputArtifacts 必须引用全部 PRE_AI: " + fromSteps + " vs " + preAiIds);
		assertTrue(ai.inputArtifacts().stream().allMatch(ArtifactReference::required),
			"ArtifactReference 必须 required=true");
	}

	/** 6. READ-ONLY-ANALYST-AGENT-V1 已修复：README_ONLY mixed AI_STEP 现在分配 analyst → VALID。
	 * 同时验证 artifact capability 对齐（codex-result，消除 EXPECTED_ARTIFACT_UNSUPPORTED_BY_EXECUTOR）。 */
	@Test
	void blocker6_readOnlyMixedAssignsAnalyst_valid() {
		PlanVerificationHarness.VerificationResult result =
			PlanVerificationHarness.verifyValid(planner,
				"搜索 ToolExecutionService，读取相关文件，分析错误提示",
				ExecutionMode.READ_ONLY, "/workspace");
		PlanStep ai = result.draft().steps().stream()
			.filter(s -> s.executionType() == StepExecutionType.AI_STEP)
			.findFirst().orElseThrow();
		assertEquals("analyst", ai.assignment().agentName(),
			"README_ONLY AI_STEP 必须分配 analyst");
		assertFalse(ai.requiresWorkspaceChange(), "README_ONLY AI_STEP 不得要求 workspace change");
		// artifact capability 对齐：codex-result/text/plain（CodexExecutor 支持）
		assertEquals("codex-result", ai.expectedArtifacts().getFirst().type(),
			"README_ONLY 产物必须是 codex-result（与 CodexExecutor 支持一致）");
	}

	/** 6d. READ_ONLY pure AI analysis（无 TOOL）→ analyst → VALID。 */
	@Test
	void readOnlyPureAiAnalysisAssignsAnalyst() {
		PlanVerificationHarness.VerificationResult result =
			PlanVerificationHarness.verifyValid(planner,
				"分析这个项目的整体架构",
				ExecutionMode.READ_ONLY, "/workspace");
		PlanStep ai = result.draft().steps().stream()
			.filter(s -> s.executionType() == StepExecutionType.AI_STEP)
			.findFirst().orElseThrow();
		assertEquals("analyst", ai.assignment().agentName(),
			"纯 READ_ONLY AI analysis 必须分配 analyst");
		assertEquals("codex-result", ai.expectedArtifacts().getFirst().type());
	}

	/** 6e. READ_WRITE AI change → coder（不切 analyst）；写入由 patch.apply 承担。 */
	@Test
	void readWriteAiChangeAssignsCoder() {
		PlanVerificationHarness.VerificationResult result =
			PlanVerificationHarness.verifyValid(planner,
				"修复 UserService 的导入错误",
				ExecutionMode.READ_WRITE, "/workspace");
		PlanStep ai = result.draft().steps().stream()
			.filter(s -> s.executionType() == StepExecutionType.AI_STEP)
			.findFirst().orElseThrow();
		assertEquals("coder", ai.assignment().agentName(),
			"READ_WRITE AI_CHANGE 必须分配 coder");
		assertFalse(ai.requiresWorkspaceChange(),
			"STRUCTURED-CODE-CHANGE-EXECUTOR-V1：AI_STEP 不再要求 workspace change");
		assertTrue(result.draft().steps().stream().anyMatch(s ->
				s.executionType() == StepExecutionType.TOOL_STEP
					&& "patch".equals(s.toolName()) && s.requiresWorkspaceChange()),
			"patch.apply TOOL_STEP 必须承担 requiresWorkspaceChange");
	}

	/** 7. 环境无合格 analyst（只有 workspace-write coder）→ planner fail-closed：PROJECT_ANALYSIS_AGENT_REQUIRED。
	 * （guard 层 coder 冒充只读的 READ_ONLY_AGENT_REQUIRED 由 ExecutablePlanGuardTest 覆盖） */
	@Test
	void blocker6b_noAnalystInEnvironment_failsClosed_invalid() {
		PlanSnapshot coderOnly = new PlanSnapshot(
			List.of(new PlanSnapshot.AgentSnapshot("coder", "codex",
				List.of("coding", "git"), "workspace-write", true)),
			Set.of("coding", "git"), List.of(), Set.of("codex"), "policy-v1",
			PlanVerificationHarness.planningMetadata(ExecutionMode.READ_ONLY, "/workspace"));
		PlanVerificationHarness.verifyInvalid(planner,
			"搜索 ToolExecutionService，读取相关文件，分析错误提示",
			ExecutionMode.READ_ONLY, "/workspace", coderOnly,
			"PROJECT_ANALYSIS_AGENT_REQUIRED");
	}

	/** 8. analyst 缺 analysis capability → planner 找不到合格 analyst → fail-closed。
	 * （guard 层 PROJECT_ANALYSIS_CAPABILITY_REQUIRED 由 ExecutablePlanGuardTest 覆盖） */
	@Test
	void blocker6c_analystWithoutAnalysisCapability_invalid() {
		PlanSnapshot badAnalyst = new PlanSnapshot(
			List.of(
				new PlanSnapshot.AgentSnapshot("coder", "codex",
					List.of("coding", "git"), "standard", true),
				new PlanSnapshot.AgentSnapshot("analyst", "codex",
					List.of("read-only"), "read-only", true)),
			Set.of("coding", "git", "read-only"), List.of(), Set.of("codex"),
			"policy-v1",
			PlanVerificationHarness.planningMetadata(ExecutionMode.READ_ONLY, "/workspace"));
		PlanVerificationHarness.verifyInvalid(planner,
			"搜索 ToolExecutionService，读取相关文件，分析错误提示",
			ExecutionMode.READ_ONLY, "/workspace", badAnalyst,
			"PROJECT_ANALYSIS_AGENT_REQUIRED");
	}
}
