package com.aidevos.orchestrator.openclaw.client;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import com.aidevos.orchestrator.network.NetworkExecutionContext;
import java.util.function.Consumer;

import com.aidevos.orchestrator.openclaw.model.GatewayEvent;
import com.aidevos.orchestrator.openclaw.model.GatewayRequest;
import com.aidevos.orchestrator.openclaw.model.GatewayResponse;

public interface OpenClawClient extends AutoCloseable {

	CompletableFuture<Void> connect();
	default CompletableFuture<Void> connect(NetworkExecutionContext context){throw new IllegalStateException("NETWORK_EXECUTION_CONTEXT_REQUIRED");}

	default CompletableFuture<GatewayResponse> request(String method, Map<String, Object> params) {
		return send(new GatewayRequest(UUID.randomUUID().toString(), method, params));
	}
	default CompletableFuture<GatewayResponse> request(String method, Map<String,Object> params, NetworkExecutionContext context) {
		throw new IllegalStateException("NETWORK_EXECUTION_CONTEXT_REQUIRED");
	}

	CompletableFuture<GatewayResponse> send(GatewayRequest request);

	void addEventListener(Consumer<GatewayEvent> listener);

	boolean isConnected();

	@Override
	void close();
}
