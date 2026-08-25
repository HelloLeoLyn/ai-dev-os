package com.aidevos.orchestrator.controller;

import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspaceService;
import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspacePromotionService;
import com.aidevos.orchestrator.execution.workspace.PromotionException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Execution workspace review / promote / reject for the canonical pipeline.
 *
 * PHASE-1A：POST /{id}/execute（legacy CollaborationPlan / TaskManager 直跑入口）
 * 已删除——正式 Task 只能经 TaskController → TaskCenterService → PlanScheduler →
 * JobWorker → ExecutionEngine 主链执行，不再提供旁路执行入口。
 */
@RestController
@RequestMapping("/api/tasks")
public class ExecutionController {

	private final ExecutionWorkspaceService executionWorkspaceService;
	private final ExecutionWorkspacePromotionService promotionService;

	@Autowired
	public ExecutionController(ExecutionWorkspaceService executionWorkspaceService,
			ExecutionWorkspacePromotionService promotionService) {
		this.executionWorkspaceService = executionWorkspaceService;
		this.promotionService = promotionService;
	}

	@org.springframework.web.bind.annotation.GetMapping("/{id}/execution-workspace")
	public ResponseEntity<?> executionWorkspace(@PathVariable String id) {
		if (executionWorkspaceService == null) return ResponseEntity.notFound().build();
		var value = executionWorkspaceService.findByTaskId(id);
		return value == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(value);
	}

	@org.springframework.web.bind.annotation.GetMapping("/{id}/execution-workspace/review")
	public ResponseEntity<?> reviewExecutionWorkspace(@PathVariable String id) {
		if (promotionService == null) return ResponseEntity.notFound().build();
		return ResponseEntity.ok(promotionService.review(id));
	}

	@org.springframework.web.bind.annotation.PostMapping("/{id}/execution-workspace/promote")
	public ResponseEntity<?> promoteExecutionWorkspace(@PathVariable String id) {
		if (promotionService == null) return ResponseEntity.notFound().build();
		try { return ResponseEntity.ok(promotionService.promote(id)); }
		catch (PromotionException ex) { return ResponseEntity.status(409).body(java.util.Map.of("errorCode", ex.getErrorCode(), "message", ex.getMessage())); }
	}

	@org.springframework.web.bind.annotation.PostMapping("/{id}/execution-workspace/reject")
	public ResponseEntity<?> rejectExecutionWorkspace(@PathVariable String id) {
		if (promotionService == null) return ResponseEntity.notFound().build();
		try { return ResponseEntity.ok(promotionService.reject(id)); }
		catch (PromotionException ex) { return ResponseEntity.status(409).body(java.util.Map.of("errorCode", ex.getErrorCode(), "message", ex.getMessage())); }
	}
}
