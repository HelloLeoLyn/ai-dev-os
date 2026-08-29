package com.aidevos.orchestrator.openclaw.client;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

import com.aidevos.orchestrator.openclaw.config.OpenClawProperties;
import com.aidevos.orchestrator.openclaw.model.GatewayEvent;
import com.aidevos.orchestrator.openclaw.model.GatewayRequest;
import com.aidevos.orchestrator.openclaw.model.GatewayResponse;
import com.aidevos.orchestrator.network.NetworkAwareHttpClientFactory;
import com.aidevos.orchestrator.network.NetworkExecutionContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
public class OpenClawWebSocketClient implements OpenClawClient, WebSocket.Listener {

	private static final int PROTOCOL_VERSION = 4;

	private final OpenClawProperties properties;

	private final ObjectMapper objectMapper;

	private final HttpClient explicitHttpClient;

	private final NetworkAwareHttpClientFactory httpClientFactory;

	private final OpenClawDeviceIdentityStore deviceIdentityStore;

	private final Map<String, CompletableFuture<GatewayResponse>> pendingRequests = new ConcurrentHashMap<>();

	private final List<Consumer<GatewayEvent>> eventListeners = new CopyOnWriteArrayList<>();

	private final StringBuilder textBuffer = new StringBuilder();

	private volatile WebSocket webSocket;

	private volatile CompletableFuture<Void> connectFuture;

	private volatile String connectRequestId;
	private final Map<String, OpenClawWebSocketClient> partitions = new ConcurrentHashMap<>();
	private final String partitionKey;
	private final Map<String, OpenClawWebSocketClient> partitionOwner;

	@Autowired
	public OpenClawWebSocketClient(OpenClawProperties properties, ObjectMapper objectMapper,
			NetworkAwareHttpClientFactory httpClientFactory) {
		this.properties = properties;
		this.objectMapper = objectMapper;
		this.explicitHttpClient = null;
		this.httpClientFactory = httpClientFactory;
			this.partitionKey = null;
			this.partitionOwner = null;
		this.deviceIdentityStore = new OpenClawDeviceIdentityStore(
				properties.getDeviceIdentityPath(), objectMapper);
	}

	public OpenClawWebSocketClient(OpenClawProperties properties, ObjectMapper objectMapper) {
		this(properties, objectMapper, HttpClient.newBuilder()
			.connectTimeout(properties.getConnectTimeout()).build());
	}

	OpenClawWebSocketClient(OpenClawProperties properties, ObjectMapper objectMapper, HttpClient httpClient) {
		this.properties = properties;
		this.objectMapper = objectMapper;
		this.explicitHttpClient = httpClient;
		this.httpClientFactory = null;
		this.partitionKey = null;
		this.partitionOwner = null;
		this.deviceIdentityStore = new OpenClawDeviceIdentityStore(
				properties.getDeviceIdentityPath(), objectMapper);
	}

