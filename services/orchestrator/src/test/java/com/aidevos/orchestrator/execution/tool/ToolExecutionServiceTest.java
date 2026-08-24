package com.aidevos.orchestrator.execution.tool;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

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
			List.of("http://localhost:8080/health"), null, Duration.ofSeconds(5), null, null);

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

	// ==================== TOOL-FIRST-CODE-NAVIGATION-V1：代码导航执行与安全 ====================

	/** 1. fs.list 列出 workspace 内目录 → 0 LLM（不调 commandExecutor）。 */
	@Test
	void fsListListsWorkspaceDirectoryWithoutCommandExecutor() throws Exception {
		java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("fs-list-test");
		java.nio.file.Files.createFile(dir.resolve("a.txt"));
		java.nio.file.Files.createDirectory(dir.resolve("sub"));

		ToolExecutionResult result = service.execute(ToolExecutionRequest.of(
			DeterministicTool.FS, List.of("list", dir.getFileName().toString()),
			dir.getParent().toString()));

		assertTrue(result.success());
		assertTrue(result.output().contains("a.txt"), "应包含文件 a.txt");
		assertTrue(result.output().contains("sub/"), "应包含目录 sub/");
		verify(commandExecutor, never()).execute(any(CommandOptions.class));
	}

	/** 2. fs.read 读取正常源文件 → 0 LLM。 */
	@Test
	void fsReadReadsNormalFileWithoutCommandExecutor() throws Exception {
		java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("fs-read-test");
		java.nio.file.Files.writeString(dir.resolve("Note.txt"), "hello navigation");

		ToolExecutionResult result = service.execute(ToolExecutionRequest.of(
			DeterministicTool.FS, List.of("read", "Note.txt"), dir.toString()));

		assertTrue(result.success());
		assertEquals("hello navigation", result.output());
		verify(commandExecutor, never()).execute(any(CommandOptions.class));
	}

	/** 5. ../ path traversal → DENIED。 */
	@Test
	void fsReadRejectsPathTraversal() {
		ToolExecutionResult result = service.execute(ToolExecutionRequest.of(
			DeterministicTool.FS, List.of("read", "../outside.txt"), "/tmp/workspace"));

		assertFalse(result.success());
		assertEquals(FailureClass.PERMISSION_DENIED, result.failureClass());
		verify(commandExecutor, never()).execute(any(CommandOptions.class));
	}

	/** 6. workspace 外绝对路径 → DENIED。 */
	@Test
	void fsReadRejectsAbsolutePathOutsideWorkspace() {
		ToolExecutionResult result = service.execute(ToolExecutionRequest.of(
			DeterministicTool.FS, List.of("read", "/etc/passwd"), "/tmp/workspace"));

		assertFalse(result.success());
		assertEquals(FailureClass.PERMISSION_DENIED, result.failureClass());
	}

	/** 7. .env / secrets / private key → DENIED。 */
	@Test
	void fsReadRejectsSensitiveFiles() {
		ToolExecutionResult env = service.execute(ToolExecutionRequest.of(
			DeterministicTool.FS, List.of("read", ".env"), "/tmp/workspace"));
		ToolExecutionResult key = service.execute(ToolExecutionRequest.of(
			DeterministicTool.FS, List.of("read", "config/private_key.pem"), "/tmp/workspace"));

		assertFalse(env.success());
		assertEquals(FailureClass.PERMISSION_DENIED, env.failureClass());
		assertFalse(key.success());
		assertEquals(FailureClass.PERMISSION_DENIED, key.failureClass());
	}

	/** 8. 超大文件读取 → fail-closed（USAGE_LIMIT）。 */
	@Test
	void fsReadRejectsOversizedFile() throws Exception {
		java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("fs-big-test");
		java.nio.file.Path big = dir.resolve("big.txt");
		try (java.io.OutputStream out = java.nio.file.Files.newOutputStream(big)) {
			byte[] chunk = new byte[64 * 1024];
			java.util.Arrays.fill(chunk, (byte) 'x');
			for (int i = 0; i < 6; i++) {
				out.write(chunk); // 384KB > 256KB limit
			}
		}

		ToolExecutionResult result = service.execute(ToolExecutionRequest.of(
			DeterministicTool.FS, List.of("read", "big.txt"), dir.toString()));

		assertFalse(result.success());
		assertEquals(FailureClass.USAGE_LIMIT, result.failureClass());
	}

	/** 9. search 结果过多 → limit 生效（截断且不抛错）。 */
	@Test
	void searchLimitsResults() throws Exception {
		java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("search-test");
		java.nio.file.Path src = dir.resolve("src");
		java.nio.file.Files.createDirectories(src);
		StringBuilder content = new StringBuilder();
		for (int i = 0; i < 200; i++) {
			content.append("line ").append(i).append(" needle\n");
		}
		java.nio.file.Files.writeString(src.resolve("Big.java"), content.toString());

		ToolExecutionResult result = service.execute(ToolExecutionRequest.of(
			DeterministicTool.SEARCH, List.of("search", "needle"), dir.toString()));

		assertTrue(result.success(), "search 成功但结果截断");
		assertTrue(result.output().lines().count() <= 50,
			"search 结果必须受 MAX_SEARCH_RESULTS 限制");
	}

	/** 4. find 按文件名查找 → 0 LLM。 */
	@Test
	void findFindsFileByNameWithoutCommandExecutor() throws Exception {
		java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("find-test");
		java.nio.file.Files.createDirectories(dir.resolve("src"));
		java.nio.file.Files.writeString(dir.resolve("src/ExecutablePlanGuard.java"), "class X {}");
		java.nio.file.Files.writeString(dir.resolve("src/Other.java"), "class Y {}");

		ToolExecutionResult result = service.execute(ToolExecutionRequest.of(
			DeterministicTool.SEARCH, List.of("find", "ExecutablePlanGuard.java"),
			dir.toString()));

		assertTrue(result.success());
		assertTrue(result.output().contains("ExecutablePlanGuard.java"));
		assertFalse(result.output().contains("Other.java"));
		verify(commandExecutor, never()).execute(any(CommandOptions.class));
	}

	/** 11. 未知 shell → 仍不得执行（SEARCH 只做参数化，无 shell 拼接）。 */
	@Test
	void searchRejectsUnsafeShellExpressionPattern() {
		ToolExecutionResult result = service.execute(ToolExecutionRequest.of(
			DeterministicTool.SEARCH, List.of("find", "*; rm -rf /"), "/tmp/workspace"));

		assertFalse(result.success());
		assertEquals(FailureClass.PERMISSION_DENIED, result.failureClass());
		verify(commandExecutor, never()).execute(any(CommandOptions.class));
	}

	// ==================== STRUCTURED-CODE-CHANGE-EXECUTOR-V1：patch.apply ====================

	@Test
	void patchApplyAppliesProposalAndReportsDiff() throws Exception {
		java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("patch-test");
		java.nio.file.Files.createDirectories(dir.resolve("src"));
		java.nio.file.Files.writeString(dir.resolve("src/Hello.java"),
			"class Hello { String m = \"Helo\"; }");
		CommandResult diffResult = new CommandResult();
		diffResult.setSuccess(true);
		diffResult.setExitCode(0);
		diffResult.setOutput("diff --git a/src/Hello.java b/src/Hello.java\n+  Hello");
		when(commandExecutor.execute(any(CommandOptions.class))).thenReturn(diffResult);

		ToolExecutionResult result = service.execute(ToolExecutionRequest.of(
			DeterministicTool.PATCH, List.of("apply"), dir.toString(), null, Map.of(),
			Map.of("proposal", "{\"summary\":\"fix\",\"changes\":[{\"operation\":\"replace_text\","
				+ "\"path\":\"src/Hello.java\",\"oldText\":\"Helo\",\"newText\":\"Hello\"}]}")));

		assertTrue(result.success(), result.error());
		assertEquals("diff --git a/src/Hello.java b/src/Hello.java\n+  Hello", result.output());
		assertTrue(java.nio.file.Files.readString(dir.resolve("src/Hello.java"))
			.contains("\"Hello\""));
		verify(commandExecutor).execute(any(CommandOptions.class));
	}

	@Test
	void patchApplyFailsWhenProposalInputMissing() {
		ToolExecutionResult result = service.execute(ToolExecutionRequest.of(
			DeterministicTool.PATCH, List.of("apply"), "/tmp/workspace"));

		assertFalse(result.success());
		assertEquals(FailureClass.PATCH_APPLY_FAILED, result.failureClass());
		assertTrue(result.error().contains("proposal"), result.error());
		verify(commandExecutor, never()).execute(any(CommandOptions.class));
	}

	@Test
	void patchApplyFailsWhenProposalInvalidWithoutTouchingWorkspace() throws Exception {
		java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("patch-invalid");
		java.nio.file.Files.writeString(dir.resolve("a.txt"), "alpha");

		ToolExecutionResult result = service.execute(ToolExecutionRequest.of(
			DeterministicTool.PATCH, List.of("apply"), dir.toString(), null, Map.of(),
			Map.of("proposal", "{\"summary\":\"s\",\"changes\":[{\"operation\":\"replace_text\","
				+ "\"path\":\"a.txt\",\"oldText\":\"missing\",\"newText\":\"x\"}]}")));

		assertFalse(result.success());
		assertEquals(FailureClass.PATCH_APPLY_FAILED, result.failureClass());
		assertTrue(result.error().contains("oldText not found"), result.error());
		assertEquals("alpha", java.nio.file.Files.readString(dir.resolve("a.txt")),
			"失败不得修改文件");
		verify(commandExecutor, never()).execute(any(CommandOptions.class));
	}
}
