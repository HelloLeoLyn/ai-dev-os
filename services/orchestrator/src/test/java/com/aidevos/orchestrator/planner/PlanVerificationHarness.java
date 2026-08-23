package com.aidevos.orchestrator.planner;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.aidevos.orchestrator.plan.ExecutablePlanGuard;
import com.aidevos.orchestrator.plan.Plan;
import com.aidevos.orchestrator.plan.PlanSnapshot;
import com.aidevos.orchestrator.plan.PlanValidationResult;
import com.aidevos.orchestrator.plan.PlanValidator;
import com.aidevos.orchestrator.taskcenter.ExecutionMode;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PLAN VERIFICATION HARNESS（PLANNER-PIPELINE-CONSOLIDATION 系列 支柱 1+2）。
 *
 * 目的：让 Planner 测试的验证链与 TaskCenterService 正式创建链**完全等价**，
 * 杜绝"planner test 全绿、正式创建才炸"（task-6957a70b / task-9f6ce61a 教训）。
 *
 * 正式创建链路（TaskCenterService.createTask → PlannerService.createPlan）：
 *   PlanningRequest(planningInput, planningMetadata)
 *     → withSnapshot(snapshotFactory.capture(policyVersion, metadata))   // runtime snapshot
 *     → planner.plan(effectiveRequest)                                    // HermesPlanner
 *     → draft.toPlan()                                                    // Plan
 *     → validator.validate(candidate)                                     // PlanValidator
 *     → ExecutablePlanGuard.errors(candidate)                             // Guard（project-analysis 契约）
 *
 * 本 harness 直接调用生产代码（HermesPlanner / PlanValidator / ExecutablePlanGuard），
 * **不复制任何校验规则到测试代码**；snapshot 与 metadata 复刻 TaskCenterService 的
 * planningInput/planningMetadata 注入逻辑（README_ONLY+workspace → taskType=project-analysis），
 * 使 guard 的 project-analysis 契约在测试中真实生效。
 */
public final class PlanVerificationHarness {

	private PlanVerificationHarness() {
	}

	/**
	 * 与运行环境等价的 runtime snapshot（对齐 agents.yaml 正式 agent pool）：
	 * - coder：codex / coding+git / standard permission（READ_WRITE AI_CHANGE）
	 * - analyst：codex / analysis+read-only / read-only permission（README_ONLY AI_STEP）
	 * capabilities/executors 与 PlanSnapshotFactory.capture 的聚合逻辑一致。
	 */
	public static PlanSnapshot runtimeSnapshot(Map<String, Object> plannerMetadata) {
		return new PlanSnapshot(
			List.of(
				new PlanSnapshot.AgentSnapshot("coder", "codex",
					List.of("coding", "git"), "standard", true),
				new PlanSnapshot.AgentSnapshot("analyst", "codex",
					List.of("analysis", "read-only"), "read-only", true)),
			Set.of("coding", "git", "analysis", "read-only"), List.of(), Set.of("codex"),
			"policy-v1", plannerMetadata);
	}

	/** 与 TaskCenterService.planningMetadata 等价的 metadata（README_ONLY+workspace → taskType=project-analysis）。 */
	public static Map<String, Object> planningMetadata(ExecutionMode mode, String workspacePath) {
		Map<String, Object> metadata = new LinkedHashMap<>();
		metadata.put("projectId", "project-verify");
		metadata.put("workspaceId", "workspace-verify");
		metadata.put("workspacePath", workspacePath == null ? "" : workspacePath);
		metadata.put("executionMode", mode.name());
		metadata.put("requestedModelId", "");
		if (mode == ExecutionMode.READ_ONLY && workspacePath != null
				&& !workspacePath.isBlank()) {
			metadata.put("taskType", "project-analysis");
		}
		return Map.copyOf(metadata);
	}

	/** 与 TaskCenterService.planningInput 等价的 structuredInput。 */
	public static Map<String, Object> planningInput(ExecutionMode mode, String workspacePath) {
		if (mode != ExecutionMode.READ_ONLY || workspacePath == null || workspacePath.isBlank()) {
			return Map.of();
		}
		return Map.of("taskType", "project-analysis", "workspacePath", workspacePath,
			"executionMode", mode.name());
	}