	@Override
	public synchronized CompletableFuture<Void> connect() {
		return connect(NetworkExecutionContext.fromSnapshot(Map.of("networkProfileId","legacy","networkProfileVersion",0,"networkMode","DIRECT","noProxy","localhost,127.0.0.1,::1")));
	}
	private OpenClawWebSocketClient(OpenClawProperties properties, ObjectMapper objectMapper, NetworkAwareHttpClientFactory factory, String key, Map<String,OpenClawWebSocketClient> owner) {
		this.properties=properties; this.objectMapper=objectMapper; this.explicitHttpClient=null; this.httpClientFactory=factory; this.partitionKey=key;
		this.partitionOwner=owner;
		this.deviceIdentityStore=new OpenClawDeviceIdentityStore(properties.getDeviceIdentityPath(),objectMapper);
	}
	@Override public synchronized CompletableFuture<Void> connect(NetworkExecutionContext networkContext) {
		if(networkContext==null) throw new IllegalStateException("NETWORK_EXECUTION_CONTEXT_REQUIRED");
		if (partitionKey == null && httpClientFactory != null) {
			String key=fingerprint(networkContext);
			OpenClawWebSocketClient child=partitions.computeIfAbsent(key,k->new OpenClawWebSocketClient(properties,objectMapper,httpClientFactory,k,partitions));
			return child.connect(networkContext);
		}
		if (isConnected()) {
			return CompletableFuture.completedFuture(null);
		}
		if (connectFuture != null && !connectFuture.isDone()) {
			return connectFuture;
		}

		connectFuture = new CompletableFuture<>();
		HttpClient client = explicitHttpClient != null ? explicitHttpClient
			: httpClientFactory.client(networkContext, properties.getConnectTimeout());
		client.newWebSocketBuilder()
			.connectTimeout(properties.getConnectTimeout())
			.header("Origin", "http://127.0.0.1:18789")
			.buildAsync(URI.create(properties.getGatewayUrl()), this)
			.whenComplete((socket, error) -> {
				if (error != null) {
					failConnection(new IllegalStateException("Unable to connect to OpenClaw Gateway", error));
				}
				else {
					webSocket = socket;
				}
			});
		return connectFuture;
	}
	@Override public CompletableFuture<GatewayResponse> request(String method, Map<String,Object> params, NetworkExecutionContext context) {
		if(context==null) return CompletableFuture.failedFuture(new IllegalStateException("NETWORK_EXECUTION_CONTEXT_REQUIRED"));
		if(partitionKey==null && httpClientFactory!=null) { OpenClawWebSocketClient child=partitions.get(fingerprint(context)); if(child==null)return CompletableFuture.failedFuture(new IllegalStateException("NETWORK_CONTEXT_NOT_CONNECTED")); return child.request(method,params); }
		return request(method,params);
	}
	String fingerprint(NetworkExecutionContext c){URI gateway=URI.create(properties.getGatewayUrl());String target=(gateway.getScheme()==null?"":gateway.getScheme().toLowerCase())+"://"+(gateway.getHost()==null?"":gateway.getHost().toLowerCase())+":"+effectivePort(gateway);if(c.bypass(gateway.getHost())||c.mode()==com.aidevos.orchestrator.network.ProxyMode.DIRECT)return target+"|DIRECT";String effective="https".equalsIgnoreCase(gateway.getScheme())?first(c.httpsProxy(),c.httpProxy(),c.socks5Proxy()):first(c.httpProxy(),c.socks5Proxy());return String.join("|",target,String.valueOf(c.mode()),safe(c.protocol()),safe(c.profileId()),String.valueOf(c.profileVersion()),safe(c.noProxy()),canonical(effective),canonical(c.httpProxy()),canonical(c.httpsProxy()),canonical(c.socks5Proxy()));}
	private int effectivePort(URI uri){if(uri.getPort()>0)return uri.getPort();return "wss".equalsIgnoreCase(uri.getScheme())||"https".equalsIgnoreCase(uri.getScheme())?443:80;}
	private String first(String... values){for(String value:values)if(value!=null&&!value.isBlank())return value;return null;}
	private String canonical(String raw){if(raw==null||raw.isBlank())return "";try{URI uri=URI.create(raw);if(uri.getUserInfo()!=null||uri.getScheme()==null||uri.getHost()==null||uri.getPort()<1)return "INVALID";return uri.getScheme().toLowerCase()+"://"+uri.getHost().toLowerCase()+":"+uri.getPort();}catch(Exception e){return "INVALID";}}
	private String safe(String value){return value==null?"":value;}

