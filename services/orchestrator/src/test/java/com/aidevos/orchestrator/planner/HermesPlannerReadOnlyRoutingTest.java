package com.aidevos.orchestrator.planner;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.aidevos.orchestrator.plan.PlanSnapshot;
import com.aidevos.orchestrator.plan.PlanStep;
import com.aidevos.orchestrator.plan.StepExecutionType;
import com.aidevos.orchestrator.planner.PlanDraft;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * READ-ONLY-TASK-ROUTING-FIX：naturalPlan 必须感知 executionMode。
 * - READ_ONLY 目标：AI step 不要求 workspace change、无 workspace-write sandbox、
 *   产物为 result（Analysis/Report），绝不因“没有产生 change”失败。
 * - READ_WRITE Coding 行为保持不变。
 */
class HermesPlannerReadOnlyRoutingTest {

	private final HermesPlanner planner = new HermesPlanner();

	private static PlanSnapshot snapshot() {
		return new PlanSnapshot(List.of(), Set.of(), List.of(), Set.of(),
			"policy-v1", Map.of());
	}

	private PlanStep aiStep(PlanDraft draft) {
		return draft.steps().stream()
			.filter(step -> step.executionType() == StepExecutionType.AI_STEP)
			.findFirst()
			.orElseThrow(() -> new AssertionError("plan 缺少 AI step"));
	}

	/** 1. 明确 READ_ONLY Audit 任务（goal 含工具词触发 naturalPlan）→ 只读 AI step */
	@Test
	void readOnlyAuditGoalProducesReadOnlyAiStep() {
		PlanningRequest request = new PlanningRequest("audit",
			"Read-only audit of blocking points: run tests and inspect the executor chain",
			HermesPlanner.NAME, null, "prompt-v1", Map.of(), snapshot(),
			Map.of("executionMode", "READ_ONLY"));

		PlanDraft draft = planner.plan(request);
		PlanStep step = aiStep(draft);

		assertFalse(step.requiresWorkspaceChange(),
			"READ_ONLY AI step 不得要求 workspace change");
		assertFalse(step.parameters().containsKey("sandbox")
				&& "workspace-write".equals(step.parameters().get("sandbox")),
			"READ_ONLY AI step 不得携带 workspace-write sandbox");
		assertEquals(1, step.expectedArtifacts().size());
		assertEquals("codex-result", step.expectedArtifacts().getFirst().type(),
			"READ_ONLY 产物为 codex-result（与 CodexExecutor 支持一致），不是 changes.patch");
	}

	/** 2. READ_WRITE Coding 目标 → 行为保持不变（workspace-write + changes.patch） */
	@Test
	void readWriteCodingGoalKeepsWriteSemantics() {
		PlanningRequest request = new PlanningRequest("coding",
			"修复 UserService bug 并运行测试",
			HermesPlanner.NAME, null, "prompt-v1", Map.of(), snapshot(),
			Map.of("executionMode", "READ_WRITE"));

		PlanDraft draft = planner.plan(request);
		PlanStep step = aiStep(draft);

		// STRUCTURED-CODE-CHANGE-EXECUTOR-V1：README_WRITE AI_STEP 只产 Proposal，写入由 patch.apply 承担。
		assertFalse(step.requiresWorkspaceChange(), "READ_WRITE AI step 不再要求 workspace change");
		assertEquals("read-only", step.parameters().get("sandbox"));
		assertEquals("code-change-proposal", step.parameters().get("outputSchema"));
		assertEquals("code-change-proposal", step.expectedArtifacts().getFirst().type());
		assertEquals("code-change-proposal.json", step.expectedArtifacts().getFirst().name());
		assertTrue(draft.steps().stream().anyMatch(s ->
			s.executionType() == StepExecutionType.TOOL_STEP
				&& "patch".equals(s.toolName()) && s.requiresWorkspaceChange()),
			"patch.apply TOOL_STEP 必须存在并承担 requiresWorkspaceChange");
	}

	/** 3. 无 executionMode 元数据 → 默认只读语义（与 READ_ONLY 分支一致，fail-safe） */
	@Test
	void missingModeMetadataDefaultsToReadOnlySemantics() {
		PlanningRequest request = new PlanningRequest("audit",
			"盘点所有可能阻塞的环节并给出报告",
			HermesPlanner.NAME, null, "prompt-v1", Map.of(), snapshot(), Map.of());

		PlanDraft draft = planner.plan(request);
		PlanStep step = aiStep(draft);

		assertFalse(step.requiresWorkspaceChange(), "无 mode 元数据时不得要求 workspace change");
	}
}