	/** 与 PlannerService.createPlan 等价的 request（snapshot 用 runtime 等价，不走 factory）。 */
	public static PlanningRequest formalRequest(String goal, ExecutionMode mode,
			String workspacePath) {
		return formalRequest(goal, mode, workspacePath, runtimeSnapshot(
			planningMetadata(mode, workspacePath)));
	}

	/** 自定义 snapshot 版本的 formalRequest（用于无 analyst / 错误 agent 等负向场景）。 */
	public static PlanningRequest formalRequest(String goal, ExecutionMode mode,
			String workspacePath, PlanSnapshot snapshot) {
		Map<String, Object> metadata = planningMetadata(mode, workspacePath);
		return new PlanningRequest("task-verify", goal, HermesPlanner.NAME, null,
			"prompt-v1", planningInput(mode, workspacePath), snapshot, metadata);
	}

	/** 统一验证结果：PlanDraft + Plan + PlanValidator 结果 + Guard 结果。 */
	public record VerificationResult(PlanDraft draft, Plan plan,
			PlanValidationResult validation, List<String> guardErrors) {

		public boolean valid() {
			return validation.valid() && guardErrors.isEmpty();
		}

		public List<String> allErrors() {
			List<String> all = new ArrayList<>(validation.errors());
			all.addAll(guardErrors);
			return all;
		}
	}

	/** 完整等价链路：plan → toPlan → PlanValidator.validate → ExecutablePlanGuard.errors。 */
	public static VerificationResult verify(HermesPlanner planner, String goal,
			ExecutionMode mode, String workspacePath) {
		return verify(planner, goal, mode, workspacePath,
			runtimeSnapshot(planningMetadata(mode, workspacePath)));
	}

	/** 自定义 snapshot 版本的完整等价链路（负向场景用）。 */
	public static VerificationResult verify(HermesPlanner planner, String goal,
			ExecutionMode mode, String workspacePath, PlanSnapshot snapshot) {
		PlanningRequest request = formalRequest(goal, mode, workspacePath, snapshot);
		PlanDraft draft = planner.plan(request);
		Plan plan = draft.toPlan();
		PlanValidationResult validation = new PlanValidator().validate(plan);
		List<String> guardErrors = ExecutablePlanGuard.errors(plan);
		return new VerificationResult(draft, plan, validation, guardErrors);
	}

	/** 断言：Plan 通过正式创建等价验证（PlanValidator 无 error + Guard 无 error）。 */
	public static VerificationResult verifyValid(HermesPlanner planner, String goal,
			ExecutionMode mode, String workspacePath) {
		VerificationResult result = verify(planner, goal, mode, workspacePath);
		assertTrue(result.valid(),
			"expected formally valid plan, errors=" + result.allErrors());
		return result;
	}

	/** 断言：Plan 被正式创建等价验证拒绝，且错误列表包含指定错误码（前缀匹配）。 */
	public static VerificationResult verifyInvalid(HermesPlanner planner, String goal,
			ExecutionMode mode, String workspacePath, String expectedErrorCode) {
		VerificationResult result = verify(planner, goal, mode, workspacePath);
		assertFalse(result.valid(), "expected plan to be rejected, but it was valid");
		assertTrue(result.allErrors().stream()
				.anyMatch(error -> error.startsWith(expectedErrorCode)),
			"expected error code '" + expectedErrorCode + "' in " + result.allErrors());
		return result;
	}

	/** 自定义 snapshot 版本：断言被拒绝且包含指定错误码（无 analyst / 错误 agent 负向场景）。 */
	public static VerificationResult verifyInvalid(HermesPlanner planner, String goal,
			ExecutionMode mode, String workspacePath, PlanSnapshot snapshot,
			String expectedErrorCode) {
		VerificationResult result = verify(planner, goal, mode, workspacePath, snapshot);
		assertFalse(result.valid(), "expected plan to be rejected, but it was valid");
		assertTrue(result.allErrors().stream()
				.anyMatch(error -> error.startsWith(expectedErrorCode)),
			"expected error code '" + expectedErrorCode + "' in " + result.allErrors());
		return result;
	}
}
