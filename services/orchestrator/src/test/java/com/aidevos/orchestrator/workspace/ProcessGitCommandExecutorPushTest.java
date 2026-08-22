package com.aidevos.orchestrator.workspace;

import java.time.Duration;

import com.aidevos.orchestrator.executor.command.CommandExecutor;
import com.aidevos.orchestrator.executor.command.CommandOptions;
import com.aidevos.orchestrator.executor.command.CommandResult;
import com.aidevos.orchestrator.workspace.git.GitPushException;
import com.aidevos.orchestrator.workspace.git.ProcessGitCommandExecutor;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * PUSH-EVIDENCE-CLOSEOUT：push 失败必须把 CommandResult 的真实证据
 * （stderr 摘要 / exitCode / timeout）向上透传，而不是只返回 false 丢弃 error。
 */
class ProcessGitCommandExecutorPushTest {

	private final CommandExecutor commandExecutor = mock(CommandExecutor.class);
	private final ProcessGitCommandExecutor executor =
		new ProcessGitCommandExecutor(commandExecutor);

	private CommandResult result(boolean success, int exitCode, String error) {
		CommandResult result = new CommandResult();
		result.setSuccess(success);
		result.setExitCode(exitCode);
		result.setOutput("");
		result.setError(error);
		return result;
	}

	@Test
	void pushTimeoutPreservesTimeoutEvidence() {
		when(commandExecutor.execute(any(CommandOptions.class))).thenReturn(
			result(false, -1, "Command timed out after PT60S"));

		GitPushException exception = assertThrows(GitPushException.class,
			() -> executor.push("/tmp/repo", "origin", "main"));

		assertTrue(exception.getMessage().contains("Command timed out after PT60S"),
			"timeout evidence 必须出现在异常消息中，实际=" + exception.getMessage());
		assertEquals(-1, exception.getExitCode());
		assertEquals(Duration.ofSeconds(60), exception.getTimeout());
	}

	@Test
	void sshAuthFailurePreservesAuthEvidence() {
		when(commandExecutor.execute(any(CommandOptions.class))).thenReturn(result(false, 128,
			"git@github.com: Permission denied (publickey).\n"
				+ "fatal: Could not read from remote repository."));

		GitPushException exception = assertThrows(GitPushException.class,
			() -> executor.push("/tmp/repo", "origin", "main"));

		assertTrue(exception.getMessage().contains("Permission denied (publickey)"),
			"ssh 认证原始摘要必须保留，实际=" + exception.getMessage());
		assertEquals(128, exception.getExitCode());
		assertNull(exception.getTimeout(), "非 timeout 失败不得携带 timeout 信息");
	}

	@Test
	void remoteRejectPreservesStderr() {
		when(commandExecutor.execute(any(CommandOptions.class))).thenReturn(result(false, 1,
			" ! [remote rejected] ai-dev-os/task/task-1 -> ai-dev-os/task/task-1 (fetch first)\n"
				+ "error: failed to push some refs to 'git@github.com:HelloLeoLyn/ai-dev-os.git'"));

		GitPushException exception = assertThrows(GitPushException.class,
			() -> executor.push("/tmp/repo", "origin", "main"));

		assertTrue(exception.getMessage().contains("[remote rejected]"),
			"remote reject 原始 stderr 必须保留，实际=" + exception.getMessage());
		assertTrue(exception.getMessage().contains("failed to push some refs"));
		assertEquals(1, exception.getExitCode());
		assertNull(exception.getTimeout());
	}
}
