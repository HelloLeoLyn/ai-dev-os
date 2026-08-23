package com.aidevos.orchestrator.execution.tool;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

import com.aidevos.orchestrator.execution.FailureClass;
import com.aidevos.orchestrator.execution.FailureClassifier;
import com.aidevos.orchestrator.executor.command.CommandExecutor;
import com.aidevos.orchestrator.executor.command.CommandOptions;
import com.aidevos.orchestrator.executor.command.CommandResult;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ToolExecutionServiceTest {

	private final CommandExecutor commandExecutor = mock(CommandExecutor.class);
	private final HttpClient httpClient = mock(HttpClient.class);
	private final ToolExecutionService service = new ToolExecutionService(commandExecutor,
		new FailureClassifier(), httpClient);

	@Test
	void gitRequestRunsThroughCommandExecutorAndReportsSuccess() {
		CommandResult commandResult = new CommandResult();
		commandResult.setSuccess(true);
		commandResult.setExitCode(0);
		commandResult.setOutput("On branch main");
		when(commandExecutor.execute(any(CommandOptions.class))).thenReturn(commandResult);

		ToolExecutionResult result = service.execute(ToolExecutionRequest.of(
			DeterministicTool.GIT, List.of("status"), "/tmp/workspace"));

		assertTrue(result.success());
		assertEquals(DeterministicTool.GIT, result.tool());
		assertEquals("On branch main", result.output());
		assertNull(result.failureClass());
		verify(commandExecutor).execute(any(CommandOptions.class));
	}

	@Test
	void failedGitCommandIsClassifiedWithoutLlm() {
		CommandResult commandResult = new CommandResult();
		commandResult.setSuccess(false);
		commandResult.setExitCode(1);
		commandResult.setError("fatal: your local changes would be overwritten");
		when(commandExecutor.execute(any(CommandOptions.class))).thenReturn(commandResult);

		ToolExecutionResult result = service.execute(ToolExecutionRequest.of(
			DeterministicTool.GIT, List.of("merge"), null));

		assertFalse(result.success());
		assertEquals(1, result.exitCode());
		assertEquals(FailureClass.GIT_CONFLICT, result.failureClass());
	}

	@Test
	void mavenCommandIsPrefixedWithMvn() {
		CommandResult commandResult = new CommandResult();
		commandResult.setSuccess(true);
		commandResult.setExitCode(0);
		when(commandExecutor.execute(any(CommandOptions.class))).thenReturn(commandResult);

		service.execute(ToolExecutionRequest.of(DeterministicTool.MAVEN,
			List.of("test", "-Dtest=GitStepTest"), null));

		org.mockito.ArgumentCaptor<CommandOptions> captor =
			org.mockito.ArgumentCaptor.forClass(CommandOptions.class);
		verify(commandExecutor).execute(captor.capture());
		assertEquals(List.of("mvn", "test", "-Dtest=GitStepTest"),
			captor.getValue().getCommand());
	}

	@Test
	void httpHealth200IsSuccess() throws Exception {
		HttpResponse<String> response = response(200, "ok");
		stubSend(response);

		ToolExecutionResult result = service.execute(ToolExecutionRequest.of(
			DeterministicTool.HTTP_HEALTH, List.of("http://localhost:8080/health"), null));

		assertTrue(result.success());
		assertEquals(200, result.exitCode());
		assertNull(result.failureClass());
	}

	@Test
	void httpHealth500IsHealthCheckFailed() throws Exception {
		HttpResponse<String> response = response(503, "unavailable");
		stubSend(response);

		ToolExecutionResult result = service.execute(ToolExecutionRequest.of(
			DeterministicTool.HTTP_HEALTH, List.of("http://localhost:8080/health"), null));

		assertFalse(result.success());
		assertEquals(FailureClass.HEALTH_CHECK_FAILED, result.failureClass());
	}

	@Test
	void httpHealthWithoutUrlFailsClosedWithoutHttpCall() throws Exception {
		ToolExecutionResult result = service.execute(ToolExecutionRequest.of(
			DeterministicTool.HTTP_HEALTH, List.of(), null));

		assertFalse(result.success());
		assertEquals(FailureClass.HEALTH_CHECK_FAILED, result.failureClass());
		verify(httpClient, never()).send(any(HttpRequest.class), any());
	}

	@Test
	void httpHealthExceptionIsHealthCheckFailed() throws Exception {
		when(httpClient.send(any(HttpRequest.class), any()))
			.thenThrow(new java.io.IOException("Connection refused"));
		ToolExecutionRequest request = new ToolExecutionRequest(DeterministicTool.HTTP_HEALTH,
			List.of("http://localhost:8080/health"), null, Duration.ofSeconds(5), null);

		ToolExecutionResult result = service.execute(request);

		assertFalse(result.success());
		assertEquals(FailureClass.HEALTH_CHECK_FAILED, result.failureClass());
	}

	@SuppressWarnings("unchecked")
	private HttpResponse<String> response(int statusCode, String body) {
		HttpResponse<String> response = mock(HttpResponse.class);
		when(response.statusCode()).thenReturn(statusCode);
		when(response.body()).thenReturn(body);
		return response;
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	private void stubSend(HttpResponse<String> response) throws Exception {
		when(httpClient.send(any(HttpRequest.class), any())).thenReturn((HttpResponse) response);
	}

	// ==================== TOOL-FIRST-ROUTING-V1：确定性执行层 ====================

	/** git diff --check → VALIDATION 工具直接执行 git diff --check，0 LLM。 */
	@Test
	void validationRunsGitDiffCheckThroughCommandExecutor() {
		CommandResult commandResult = new CommandResult();
		commandResult.setSuccess(true);
		commandResult.setExitCode(0);
		commandResult.setOutput("");
		when(commandExecutor.execute(any(CommandOptions.class))).thenReturn(commandResult);

		ToolExecutionResult result = service.execute(ToolExecutionRequest.of(
			DeterministicTool.VALIDATION, List.of("diff_check"), "/tmp/workspace"));

		assertTrue(result.success());
		assertEquals(DeterministicTool.VALIDATION, result.tool());
	}

	/** git rev-parse 无参数时固定补 HEAD，0 LLM。 */
	@Test
	void gitRevParseIsCompletedWithHead() {
		CommandResult commandResult = new CommandResult();
		commandResult.setSuccess(true);
		commandResult.setExitCode(0);
		commandResult.setOutput("a1b2c3d");
		when(commandExecutor.execute(any(CommandOptions.class))).thenReturn(commandResult);

		ToolExecutionResult result = service.execute(ToolExecutionRequest.of(
			DeterministicTool.GIT, List.of("rev-parse"), "/tmp/workspace"));

		assertTrue(result.success());
		assertEquals(DeterministicTool.GIT, result.tool());
		var captor = org.mockito.ArgumentCaptor.forClass(CommandOptions.class);
		verify(commandExecutor).execute(captor.capture());
		assertEquals(List.of("git", "rev-parse", "HEAD"), captor.getValue().getCommand());
	}

	/** FS exists：直接 Files.exists，不调用 commandExecutor，0 LLM。 */
	@Test
	void fsExistsChecksFileSystemWithoutCommandExecutor() throws Exception {
		java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("fs-exists-test");
		java.nio.file.Path existing = java.nio.file.Files.writeString(
			dir.resolve("present.txt"), "x");

		ToolExecutionResult found = service.execute(ToolExecutionRequest.of(
			DeterministicTool.FS, List.of("present.txt"), dir.toString()));
		ToolExecutionResult missing = service.execute(ToolExecutionRequest.of(
			DeterministicTool.FS, List.of("absent.txt"), dir.toString()));

		assertTrue(found.success());
		assertEquals(0, found.exitCode());
		assertFalse(missing.success());
		verify(commandExecutor, never()).execute(any(CommandOptions.class));
		assertEquals("present.txt", existing.getFileName().toString());
	}

	/** FS exists 路径越界 → 拒绝（PERMISSION_DENIED），0 LLM。 */
	@Test
	void fsExistsRejectsPathEscapingWorkspace() {
		ToolExecutionResult result = service.execute(ToolExecutionRequest.of(
			DeterministicTool.FS, List.of("../etc/passwd"), "/tmp/workspace"));

		assertFalse(result.success());
		assertEquals(FailureClass.PERMISSION_DENIED, result.failureClass());
		verify(commandExecutor, never()).execute(any(CommandOptions.class));
	}

	/** pnpm alias：NPM 工具承载 build/test，0 LLM。 */
	@Test
	void npmToolExecutesBuildAndTest() {
		CommandResult commandResult = new CommandResult();
		commandResult.setSuccess(true);
		commandResult.setExitCode(0);
		commandResult.setOutput("ok");
		when(commandExecutor.execute(any(CommandOptions.class))).thenReturn(commandResult);

		ToolExecutionResult build = service.execute(ToolExecutionRequest.of(
			DeterministicTool.NPM, List.of("run", "build"), "/tmp/workspace"));
		ToolExecutionResult test = service.execute(ToolExecutionRequest.of(
			DeterministicTool.NPM, List.of("test"), "/tmp/workspace"));

		assertTrue(build.success());
		assertTrue(test.success());
		verify(commandExecutor, times(2)).execute(any(CommandOptions.class));
	}
}
