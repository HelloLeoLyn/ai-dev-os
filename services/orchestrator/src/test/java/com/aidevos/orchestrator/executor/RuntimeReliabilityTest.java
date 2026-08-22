package com.aidevos.orchestrator.executor;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import com.aidevos.orchestrator.browser.BrowserResultMapper;
import com.aidevos.orchestrator.browser.BrowserTaskPromptBuilder;
import com.aidevos.orchestrator.execution.ExecutionContext;
import com.aidevos.orchestrator.execution.ExecutionResult;
import com.aidevos.orchestrator.executor.command.CommandExecutor;
import com.aidevos.orchestrator.executor.command.CommandOptions;
import com.aidevos.orchestrator.executor.command.CommandResult;
import com.aidevos.orchestrator.executor.command.approval.ApprovalGate;
import com.aidevos.orchestrator.executor.command.policy.CommandPolicy;
import com.aidevos.orchestrator.executor.command.policy.PolicyDecision;
import com.aidevos.orchestrator.executor.command.policy.PolicyAction;
import com.aidevos.orchestrator.openclaw.model.OpenClawTaskRequest;
import com.aidevos.orchestrator.openclaw.model.OpenClawTaskResult;
import com.aidevos.orchestrator.openclaw.service.OpenClawTaskService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * RUNTIME-RELIABILITY-V1 targeted tests：
 * - CommandExecutor 统一默认超时（未显式设置 timeout 的命令也必须有界，禁止无限 waitFor）
 * - OpenClawExecutor LLM/agent 调用有界（超时结束 attempt，不永久 RUNNING）
 */
class RuntimeReliabilityTest {

	private static CommandPolicy allowAll() {
		return options -> PolicyDecision.allow("test");
	}

	// ==================== Process Timeout：默认超时 ====================

	@Test
	void commandWithoutExplicitTimeoutIsBoundedByDefault() {
		CommandExecutor executor = new CommandExecutor(allowAll(), new ApprovalGate(), null,
			Duration.ofSeconds(2));
		CommandOptions options = new CommandOptions();
		options.setCommand(List.of("sh", "-c", "sleep 30"));
		options.setWorkingDirectory("/tmp");

		long started = System.nanoTime();
		CommandResult result = executor.execute(options);
		long elapsedMs = (System.nanoTime() - started) / 1_000_000;

		assertFalse(result.isSuccess());
		assertEquals(-1, result.getExitCode());
		assertTrue(result.getError().contains("Command timed out after"),
			"未显式 timeout 的命令必须走默认超时并落结构化失败: " + result.getError());
		assertTrue(elapsedMs < 15_000, "不允许无限 waitFor（实际耗时 " + elapsedMs + "ms）");
	}

	@Test
	void explicitTimeoutStillWinsOverDefault() {
		CommandExecutor executor = new CommandExecutor(allowAll(), new ApprovalGate(), null,
			Duration.ofSeconds(10));
		CommandOptions options = new CommandOptions();
		options.setCommand(List.of("sh", "-c", "sleep 30"));
		options.setWorkingDirectory("/tmp");
		options.setTimeout(Duration.ofSeconds(1));

		CommandResult result = executor.execute(options);

		assertFalse(result.isSuccess());
		assertTrue(result.getError().contains("Command timed out after"));
	}

	// ==================== LLM Timeout：OpenClaw 有界 ====================

	@Test
	void openClawTaskTimeoutTerminatesAttempt() {
		OpenClawTaskService taskService = mock(OpenClawTaskService.class);
		// 永不完成的 future：模拟 LLM/agent 失联
		when(taskService.execute(any(OpenClawTaskRequest.class)))
			.thenReturn(new CompletableFuture<>());
		OpenClawExecutor executor = new OpenClawExecutor(taskService,
			mock(BrowserTaskPromptBuilder.class), mock(BrowserResultMapper.class),
			Duration.ofSeconds(1));

		ExecutionResult result = executor.execute(context());

		assertFalse(result.isSuccess(), "超时后必须结束 attempt（失败）");
		assertTrue(result.getMessage().contains("timed out"), result.getMessage());
	}

	@Test
	void openClawSuccessStillReturnsSuccess() {
		OpenClawTaskService taskService = mock(OpenClawTaskService.class);
		when(taskService.execute(any(OpenClawTaskRequest.class)))
			.thenReturn(CompletableFuture.completedFuture(
				new OpenClawTaskResult("run-1", "s-1", "ok", "done")));
		OpenClawExecutor executor = new OpenClawExecutor(taskService,
			mock(BrowserTaskPromptBuilder.class), mock(BrowserResultMapper.class),
			Duration.ofSeconds(5));

		ExecutionResult result = executor.execute(context());

		assertTrue(result.isSuccess());
		assertEquals("done", result.getOutput());
	}

	private static ExecutionContext context() {
		ExecutionContext context = new ExecutionContext();
		context.setInput("write the feature");
		return context;
	}
}
