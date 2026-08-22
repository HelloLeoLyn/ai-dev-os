package com.aidevos.orchestrator.controller;

import com.aidevos.orchestrator.common.exception.ResourceNotFoundException;
import com.aidevos.orchestrator.recovery.ActionExecutionResult;
import com.aidevos.orchestrator.recovery.RecoveryActionDispatcher;
import com.aidevos.orchestrator.recovery.projection.RecoveryActionType;
import com.aidevos.orchestrator.recovery.projection.RecoveryProjectionException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 统一 Recovery Action 执行 API（V1-C）。
 *
 * POST /api/tasks/{taskId}/recovery-actions/{action}
 *
 * 页面/调用方不再需要知道该调 resume、advance、recovery/evaluate 还是其他具体 API：
 * Dispatcher 负责校验最新 Projection + 路由到既有 authority，并返回 before + after 投影。
 */
@RestController
@RequestMapping("/api")
public class RecoveryActionController {

	private final RecoveryActionDispatcher dispatcher;

	public RecoveryActionController(RecoveryActionDispatcher dispatcher) {
		this.dispatcher = dispatcher;
	}

	@PostMapping("/tasks/{taskId}/recovery-actions/{action}")
	public ResponseEntity<ActionExecutionResult> execute(@PathVariable String taskId,
			@PathVariable RecoveryActionType action) {
		try {
			return ResponseEntity.ok(dispatcher.execute(taskId, action));
		}
		catch (RecoveryProjectionException exception) {
			if ("TASK_NOT_FOUND".equals(exception.getCode())) {
				throw new ResourceNotFoundException("Task", taskId);
			}
			throw new IllegalArgumentException(exception.getMessage());
		}
	}
}
