package com.aidevos.orchestrator.controller;

import com.aidevos.orchestrator.diagnosis.FailureDiagnosis;
import com.aidevos.orchestrator.taskcenter.TaskRecord;

/**
 * FAILURE-DIAGNOSTICS-V1：Task 详情聚合响应。
 * GET /api/tasks/{id}/details 一次返回 Task + 完整失败诊断（含 rootCause/exceptionType），
 * 前端不再需要分别拉取、也不再只看到 status=FAILED。
 */
public record TaskDetailResponse(TaskRecord task, FailureDiagnosis diagnosis) {
}
