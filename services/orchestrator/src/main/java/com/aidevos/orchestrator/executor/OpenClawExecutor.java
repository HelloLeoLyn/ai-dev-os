package com.aidevos.orchestrator.executor;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.aidevos.orchestrator.browser.BrowserResultMapper;
import com.aidevos.orchestrator.browser.BrowserTaskPromptBuilder;
import com.aidevos.orchestrator.execution.ExecutionContext;
import com.aidevos.orchestrator.execution.ExecutionResult;
import com.aidevos.orchestrator.openclaw.model.OpenClawTaskRequest;
import com.aidevos.orchestrator.openclaw.model.OpenClawTaskResult;
import com.aidevos.orchestrator.network.NetworkExecutionContext;
import com.aidevos.orchestrator.openclaw.service.OpenClawTaskService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class OpenClawExecutor implements AgentExecutor {

	private final OpenClawTaskService taskService;
	private final BrowserTaskPromptBuilder browserTaskPromptBuilder;
	private final BrowserResultMapper browserResultMapper;
	private final Duration taskTimeout;

	public OpenClawExecutor(OpenClawTaskService taskService,
			BrowserTaskPromptBuilder browserTaskPromptBuilder,
			BrowserResultMapper browserResultMapper) {
		this(taskService, browserTaskPromptBuilder, browserResultMapper,
			Duration.ofMinutes(30));
	}

	@Autowired
	public OpenClawExecutor(OpenClawTaskService taskService,
			BrowserTaskPromptBuilder browserTaskPromptBuilder,
			BrowserResultMapper browserResultMapper,
			@Value("${executor.openclaw.task-timeout:30m}") Duration taskTimeout) {
		this.taskService = taskService;
		this.browserTaskPromptBuilder = browserTaskPromptBuilder;
		this.browserResultMapper = browserResultMapper;
		this.taskTimeout = taskTimeout == null ? Duration.ofMinutes(30) : taskTimeout;
	}

	@Override
	public String getType() {
		return "openclaw";
	}

	@Override
	public ExecutionResult execute(ExecutionContext context) {
		boolean browserTask = browserTaskPromptBuilder.supports(context.getParameters());
		String input = browserTask
			? browserTaskPromptBuilder.build(context.getInput(), context.getParameters())
			: context.getInput();
		OpenClawTaskRequest request = new OpenClawTaskRequest(agentId(context), input);
		OpenClawTaskResult taskResult;
		try {
			// RUNTIME-RELIABILITY-V1：LLM/agent 调用必须有界。
			// 超时后结束当前 attempt（返回失败），不允许 Task 永久 RUNNING。
			taskResult = taskService.execute(request, NetworkExecutionContext.fromSnapshot(context.getRouteSnapshot()))
				.get(taskTimeout.toMillis(), TimeUnit.MILLISECONDS);
		}
		catch (TimeoutException exception) {
			ExecutionResult result = new ExecutionResult();
			result.setSuccess(false);
			result.setMessage("OpenClaw task timed out after " + taskTimeout
				+ " (attempt terminated)");
			return result;
		}
		catch (Exception exception) {
			ExecutionResult result = new ExecutionResult();
			result.setSuccess(false);
			result.setMessage(exception.getMessage() == null
				? "OpenClaw task failed" : exception.getMessage());
			return result;
		}

		ExecutionResult result = new ExecutionResult();
		result.setSuccess(taskResult.successful());
		if (taskResult.successful()) {
			result.setMessage("Task executed successfully");
			result.setOutput(taskResult.output());
			if (browserTask) {
				browserResultMapper.map(taskResult.output(), result);
			}
		}
		else {
			result.setMessage(failureMessage(taskResult));
		}
		return result;
	}

	private String agentId(ExecutionContext context) {
		Object agentId = context.getParameters().get("agentId");
		return agentId instanceof String value ? value : null;
	}

	private String failureMessage(OpenClawTaskResult taskResult) {
		if (taskResult == null) {
			return "OpenClaw task failed with no result";
		}
		return "OpenClaw task " + taskResult.status()
			+ (taskResult.output() == null || taskResult.output().isBlank()
				? "" : ": " + taskResult.output());
	}
}