	@Override
	public CompletableFuture<GatewayResponse> send(GatewayRequest request) {
		WebSocket socket = webSocket;
		if (socket == null || socket.isOutputClosed()) {
			return CompletableFuture.failedFuture(
					new IllegalStateException("OpenClaw Gateway WebSocket is not connected"));
		}
		if (request.id() == null || request.id().isBlank()) {
			return CompletableFuture.failedFuture(new IllegalArgumentException("Gateway request id is required"));
		}

		CompletableFuture<GatewayResponse> responseFuture = new CompletableFuture<>();
		if (pendingRequests.putIfAbsent(request.id(), responseFuture) != null) {
			return CompletableFuture.failedFuture(
					new IllegalArgumentException("Duplicate Gateway request id: " + request.id()));
		}
		scheduleRequestTimeout(request.id(), responseFuture);

		try {
			String message = objectMapper.writeValueAsString(request);
			socket.sendText(message, true).whenComplete((ignored, error) -> {
				if (error != null) {
					CompletableFuture<GatewayResponse> pending = pendingRequests.remove(request.id());
					if (pending != null) {
						pending.completeExceptionally(
								new IllegalStateException("Unable to send OpenClaw Gateway request", error));
					}
				}
			});
		}
		catch (JacksonException error) {
			pendingRequests.remove(request.id());
			responseFuture.completeExceptionally(
					new IllegalArgumentException("Unable to serialize OpenClaw Gateway request", error));
		}
		return responseFuture;
	}

	private void scheduleRequestTimeout(String requestId, CompletableFuture<GatewayResponse> responseFuture) {
		long timeoutMillis = Math.max(0, properties.getRequestTimeout().toMillis());
		CompletableFuture.delayedExecutor(timeoutMillis, TimeUnit.MILLISECONDS).execute(() -> {
			if (pendingRequests.remove(requestId, responseFuture)) {
				responseFuture.completeExceptionally(
						new TimeoutException("OpenClaw Gateway request timed out: " + requestId));
			}
		});
	}

	@Override
	public void addEventListener(Consumer<GatewayEvent> listener) {
		eventListeners.add(listener);
	}

	@Override
	public boolean isConnected() {
		WebSocket socket = webSocket;
		return socket != null && !socket.isInputClosed() && !socket.isOutputClosed()
			&& connectFuture != null && connectFuture.isDone() && !connectFuture.isCompletedExceptionally();
	}

	@Override
	public void close() {
		WebSocket socket = webSocket;
		if (socket != null && !socket.isOutputClosed()) {
			socket.sendClose(WebSocket.NORMAL_CLOSURE, "client closing");
			socket.abort();
		}
		webSocket = null;
		failPending(new IllegalStateException("OpenClaw Gateway WebSocket closed"));
		removePartition();
	}

	@Override
	public void onOpen(WebSocket webSocket) {
		this.webSocket = webSocket;
		webSocket.request(1);
	}

