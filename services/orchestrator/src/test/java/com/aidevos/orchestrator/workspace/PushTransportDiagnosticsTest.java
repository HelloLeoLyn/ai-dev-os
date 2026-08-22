package com.aidevos.orchestrator.workspace;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.aidevos.orchestrator.executor.command.CommandExecutor;
import com.aidevos.orchestrator.executor.command.CommandOptions;
import com.aidevos.orchestrator.executor.command.CommandResult;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SELF-HOSTING-PUSH-TIMEOUT-ROOT-FIX 诊断实验（只读/安全，不更新真实远程）：
 * 用真实 CommandExecutor 在真实 execution worktree 执行等价 Git transport 命令，
 * 对比交互 shell 行为，定位 Java 进程模型 vs shell 的差异。
 * 禁止：真实 push 到 origin、修改 worktree、修改远程。
 */
class PushTransportDiagnosticsTest {

	private static final String WT = "/tmp/ai-dev-os-worktrees/"
		+ "task-25d1e85a-721b-4b62-8e21-72ae62d3ebe0";
	private static final String BRANCH =
		"ai-dev-os/task/task-25d1e85a-721b-4b62-8e21-72ae62d3ebe0";
	private static final Duration TIMEOUT = Duration.ofSeconds(60);

	private final CommandExecutor commandExecutor = new CommandExecutor();

	/** orchestrator 运行进程 env 中的关键项（/proc/856899/environ 实测）。 */
	private static Map<String, String> orchestratorEnv() {
		Map<String, String> env = new LinkedHashMap<>();
		env.put("GIT_ASKPASS", "/home/administrator/.vscode-server/bin/"
			+ "a5b500951314efd502d07465bd138dfbd714a960/extensions/git/dist/askpass.sh");
		env.put("VSCODE_GIT_ASKPASS_MAIN", "/home/administrator/.vscode-server/bin/"
			+ "a5b500951314efd502d07465bd138dfbd714a960/extensions/git/dist/askpass-main.js");
		env.put("VSCODE_GIT_ASKPASS_NODE", "/home/administrator/.vscode-server/bin/"
			+ "a5b500951314efd502d07465bd138dfbd714a960/node");
		env.put("VSCODE_GIT_IPC_HANDLE", "/run/user/1000/vscode-git-cf61a83ace.sock");
		env.put("VSCODE_GIT_ASKPASS_EXTRA_ARGS", "");
		env.put("DISPLAY", ":0");
		env.put("HTTP_PROXY", "http://192.168.1.176:10808");
		env.put("HTTPS_PROXY", "http://192.168.1.176:10808");
		env.put("http_proxy", "http://192.168.1.176:10808");
		env.put("https_proxy", "http://192.168.1.176:10808");
		return env;
	}

	private CommandResult run(List<String> command, Map<String, String> env, Duration timeout) {
		CommandOptions options = new CommandOptions();
		options.setCommand(command);
		options.setWorkingDirectory(WT);
		options.setTimeout(timeout);
		if (env != null) {
			options.setEnvironment(env);
		}
		long start = System.nanoTime();
		CommandResult result = commandExecutor.execute(options);
		long elapsedMs = (System.nanoTime() - start) / 1_000_000;
		System.out.println("CMD " + command + " -> success=" + result.isSuccess()
			+ " exitCode=" + result.getExitCode() + " elapsedMs=" + elapsedMs);
		if (result.getError() != null && !result.getError().isBlank()) {
			System.out.println("  stderr(" + result.getError().length() + "): "
				+ result.getError().substring(0, Math.min(2000, result.getError().length())));
		}
		assertTrue(elapsedMs < 30_000, "命令必须及时返回（<30s），实际 " + elapsedMs + "ms: " + command);
		return result;
	}

	/** 1. ls-remote：Java 进程模型下 SSH transport 是否及时返回。 */
	@Test
	void lsRemoteViaJavaReturnsFast() {
		CommandResult result = run(List.of("git", "ls-remote", "origin", "HEAD"), null, TIMEOUT);
		assertEquals(0, result.getExitCode());
		assertTrue(result.getOutput().contains("HEAD"));
	}

	/** 2. 带 orchestrator env（GIT_ASKPASS/proxy/DISPLAY）的 ls-remote。 */
	@Test
	void lsRemoteWithOrchestratorEnvReturnsFast() {
		CommandResult result = run(List.of("git", "ls-remote", "origin", "HEAD"),
			orchestratorEnv(), TIMEOUT);
		assertEquals(0, result.getExitCode());
	}

	/** 3. dry-run push + GIT_TRACE + ssh BatchMode/ConnectTimeout：最接近真实 push 的安全等价。 */
	@Test
	void dryRunPushWithTraceAndSshOptionsReturnsFast() {
		Map<String, String> env = orchestratorEnv();
		env.put("GIT_TRACE", "1");
		env.put("GIT_TRACE_PACKET", "1");
		env.put("GIT_SSH_COMMAND", "ssh -vvv -o BatchMode=yes -o ConnectTimeout=10");
		CommandResult result = run(List.of("git", "push", "--dry-run", "origin", BRANCH),
			env, TIMEOUT);
		// dry-run 本身 exit 0；重点是不卡 + 有 trace 证据
		assertEquals(0, result.getExitCode());
		assertTrue(result.getError() != null
			&& (result.getError().contains("trace") || result.getError().toLowerCase().contains("debug1")),
			"stderr 应含 GIT_TRACE/ssh -vvv 输出，实际: " + (result.getError() == null ? "" : result.getError()));
	}

	/** 4. 真实 push 到本地 bare 仓库（上传阶段 + receive-pack + report-status，不触网）。 */
	@Test
	void realPushToLocalBareReturnsFast() throws Exception {
		Path bare = Files.createTempDirectory("pushdiag-bare");
		run(List.of("git", "init", "--bare", bare.toString()), null, TIMEOUT);
		Map<String, String> env = orchestratorEnv();
		env.put("GIT_TRACE_PACKET", "1");
		CommandResult result = run(List.of("git", "push", bare.toString(), BRANCH),
			env, TIMEOUT);
		assertEquals(0, result.getExitCode(), "本地 bare push 必须成功: " + result.getError());
	}

	/** 5. 大输出压力：>1MB stdout + stderr 同时产生，验证 pipe 并发 drain 无死锁。 */
	@Test
	void largeConcurrentOutputDoesNotDeadlock() {
		Map<String, String> env = new LinkedHashMap<>();
		env.put("GIT_ASKPASS", "/dev/null"); // 保持与真实 env 形状相似
		CommandResult result = run(List.of("sh", "-c",
			"seq 1 300000; echo '--- stderr block ---' >&2; seq 1 300000 >&2"), env, TIMEOUT);
		assertEquals(0, result.getExitCode());
		assertTrue(result.getOutput().length() > 1_000_000, "stdout 必须完整读出");
		assertTrue(result.getError().contains("stderr block"), "stderr 必须完整读出");
	}
}
