package com.aidevos.orchestrator.controller;

import com.aidevos.orchestrator.common.exception.ResourceNotFoundException;
import com.aidevos.orchestrator.recovery.projection.RecoveryProjection;
import com.aidevos.orchestrator.recovery.projection.RecoveryProjectionException;
import com.aidevos.orchestrator.recovery.projection.RecoveryProjectionService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 统一 Recovery Projection API（V1-A，只读）。
 *
 * GET /api/tasks/{taskId}/recovery-projection 只返回统一投影，不触发任何状态变更。
 * 统一执行 Recovery Action 的 POST API 留到 V1-C。
 */
@RestController
@RequestMapping("/api")
public class RecoveryProjectionController {

	private final RecoveryProjectionService service;

	public RecoveryProjectionController(RecoveryProjectionService service) {
		this.service = service;
	}

	@GetMapping("/tasks/{taskId}/recovery-projection")
	public ResponseEntity<RecoveryProjection> get(@PathVariable String taskId) {
		try {
			return ResponseEntity.ok(service.getProjection(taskId));
		}
		catch (RecoveryProjectionException exception) {
			// fail-closed：task 不存在 -> 404；taskId 缺失 -> 400
			if ("TASK_NOT_FOUND".equals(exception.getCode())) {
				throw new ResourceNotFoundException("Task", taskId);
			}
			throw new IllegalArgumentException(exception.getMessage());
		}
	}
}
