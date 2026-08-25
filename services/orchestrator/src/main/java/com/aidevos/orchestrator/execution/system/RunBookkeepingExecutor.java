package com.aidevos.orchestrator.execution.system;

import java.util.Map;

import com.aidevos.orchestrator.audit.AuditService;
import com.aidevos.orchestrator.audit.EventType;
import org.springframework.stereotype.Component;

/**
 * Real system bookkeeping (PHASE-1A)：SYSTEM_STEP 只做审计，不再生成业务
 * ExecutionRecord——ExecutionRecord 的唯一业务写入者是 ExecutionEngine。
 * 审计事件携带 task / plan-run / step / attempt 关联信息；不再返回 recordId，
 * step 生命周期由 PlanScheduler 自行持久化（StepAttempt / StepRun）。
 */
@Component
public class RunBookkeepingExecutor implements SystemActionExecutor {

	private final AuditService auditService;

	public RunBookkeepingExecutor(AuditService auditService) {
		this.auditService = auditService;
	}

	@Override
	public SystemAction action() {
		return SystemAction.RUN_BOOKKEEPING;
	}

	@Override
	public SystemActionResult execute(SystemActionContext context) {
		auditService.taskEvent(EventType.USER_OPERATION, context.taskId(), null, null,
			"Run bookkeeping recorded",
			Map.of("planRunId", nullToEmpty(context.planRunId()),
				"stepRunId", nullToEmpty(context.stepRunId()),
				"attemptId", nullToEmpty(context.attemptId()),
				"workspace", nullToEmpty(context.workspacePath()),
				"executionType", "SYSTEM_STEP"));
		return new SystemActionResult(true, "Run bookkeeping recorded", Map.of());
	}

	private String nullToEmpty(String value) {
		return value == null ? "" : value;
	}
}
