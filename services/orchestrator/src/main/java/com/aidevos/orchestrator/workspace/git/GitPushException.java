package com.aidevos.orchestrator.workspace.git;

import java.time.Duration;

/**
 * Raised when a git push command fails. Carries the real command evidence
 * (stderr snippet, exit code, timeout) so RemoteGitService / audit /
 * FailureDiagnosis never lose the underlying failure reason — a bare boolean
 * return would discard CommandResult.error entirely.
 */
public class GitPushException extends RuntimeException {

	/** stderr 摘要上限：与 FailureEvidenceCollector 一致，禁止超长原始输出入链。 */
	private static final int MAX_ERROR_CHARS = 500;

	private final int exitCode;
	private final String error;
	private final Duration timeout;

	public GitPushException(int exitCode, String error, Duration timeout) {
		super(buildMessage(exitCode, error, timeout));
		this.exitCode = exitCode;
		this.error = error;
		this.timeout = timeout;
	}

	private static String buildMessage(int exitCode, String error, Duration timeout) {
		String snippet = error == null ? "" : error.trim();
		if (snippet.length() > MAX_ERROR_CHARS) {
			snippet = snippet.substring(0, MAX_ERROR_CHARS) + "…";
		}
		StringBuilder message = new StringBuilder("git push failed");
		if (exitCode != -1) {
			message.append(" (exitCode=").append(exitCode).append(")");
		}
		message.append(": ").append(snippet.isBlank() ? "unknown error" : snippet);
		if (timeout != null) {
			// 仅 timeout 失败携带，避免非 timeout 错误被误判为瞬时
			message.append(" (timeout=").append(timeout).append(")");
		}
		return message.toString();
	}

	public int getExitCode() {
		return exitCode;
	}

	public String getError() {
		return error;
	}

	public Duration getTimeout() {
		return timeout;
	}
}
