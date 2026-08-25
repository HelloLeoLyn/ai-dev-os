package com.aidevos.orchestrator.agentcoordinator;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.aidevos.orchestrator.audit.AuditService;
import com.aidevos.orchestrator.audit.EventType;
import com.aidevos.orchestrator.memory.MemoryContext;
import com.aidevos.orchestrator.memory.MemoryType;
import com.aidevos.orchestrator.memory.search.MemoryMatch;
import com.aidevos.orchestrator.memory.search.MemoryQuery;
import com.aidevos.orchestrator.memory.search.MemorySearchService;
import com.aidevos.orchestrator.modelrouter.TaskType;
import com.aidevos.orchestrator.orchestration.ExecutionGraph;
import com.aidevos.orchestrator.orchestration.ExecutionGraphBuilder;
import com.aidevos.orchestrator.taskcenter.TaskCenterService;
import com.aidevos.orchestrator.taskcenter.TaskRecord;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Read-only task graph query service (PHASE-1A：canonical pipeline 唯一执行）。
 *
 * CollaborationPlan 与 ExecutionGraph 的独立执行状态机已退役：Task 执行只能走
 * TaskCenterService → PlanScheduler → JobWorker → ExecutionEngine 主链。本服务
 * 仅保留 Task 执行图的只读构建与查询（ExecutionGraphBuilder + memory hints），
 * 不执行节点、不写 ExecutionRecord、不写 Task 状态、不建会话。
 */
@Service
public class AgentCoordinatorService {

	private final TaskCenterService taskCenterService;
	private final ExecutionGraphBuilder graphBuilder;
	private final MemorySearchService memorySearchService;
	private final AuditService auditService;

	@Autowired
	public AgentCoordinatorService(TaskCenterService taskCenterService,
			ExecutionGraphBuilder graphBuilder, MemorySearchService memorySearchService,
			AuditService auditService) {
		this.taskCenterService = taskCenterService;
		this.graphBuilder = graphBuilder;
		this.memorySearchService = memorySearchService;
		this.auditService = auditService;
	}

	/**
	 * Returns the read-only execution graph for a task. The graph is built on
	 * demand from the current task state (topology + stage display only);
	 * nothing is executed, persisted or audited beyond a read-only memory
	 * search. Absent when the graph builder is not configured.
	 */
	public Optional<ExecutionGraph> getGraph(String taskId) {
		if (taskId == null || taskId.isBlank() || graphBuilder == null) {
			return Optional.empty();
		}
		TaskRecord task = taskCenterService.getTask(taskId).orElse(null);
		if (task == null) {
			return Optional.empty();
		}
		TaskType type = TaskType.GENERAL;
		MemoryContext memoryHints = searchMemory(task, type);
		ExecutionGraph graph = graphBuilder.build(task, type, memoryHints);
		return Optional.ofNullable(graph);
	}

	/**
	 * Retrieves historical experience (similar tasks, known issues and
	 * recommended solutions) for the read-only graph build. Audits
	 * MEMORY_SEARCHED / MEMORY_MATCHED with the taskId so the search appears
	 * on the task timeline.
	 */
	private MemoryContext searchMemory(TaskRecord task, TaskType taskType) {
		if (memorySearchService == null) {
			return null;
		}
		String query = description(task);
		MemoryQuery memoryQuery = new MemoryQuery(query, taskType == null ? null
			: taskType.name(), null, task.getProjectId(), 10);
		List<MemoryMatch> matches = memorySearchService.search(memoryQuery);
		auditService.memoryEvent(EventType.MEMORY_SEARCHED, task.getTaskId(), query,
			matches.size(), java.util.List.of(),
			"Memory search executed before agent execution", Map.of());
		if (matches.isEmpty()) {
			return new MemoryContext();
		}
		auditService.memoryEvent(EventType.MEMORY_MATCHED, task.getTaskId(), query,
			matches.size(), matches.stream().map(MemoryMatch::memoryId).toList(),
			"Memory records matched for task", Map.of());
		MemoryContext context = new MemoryContext();
		context.setSimilarTasks(matches.stream()
			.filter(match -> match.type() == MemoryType.HISTORY_TASK).toList());
		context.setSolutions(matches.stream()
			.filter(match -> match.type() == MemoryType.BUG_RECORD
				|| match.type() == MemoryType.AGENT_EXPERIENCE).toList());
		context.setWarnings(matches.stream()
			.filter(match -> match.type() == MemoryType.BUG_RECORD
				&& !Boolean.TRUE.equals(match.metadata().get("resolved")))
			.map(match -> match.summary())
			.limit(3).toList());
		context.setRecommendations(matches.stream()
			.map(MemoryMatch::solution)
			.filter(solution -> solution != null && !solution.isBlank())
			.limit(5).toList());
		return context;
	}

	private String description(TaskRecord task) {
		return task == null || task.getDescription() == null || task.getDescription().isBlank()
			? task == null ? "" : task.getName() : task.getDescription();
	}
}
