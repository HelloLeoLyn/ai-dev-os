package com.aidevos.orchestrator.planner;

import java.util.List;
import java.util.Map;
import java.util.Set;

import com.aidevos.orchestrator.plan.Dependency;
import com.aidevos.orchestrator.plan.Plan;
import com.aidevos.orchestrator.plan.PlanSnapshot;
import com.aidevos.orchestrator.plan.PlanValidationResult;
import com.aidevos.orchestrator.plan.PlanValidator;
import com.aidevos.orchestrator.plan.StepExecutionType;
import com.aidevos.orchestrator.tool.ToolAccess;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HermesMultiStepPlannerTest {

	private final HermesPlanner planner = new HermesPlanner();
	private final PlanValidator validator = new PlanValidator();

	@Test
	void shouldGenerateValidatedFourStepDevelopmentPlan() {
		PlanDraft draft = planner.plan(request(snapshot()));
		Plan plan = draft.toPlan();

		assertEquals(List.of("browser-inspect", "mcp-read", "code-fix", "browser-verify"),
			plan.steps().stream().map(step -> step.id()).toList());
		assertEquals(List.of("browser-agent", "mcp-reader", "coder", "tester"),
			plan.steps().stream().map(step -> step.assignment().agentName()).toList());
		assertEquals(List.of(
			new Dependency("browser-inspect", "mcp-read", true),
			new Dependency("browser-inspect", "code-fix", true),
			new Dependency("mcp-read", "code-fix", true),
			new Dependency("code-fix", "browser-verify", true)), plan.dependencies());
		assertEquals(List.of("screenshot", "mcp-text", "git-diff", "screenshot"),
			plan.steps().stream().map(step -> step.expectedArtifacts().getFirst().type()).toList());
		assertEquals(List.of("browserEvidence", "sourceContext"),
			plan.steps().get(2).inputArtifacts().stream().map(reference -> reference.inputKey())
				.toList());
		assertTrue(validator.validate(plan).valid());
		assertTrue(plan.steps().get(2).requiresWorkspaceChange());
	}

	@Test
	void validatorShouldRejectUnknownAgentAndTool() {
		PlanSnapshot invalidSnapshot = new PlanSnapshot(snapshot().agents().stream()
			.filter(agent -> !"tester".equals(agent.name())).toList(), snapshot().capabilities(),
			List.of(), snapshot().executors(), "policy-v1", Map.of());

		PlanValidationResult validation = validator.validate(planner.plan(request(invalidSnapshot))
			.toPlan());

		assertFalse(validation.valid());
		assertTrue(validation.errors().contains("UNKNOWN_AGENT:tester"));
		assertTrue(validation.errors().contains("UNKNOWN_TOOL:filesystem/read_text_file"));
	}

	@Test
	void shouldRetainSingleStepCompatibilityUnlessMultiAgentRequested() {
		PlanningRequest request = new PlanningRequest("single", "Analyze only", HermesPlanner.NAME,
			null, "prompt-v1", Map.of(), snapshot(), Map.of());

		PlanDraft draft = planner.plan(request);

		// READ-ONLY-ANALYST-AGENT-V1："Analyze only" 被 needsAiSynthesis（analy）识别为
		// AI 分析 intent → 走 naturalPlan（AI_STEP + bookkeeping），不再是 fallback 单步。
		assertEquals(List.of("AI_STEP", "SYSTEM_STEP"),
			draft.steps().stream().map(s -> s.executionType().name()).toList(),
			"分析类 goal 生成 AI_STEP + bookkeeping");
		assertEquals("step-1", draft.steps().getFirst().id());
	}

	@Test
	void shouldRouteReadWriteSingleStepToCoderWithProposalContract() {
		PlanSnapshot ordered = new PlanSnapshot(List.of(
			new PlanSnapshot.AgentSnapshot("planner", "mock", List.of("planning", "analysis"),
				null, true),
			new PlanSnapshot.AgentSnapshot("analyst", "codex", List.of("analysis", "read-only"),
				"read-only", true),
			new PlanSnapshot.AgentSnapshot("coder", "codex", List.of("coding", "git"),
				"standard", true)),
			Set.of("planning", "analysis", "read-only", "coding", "git"), List.of(),
			Set.of("mock", "codex"), "policy-v1", Map.of("executionMode", "READ_WRITE"));
		PlanningRequest request = new PlanningRequest("write", "Implement the migration",
			HermesPlanner.NAME, null, "prompt-v1", Map.of(), ordered,
			Map.of("executionMode", "READ_WRITE"));

		PlanDraft draft = planner.plan(request);
		var step = draft.steps().getFirst();

		assertEquals("coder", step.assignment().agentName());
		assertEquals(List.of("coding", "git"), step.assignment().requiredCapabilities());
		// STRUCTURED-CODE-CHANGE-EXECUTOR-V1：AI_STEP 产出 code-change-proposal artifact
		assertEquals(1, step.expectedArtifacts().size());
		assertEquals("code-change-proposal", step.expectedArtifacts().getFirst().type());
		assertEquals("code-change-proposal.json", step.expectedArtifacts().getFirst().name());
		assertEquals("application/json", step.expectedArtifacts().getFirst().mediaType());
		assertTrue(step.expectedArtifacts().getFirst().required());
		assertEquals(1, step.expectedArtifacts().getFirst().minimumCount());
		assertFalse(step.requiresWorkspaceChange());
		assertEquals("read-only", step.parameters().get("sandbox"));
		assertEquals("code-change-proposal", step.parameters().get("outputSchema"));
		assertTrue(draft.steps().stream().anyMatch(s ->
			s.executionType() == StepExecutionType.TOOL_STEP
				&& "patch".equals(s.toolName()) && s.requiresWorkspaceChange()),
			"patch.apply TOOL_STEP 必须存在并承担 requiresWorkspaceChange");
	}

	@Test
	void toolchainPlanClassifiesFixCompileAndTestSteps() {
		PlanningRequest request = new PlanningRequest("user-fix",
			"修改 UserService 中的一个 bug，然后编译并运行 UserServiceTest。", HermesPlanner.NAME,
			null, "prompt-v1",
			Map.of("toolPlan", true, "workspace", "/tmp/user-service", "module", "user-service"),
			snapshot(), Map.of());

		Plan plan = planner.plan(request).toPlan();

		// STRUCTURED-CODE-CHANGE-EXECUTOR-V1：fix-code(Proposal) → apply-patch → compile → test
		assertEquals(List.of("fix-code", "apply-patch", "compile", "test"),
			plan.steps().stream().map(step -> step.id()).toList());
		assertEquals(List.of(StepExecutionType.AI_STEP, StepExecutionType.TOOL_STEP,
			StepExecutionType.TOOL_STEP, StepExecutionType.TOOL_STEP),
			plan.steps().stream().map(step -> step.executionType()).toList());
		assertEquals("patch", plan.steps().get(1).toolName());
		assertEquals("apply", plan.steps().get(1).toolArguments().get("command"));
		assertTrue(plan.steps().get(1).requiresWorkspaceChange());
		assertEquals("maven", plan.steps().get(2).toolName());
		assertEquals("compile", plan.steps().get(2).toolArguments().get("command"));
		assertEquals("maven", plan.steps().get(3).toolName());
		assertEquals("test", plan.steps().get(3).toolArguments().get("command"));
		assertEquals("FAST", plan.snapshot().plannerMetadata().get("validationProfile"));
		assertEquals("/tmp/user-service",
			plan.snapshot().plannerMetadata().get("workspacePath"));
		assertEquals("/tmp/user-service", plan.steps().get(2).parameters().get("workingDirectory"));
		assertTrue(validator.validate(plan).valid());
	}

	private PlanningRequest request(PlanSnapshot snapshot) {
		return new PlanningRequest("login-fix", "Check and fix the Web login page",
			HermesPlanner.NAME, null, "prompt-v2",
			Map.of("multiAgent", true, "browserUrl", "https://example.com",
				"sourcePath", "src/login.js", "workspace", "/tmp/login-fixture",
				"testCommand", "npm test"),
			snapshot, Map.of("scenario", "phase-6b"));
	}

	private PlanSnapshot snapshot() {
		return new PlanSnapshot(List.of(
			new PlanSnapshot.AgentSnapshot("browser-agent", "openclaw", List.of("browser"),
				"read-only", true),
			new PlanSnapshot.AgentSnapshot("mcp-reader", "tool", List.of("tool", "read-only"),
				"read-only", true),
			new PlanSnapshot.AgentSnapshot("coder", "codex", List.of("coding", "git"),
				"workspace-write", true),
			new PlanSnapshot.AgentSnapshot("tester", "openclaw", List.of("testing", "browser"),
				"read-only", true)),
			Set.of("browser", "tool", "read-only", "coding", "git", "testing"),
			List.of(new PlanSnapshot.ToolSnapshot("filesystem", "read_text_file",
				ToolAccess.READ_ONLY)), Set.of("openclaw", "tool", "codex"), "policy-v1",
			Map.of("planner", "hermes"));
	}
}