	@Override
	public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
		String message = null;
		synchronized (textBuffer) {
			textBuffer.append(data);
			if (last) {
				message = textBuffer.toString();
				textBuffer.setLength(0);
			}
		}
		if (message != null) {
			handleMessage(message);
		}
		webSocket.request(1);
		return CompletableFuture.completedFuture(null);
	}

	@Override
	public CompletionStage<?> onPing(WebSocket webSocket, ByteBuffer message) {
		webSocket.request(1);
		return webSocket.sendPong(message);
	}

	@Override
	public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
		this.webSocket = null;
		IllegalStateException error = new IllegalStateException(
				"OpenClaw Gateway WebSocket closed with status " + statusCode);
		failConnection(error);
		failPending(error);
		return CompletableFuture.completedFuture(null);
	}

	@Override
	public void onError(WebSocket webSocket, Throwable error) {
		this.webSocket = null;
		IllegalStateException connectionError = new IllegalStateException(
				"OpenClaw Gateway WebSocket transport failed", error);
		failConnection(connectionError);
		failPending(connectionError);
	}

	private void handleMessage(String message) {
		try {
			JsonNode root = objectMapper.readTree(message);
			String type = root.path("type").asText();
			if ("event".equals(type)) {
				handleEvent(objectMapper.treeToValue(root, GatewayEvent.class));
			}
			else if ("res".equals(type)) {
				handleResponse(objectMapper.treeToValue(root, GatewayResponse.class));
			}
		}
		catch (JacksonException error) {
			IllegalStateException protocolError = new IllegalStateException(
					"Invalid OpenClaw Gateway message", error);
			failConnection(protocolError);
			failPending(protocolError);
		}
	}

	private void handleEvent(GatewayEvent event) {
		if ("connect.challenge".equals(event.event())) {
			Object nonce = event.payload() == null ? null : event.payload().get("nonce");
			if (!(nonce instanceof String challengeNonce) || challengeNonce.isBlank()) {
				failConnection(new IllegalStateException(
						"OpenClaw Gateway connect challenge is missing nonce"));
			}
			else {
				try {
					sendConnectRequest(challengeNonce);
				}
				catch (RuntimeException error) {
					failConnection(error);
				}
			}
		}
		for (Consumer<GatewayEvent> listener : eventListeners) {
			listener.accept(event);
		}
	}

	private void sendConnectRequest(String nonce) {
		connectRequestId = UUID.randomUUID().toString();
		String platform = System.getProperty("os.name", "unknown").toLowerCase();
		Map<String, Object> client = Map.of(
				"id", "openclaw-control-ui",
				"version", "1.2.2",
				"platform", platform,
				"mode", "webchat");
		String role = "operator";
		List<String> scopes = List.of("operator.read", "operator.write");
		long signedAt = System.currentTimeMillis();
		OpenClawDeviceIdentityStore.DeviceIdentity identity = deviceIdentityStore.loadOrCreate();
		String signaturePayload = String.join("|",
				"v3",
				identity.deviceId(),
				(String) client.get("id"),
				(String) client.get("mode"),
				role,
				String.join(",", scopes),
				Long.toString(signedAt),
				properties.getToken(),
				nonce,
				platform.trim().toLowerCase(),
				"");
		Map<String, Object> device = Map.of(
				"id", identity.deviceId(),
				"publicKey", identity.publicKeyBase64Url(),
				"signature", identity.sign(signaturePayload),
				"signedAt", signedAt,
				"nonce", nonce);
		Map<String, String> auth = properties.getToken() == null || properties.getToken().isBlank()
				? Map.of() : Map.of("token", properties.getToken());
		Map<String, Object> params = Map.ofEntries(
				Map.entry("minProtocol", PROTOCOL_VERSION),
				Map.entry("maxProtocol", PROTOCOL_VERSION),
				Map.entry("client", client),
				Map.entry("role", role),
				Map.entry("scopes", scopes),
				Map.entry("device", device),
				Map.entry("caps", List.of()),
				Map.entry("commands", List.of()),
				Map.entry("permissions", Map.of()),
				Map.entry("auth", auth),
				Map.entry("locale", "en-US"),
				Map.entry("userAgent", "ai-dev-os-orchestrator/1.2.2"));
		send(new GatewayRequest(connectRequestId, "connect", params));
	}

	private void handleResponse(GatewayResponse response) {
		OpenClawGatewayException gatewayException = response.ok()
				? null
				: new OpenClawGatewayException(response.error());
		CompletableFuture<GatewayResponse> pending = pendingRequests.remove(response.id());
		if (pending != null) {
			if (response.ok()) {
				pending.complete(response);
			}
			else {
				pending.completeExceptionally(gatewayException);
			}
		}

		if (response.id() != null && response.id().equals(connectRequestId)) {
			if (response.ok() && response.payload() != null
					&& "hello-ok".equals(response.payload().get("type"))) {
				connectFuture.complete(null);
			}
			else if (gatewayException != null) {
				failConnection(gatewayException);
			}
			else {
				failConnection(new IllegalStateException("Unexpected OpenClaw Gateway handshake response"));
			}
		}
	}

	private void failConnection(Throwable error) {
		removePartition();
		CompletableFuture<Void> future = connectFuture;
		if (future != null && !future.isDone()) {
			future.completeExceptionally(error);
		}
	}
	private void removePartition(){if(partitionOwner!=null&&partitionKey!=null)partitionOwner.remove(partitionKey,this);}

	private void failPending(Throwable error) {
		pendingRequests.forEach((id, future) -> future.completeExceptionally(error));
		pendingRequests.clear();
	}
}
