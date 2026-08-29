package com.aidevos.orchestrator.executor.command;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.aidevos.orchestrator.executor.command.approval.ApprovalDecision;
import com.aidevos.orchestrator.executor.command.approval.ApprovalGate;
import com.aidevos.orchestrator.executor.command.approval.ApprovalRequest;
import com.aidevos.orchestrator.executor.command.policy.CommandPolicy;
import com.aidevos.orchestrator.executor.command.policy.PolicyDecision;
import com.aidevos.orchestrator.executor.command.policy.PolicyAction;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import com.aidevos.orchestrator.network.ProxyEnvironmentService;
import com.aidevos.orchestrator.network.NetworkExecutionContext;

@Component
public class CommandExecutor {

	private final CommandPolicy commandPolicy;
	private final ApprovalGate approvalGate;
	private final ProxyEnvironmentService proxyEnvironmentService;
	private final Duration defaultTimeout;

	public CommandExecutor() {
		this(options -> PolicyDecision.allow("policy-disabled"), new ApprovalGate(), null,
			Duration.ofMinutes(15));
	}

	public CommandExecutor(CommandPolicy commandPolicy) {
		this(commandPolicy, new ApprovalGate(), null, Duration.ofMinutes(15));
	}

	public CommandExecutor(CommandPolicy commandPolicy, ApprovalGate approvalGate) {
		this(commandPolicy, approvalGate, null, Duration.ofMinutes(15));
	}

	public CommandExecutor(CommandPolicy commandPolicy, ApprovalGate approvalGate,
			ProxyEnvironmentService proxyEnvironmentService) {
		this(commandPolicy, approvalGate, proxyEnvironmentService, Duration.ofMinutes(15));
	}

	/**
	 * 测试/装配共用构造：显式默认超时（Spring 注入 ${executor.command.default-timeout:15m}）。
	 * RUNTIME-RELIABILITY-V1：所有命令必须有界，禁止无限 waitFor。
	 */
	@Autowired
	public CommandExecutor(CommandPolicy commandPolicy, ApprovalGate approvalGate,
			ProxyEnvironmentService proxyEnvironmentService,
			@Value("${executor.command.default-timeout:15m}") Duration defaultTimeout) {
		this.commandPolicy = commandPolicy;
		this.approvalGate = approvalGate;
		this.proxyEnvironmentService = proxyEnvironmentService;
		this.defaultTimeout = defaultTimeout == null ? Duration.ofMinutes(15) : defaultTimeout;
	}

	public CommandResult execute(List<String> command) {
		CommandOptions options = new CommandOptions();
		options.setCommand(command);
		return execute(options);
	}

	public CommandResult execute(CommandOptions options) {
		PolicyDecision decision = commandPolicy.evaluate(options);
		if (decision.action() == PolicyAction.DENY) {
			return result(false, -1, "", "Command denied by policy rule: " + decision.ruleId());
		}
		if (decision.action() == PolicyAction.REQUIRE_APPROVAL) {
			ApprovalRequest request = approvalRequest(options, decision);
			if (approvalGate.evaluate(request) != ApprovalDecision.APPROVED) {
				return result(false, -1, "", "APPROVAL_REQUIRED");
			}
		}

		Process process = null;
		try {
			ProcessBuilder processBuilder = new ProcessBuilder(options.getCommand());
			if (options.isRuntimeNetworkEnabled()) {
				NetworkExecutionContext context=options.getNetworkContext();
				if(context==null) throw new IllegalStateException("NETWORK_EXECUTION_CONTEXT_REQUIRED");
				com.aidevos.orchestrator.network.ProxyEnvironmentService.PROXY_KEYS.forEach(processBuilder.environment()::remove);
				if(context.mode()==com.aidevos.orchestrator.network.ProxyMode.CUSTOM) {
					String http=context.httpProxy(), https=context.httpsProxy(), socks=context.socks5Proxy();
					if((http==null||http.isBlank())&&(https==null||https.isBlank())&&(socks==null||socks.isBlank())) throw new IllegalStateException("NETWORK_SNAPSHOT_PROXY_DETAILS_REQUIRED");
					if(http!=null&&!http.isBlank()){processBuilder.environment().put("HTTP_PROXY",http);processBuilder.environment().put("http_proxy",http);}
					if(https!=null&&!https.isBlank()){processBuilder.environment().put("HTTPS_PROXY",https);processBuilder.environment().put("https_proxy",https);}
					if(socks!=null&&!socks.isBlank()){processBuilder.environment().put("ALL_PROXY",socks);processBuilder.environment().put("all_proxy",socks);}
				}
				processBuilder.environment().put("NO_PROXY",context.noProxy()==null?"localhost,127.0.0.1,::1":context.noProxy());
				processBuilder.environment().put("no_proxy",processBuilder.environment().get("NO_PROXY"));
			}
			for (Map.Entry<String, String> entry : options.getEnvironment().entrySet()) {
				if (entry.getValue() == null) processBuilder.environment().remove(entry.getKey());
				else processBuilder.environment().put(entry.getKey(), entry.getValue());
			}
			if (options.getWorkingDirectory() != null && !options.getWorkingDirectory().isBlank()) {
				processBuilder.directory(new File(options.getWorkingDirectory()));
			}
			process = processBuilder.start();
			Process runningProcess = process;
			closeInput(runningProcess.getOutputStream());

			try (ExecutorService streamExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
				Future<String> output = streamExecutor.submit(() -> read(runningProcess.getInputStream()));
				Future<String> error = streamExecutor.submit(() -> read(runningProcess.getErrorStream()));
				// RUNTIME-RELIABILITY-V1：统一默认超时，禁止无限 waitFor。
				// 未显式设置 timeout 的命令（如本地 git commit/status/diff）也必须有界。
				Duration effectiveTimeout = options.getTimeout() != null
					? options.getTimeout() : defaultTimeout;
				if (!runningProcess.waitFor(effectiveTimeout.toNanos(), TimeUnit.NANOSECONDS)) {
					runningProcess.descendants().forEach(ProcessHandle::destroyForcibly);
					runningProcess.destroyForcibly();
					runningProcess.waitFor();
					return result(false, -1, "",
						"Command timed out after " + effectiveTimeout);
				}
				int exitCode = runningProcess.exitValue();

				return result(exitCode == 0, exitCode, output.get(), error.get());
			}
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			if (process != null) {
				process.destroyForcibly();
			}
			return result(false, -1, "", ex.getMessage());
		}
		catch (IOException | ExecutionException ex) {
			return result(false, -1, "", ex.getMessage());
		}
	}

	private ApprovalRequest approvalRequest(CommandOptions options, PolicyDecision decision) {
		return new ApprovalRequest(options.getCommand(), options.getWorkingDirectory(), decision.ruleId());
	}

	private String read(InputStream inputStream) throws IOException {
		return new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
	}

	private void closeInput(OutputStream input) throws IOException {
		input.close();
	}

	private CommandResult result(boolean success, int exitCode, String output, String error) {
		CommandResult result = new CommandResult();
		result.setSuccess(success);
		result.setExitCode(exitCode);
		result.setOutput(output);
		result.setError(error);
		return result;
	}
}
