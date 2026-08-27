package com.aidevos.orchestrator.plan;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecutablePlanGuardTest {

	private static PlanSnapshot projectAnalysisSnapshot(List<PlanSnapshot.AgentSnapshot> agents) {
		return new PlanSnapshot(agents, Set.of("analysis", "read-only"), List.of(),
			Set.of("codex", "mock"), "v1",
			Map.of("taskType", "project-analysis", "executionMode", "READ_ONLY"));
	}

	private static PlanStep aiStep(String id, AgentAssignment assignment,
			Map<String, Object> parameters, List<ExpectedArtifact> artifacts) {
		return new PlanStep(id, "Analysis", "Analyze", StepStatus.PLANNED, assignment,
			parameters, List.of(), null, null, Map.of(), artifacts,
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, null, false,
			StepExecutionType.AI_STEP);
	}

	private static PlanStep toolStep(String id, String toolName, Map<String, Object> toolArguments) {
		return new PlanStep(id, "Tool", "Deterministic tool", StepStatus.PLANNED,
			new AgentAssignment("coder", List.of("coding", "git"), List.of()), Map.of(),
			List.of(), "deterministic", toolName, toolArguments, List.of(),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, null, false,
			StepExecutionType.TOOL_STEP);
	}

	private static PlanStep systemStep(String id) {
		return new PlanStep(id, "System", "System action", StepStatus.PLANNED,
			new AgentAssignment("coder", List.of("coding", "git"), List.of()),
			Map.of("action", "run-bookkeeping"), List.of(), null, null, Map.of(), List.of(),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, null, false,
			StepExecutionType.SYSTEM_STEP);
	}

	private static Plan planWith(PlanSnapshot snapshot, List<PlanStep> steps) {
		return new Plan("plan", 1, "goal", PlanStatus.DRAFT, steps, List.of(), snapshot,
			Instant.now());
	}

	@Test
	void rejectsMockAndUnsupportedArtifactForReadOnlyProjectAnalysis() {
		PlanSnapshot snapshot = new PlanSnapshot(List.of(
			new PlanSnapshot.AgentSnapshot("planner", "mock", List.of("analysis"), null, true)),
			Set.of("analysis"), List.of(), Set.of("mock"), "v1",
			Map.of("taskType", "project-analysis", "executionMode", "READ_ONLY"));
		PlanStep step = new PlanStep("analysis", "Analysis", "Analyze", StepStatus.PLANNED,
			new AgentAssignment("planner", List.of("analysis"), List.of()), Map.of(), List.of(),
			null, null, Map.of(),
			List.of(new ExpectedArtifact("result", "result", "application/json", true, 1)),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false);
		Plan plan = new Plan("plan", 1, "Analyze", PlanStatus.DRAFT, List.of(step), List.of(),
			snapshot, Instant.now());

		List<String> errors = ExecutablePlanGuard.errors(plan);

		assertTrue(errors.contains("PROJECT_ANALYSIS_MOCK_EXECUTOR_FORBIDDEN:analysis"));
		assertTrue(errors.contains("READ_ONLY_AGENT_REQUIRED:analysis"));
	}

	@Test
	void acceptsCodexReadOnlyContract() {
		PlanSnapshot snapshot = new PlanSnapshot(List.of(
			new PlanSnapshot.AgentSnapshot("analyst", "codex",
				List.of("analysis", "read-only"), "read-only", true)),
			Set.of("analysis", "read-only"), List.of(), Set.of("codex"), "v1",
			Map.of("taskType", "project-analysis", "executionMode", "READ_ONLY"));
		PlanStep step = new PlanStep("analysis", "Analysis", "Analyze", StepStatus.PLANNED,
			new AgentAssignment("analyst", List.of("analysis", "read-only"), List.of()),
			Map.of("sandbox", "read-only"), List.of(), null, null, Map.of(),
			List.of(new ExpectedArtifact("analysis-result", "analysis-result.json", "application/json",
				true, 1)), RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false);
		Plan plan = new Plan("plan", 1, "Analyze", PlanStatus.DRAFT, List.of(step), List.of(),
			snapshot, Instant.now());

		assertTrue(ExecutablePlanGuard.errors(plan).isEmpty());
	}

	// ==================== PROJECT-ANALYSIS-GUARD-TOOL-COMPAT-FIX-V1 ====================

	/** 1. project-analysis + AI_STEP + 无 analysis capability → 仍拒绝。 */
	@Test
	void projectAnalysisAiStepWithoutAnalysisCapabilityStillRejected() {
		PlanSnapshot snapshot = projectAnalysisSnapshot(List.of(
			new PlanSnapshot.AgentSnapshot("coder", "codex",
				List.of("coding", "git"), "read-only", true)));
		PlanStep step = aiStep("ai-1",
			new AgentAssignment("coder", List.of("coding", "git"), List.of()),
			Map.of("sandbox", "read-only"),
			List.of(new ExpectedArtifact("analysis-result", "analysis-result.json", "application/json",
				true, 1)));

		List<String> errors = ExecutablePlanGuard.errors(planWith(snapshot, List.of(step)));

		assertTrue(errors.contains("PROJECT_ANALYSIS_CAPABILITY_REQUIRED:ai-1"),
			"AI_STEP 缺少 analysis capability 必须仍被拒绝");
	}

	/** 2. project-analysis + AI_STEP + 非 read-only agent → 仍拒绝。 */
	@Test
	void projectAnalysisAiStepWithWriteAgentStillRejected() {
		PlanSnapshot snapshot = projectAnalysisSnapshot(List.of(
			new PlanSnapshot.AgentSnapshot("analyst", "codex",
				List.of("analysis"), "workspace-write", true)));
		PlanStep step = aiStep("ai-2",
			new AgentAssignment("analyst", List.of("analysis"), List.of()),
			Map.of("sandbox", "read-only"),
			List.of(new ExpectedArtifact("analysis-result", "analysis-result.json", "application/json",
				true, 1)));

		List<String> errors = ExecutablePlanGuard.errors(planWith(snapshot, List.of(step)));

		assertTrue(errors.contains("READ_ONLY_AGENT_REQUIRED:ai-2"),
			"AI_STEP 非 read-only agent 必须仍被拒绝");
	}

	/** 3. project-analysis + 合法 analysis READ_ONLY AI_STEP → PASS。 */
	@Test
	void projectAnalysisValidAiStepPasses() {
		PlanSnapshot snapshot = projectAnalysisSnapshot(List.of(
			new PlanSnapshot.AgentSnapshot("analyst", "codex",
				List.of("analysis", "read-only"), "read-only", true)));
		PlanStep step = aiStep("ai-3",
			new AgentAssignment("analyst", List.of("analysis", "read-only"), List.of()),
			Map.of("sandbox", "read-only"),
			List.of(new ExpectedArtifact("analysis-result", "analysis-result.json", "application/json",
				true, 1)));

		assertTrue(ExecutablePlanGuard.errors(planWith(snapshot, List.of(step))).isEmpty(),
			"合法 analysis READ_ONLY AI_STEP 必须通过");
	}

	/** 4. project-analysis + TOOL_STEP git branch → 不报 AI agent 契约错误。 */
	@Test
	void projectAnalysisToolStepGitBranchPassesGuard() {
		PlanSnapshot snapshot = projectAnalysisSnapshot(List.of());
		PlanStep step = toolStep("tool-1", "git", Map.of("command", "branch"));

		List<String> errors = ExecutablePlanGuard.errors(planWith(snapshot, List.of(step)));

		assertFalse(errors.contains("PROJECT_ANALYSIS_CAPABILITY_REQUIRED:tool-1"),
			"TOOL_STEP 不得被要求 analysis capability");
		assertFalse(errors.contains("READ_ONLY_AGENT_REQUIRED:tool-1"),
			"TOOL_STEP 不得被要求 read-only agent");
	}

	/** 5. project-analysis + TOOL_STEP validation/diff_check → PASS guard。 */
	@Test
	void projectAnalysisToolStepValidationPassesGuard() {
		PlanSnapshot snapshot = projectAnalysisSnapshot(List.of());
		PlanStep step = toolStep("tool-2", "validation", Map.of("command", "diff_check"));

		assertTrue(ExecutablePlanGuard.errors(planWith(snapshot, List.of(step))).isEmpty(),
			"TOOL_STEP validation/diff_check 必须通过 guard");
	}

	/** 6. project-analysis + TOOL_STEP fs.exists → PASS guard。 */
	@Test
	void projectAnalysisToolStepFsExistsPassesGuard() {
		PlanSnapshot snapshot = projectAnalysisSnapshot(List.of());
		PlanStep step = toolStep("tool-3", "fs", Map.of("command", "exists",
			"args", List.of("README.md")));

		assertTrue(ExecutablePlanGuard.errors(planWith(snapshot, List.of(step))).isEmpty(),
			"TOOL_STEP fs.exists 必须通过 guard");
	}

	/** 7. project-analysis + SYSTEM_STEP bookkeeping → PASS guard。 */
	@Test
	void projectAnalysisSystemStepPassesGuard() {
		PlanSnapshot snapshot = projectAnalysisSnapshot(List.of());

		assertTrue(ExecutablePlanGuard.errors(planWith(snapshot, List.of(systemStep("sys-1")))).isEmpty(),
			"SYSTEM_STEP 必须通过 guard（不要求 analysis agent）");
	}

	/** 8. 混合 AI_STEP + TOOL_STEP + SYSTEM_STEP → 只校验 AI_STEP 的 analysis/read-only 契约。 */
	@Test
	void mixedPlanOnlyValidatesAiStepAgentContract() {
		PlanSnapshot snapshot = projectAnalysisSnapshot(List.of(
			new PlanSnapshot.AgentSnapshot("coder", "codex",
				List.of("coding", "git"), "read-only", true)));
		PlanStep ai = aiStep("ai-4",
			new AgentAssignment("coder", List.of("coding", "git"), List.of()),
			Map.of("sandbox", "read-only"),
			List.of(new ExpectedArtifact("codex-result", "codex-result.txt", "text/plain",
				true, 1)));
		PlanStep tool = toolStep("tool-4", "git", Map.of("command", "branch"));
		PlanStep sys = systemStep("sys-2");

		List<String> errors = ExecutablePlanGuard.errors(
			planWith(snapshot, List.of(ai, tool, sys)));

		assertTrue(errors.contains("PROJECT_ANALYSIS_CAPABILITY_REQUIRED:ai-4"),
			"混合 Plan 中 AI_STEP 仍必须校验 analysis capability");
		assertFalse(errors.stream().anyMatch(e -> e.endsWith(":tool-4") || e.endsWith(":sys-2")),
			"混合 Plan 中 TOOL_STEP/SYSTEM_STEP 不得报 AI agent 契约错误");
	}

	/** 9. READ_WRITE Plan → 不受影响（非 project-analysis 直接返回无错误）。 */
	@Test
	void readWritePlanUnaffected() {
		PlanSnapshot snapshot = new PlanSnapshot(List.of(), Set.of(), List.of(), Set.of(),
			"v1", Map.of("executionMode", "READ_WRITE"));
		PlanStep tool = toolStep("tool-5", "git", Map.of("command", "branch"));

		assertTrue(ExecutablePlanGuard.errors(planWith(snapshot, List.of(tool))).isEmpty(),
			"READ_WRITE Plan 不受 project-analysis guard 影响");
	}
}
