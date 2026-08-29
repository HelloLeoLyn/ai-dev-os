package com.aidevos.orchestrator.openclaw.service;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.aidevos.orchestrator.openclaw.client.OpenClawClient;
import com.aidevos.orchestrator.openclaw.config.OpenClawProperties;
import com.aidevos.orchestrator.openclaw.model.GatewayResponse;
import com.aidevos.orchestrator.openclaw.model.OpenClawTaskRequest;
import com.aidevos.orchestrator.openclaw.model.OpenClawTaskResult;
import com.aidevos.orchestrator.network.NetworkExecutionContext;
import org.springframework.stereotype.Service;

@Service
public class OpenClawTaskService {

	private static final String STATUS_OK = "ok";

	private static final String STATUS_ERROR = "error";

	private static final String STATUS_TIMEOUT = "timeout";

	private static final String STATUS_PENDING = "pending";

	private final OpenClawClient openClawClient;
	private final OpenClawProperties properties;

	public OpenClawTaskService(OpenClawClient openClawClient, OpenClawProperties properties) {
		this.openClawClient = openClawClient;
		this.properties = properties;
	}

	public CompletableFuture<OpenClawTaskResult> execute(OpenClawTaskRequest request) {
		return execute(request, null);
	}
	public CompletableFuture<OpenClawTaskResult> execute(OpenClawTaskRequest request, NetworkExecutionContext context) {
		if(context==null) return CompletableFuture.failedFuture(new IllegalStateException("NETWORK_EXECUTION_CONTEXT_REQUIRED"));
		validateRequest(request);
		Map<String, Object> agentParams = Map.of(
				"agentId", request.agentId(),
				"message", request.message(),
				"idempotencyKey", UUID.randomUUID().toString());

		return request("agent", agentParams, context)
			.thenCompose(agentResponse -> waitForAgent(agentResponse, context));
	}

	private CompletableFuture<OpenClawTaskResult> waitForAgent(GatewayResponse agentResponse, NetworkExecutionContext context) {
		String runId = requiredString(agentResponse.payload(), "runId", "agent");
		String sessionKey = requiredString(agentResponse.payload(), "sessionKey", "agent");

		return request("agent.wait", Map.of(
				"runId", runId,
				"timeoutMs", properties.getAgentWaitTimeout().toMillis()), context)
			.thenCompose(waitResponse -> handleWaitResponse(runId, sessionKey, waitResponse, context));
	}

	private CompletableFuture<OpenClawTaskResult> handleWaitResponse(String runId, String sessionKey,
			GatewayResponse waitResponse, NetworkExecutionContext context) {
		String status = requiredString(waitResponse.payload(), "status", "agent.wait");
		if (STATUS_OK.equals(status)) {
			return loadHistory(runId, sessionKey, context);
		}
		if (STATUS_ERROR.equals(status) || STATUS_TIMEOUT.equals(status) || STATUS_PENDING.equals(status)) {
			return CompletableFuture.completedFuture(new OpenClawTaskResult(runId, sessionKey, status, null));
		}
		return CompletableFuture.failedFuture(
				new IllegalStateException("Unknown agent.wait status: " + status));
	}

	private CompletableFuture<OpenClawTaskResult> loadHistory(String runId, String sessionKey, NetworkExecutionContext context) {
		return request("chat.history", Map.of("sessionKey", sessionKey), context)
			.thenApply(historyResponse -> new OpenClawTaskResult(
					runId, sessionKey, STATUS_OK, parseHistoryOutput(historyResponse.payload())));
	}

	private CompletableFuture<GatewayResponse> request(String method, Map<String, Object> params, NetworkExecutionContext context) {
		if (!openClawClient.isConnected()) {
			// RUNTIME-RELIABILITY-V1：connect 必须有界，禁止无限 join。
			try {
				openClawClient.connect(context).get(15, TimeUnit.SECONDS);
			}
			catch (Exception exception) {
				return CompletableFuture.failedFuture(new IllegalStateException(
					"OpenClaw connect timed out or failed: "
						+ (exception.getMessage() == null ? exception.getClass().getSimpleName()
							: exception.getMessage()), exception));
			}
		}
		return openClawClient.request(method, params, context);
	}

	private String parseHistoryOutput(Map<String, Object> payload) {
		if (payload == null || !(payload.get("messages") instanceof List<?> messages)) {
			throw new IllegalStateException("chat.history response is missing messages");
		}

		String output = null;
		for (Object item : messages) {
			if (!(item instanceof Map<?, ?> message) || !"assistant".equals(message.get("role"))) {
				continue;
			}
			String text = extractText(message.get("content"));
			if (text != null && !text.isBlank()) {
				output = text;
			}
		}
		if (output == null) {
			throw new IllegalStateException("chat.history response has no assistant output");
		}
		return output;
	}

	private String extractText(Object content) {
		if (content instanceof String text) {
			return text;
		}
		if (!(content instanceof List<?> parts)) {
			return null;
		}

		StringBuilder text = new StringBuilder();
		for (Object partValue : parts) {
			if (!(partValue instanceof Map<?, ?> part)
					|| !"text".equals(part.get("type"))
					|| !(part.get("text") instanceof String value)
					|| value.isBlank()) {
				continue;
			}
			if (!text.isEmpty()) {
				text.append(System.lineSeparator());
			}
			text.append(value);
		}
		return text.toString();
	}

	private String requiredString(Map<String, Object> payload, String field, String method) {
		if (payload != null && payload.get(field) instanceof String value && !value.isBlank()) {
			return value;
		}
		throw new IllegalStateException(method + " response is missing " + field);
	}

	private void validateRequest(OpenClawTaskRequest request) {
		if (request == null) {
			throw new IllegalArgumentException("OpenClaw task request is required");
		}
		if (request.agentId() == null || request.agentId().isBlank()) {
			throw new IllegalArgumentException("OpenClaw agentId is required");
		}
		if (request.message() == null || request.message().isBlank()) {
			throw new IllegalArgumentException("OpenClaw message is required");
		}
	}
}
