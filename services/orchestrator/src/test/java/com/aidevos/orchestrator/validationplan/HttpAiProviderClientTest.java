package com.aidevos.orchestrator.validationplan;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.aidevos.orchestrator.network.InMemoryNetworkSettingsRepository;
import com.aidevos.orchestrator.network.NetworkAwareHttpClientFactory;
import com.aidevos.orchestrator.network.ProxyEnvironmentService;
import com.aidevos.orchestrator.network.ProxyHostStrategy;
import com.aidevos.orchestrator.network.ProxyMode;
import com.aidevos.orchestrator.network.ProxySettings;
import com.aidevos.orchestrator.network.WindowsHostResolver;
import com.aidevos.orchestrator.network.NetworkExecutionContext;
import com.aidevos.orchestrator.modelregistry.ModelExecutionContext;
import com.aidevos.orchestrator.validation.security.SecurityRedactor;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class HttpAiProviderClientTest {

	@Test
	void logsSafeProductionRequestObservationWithoutSensitivePayloads() throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		AtomicReference<String> authorization = new AtomicReference<>();
		server.createContext("/chat/completions", exchange -> {
			authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
			exchange.getResponseHeaders().add("x-request-id", "req-safe-1");
			exchange.getResponseHeaders().add("WWW-Authenticate", "Bearer realm=provider");
			byte[] response = """
				{"error":{"code":"invalid_api_key","type":"authentication_error",\
				"message":"api_key: actual-api-key"}}
				""".getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(401, response.length);
			exchange.getResponseBody().write(response);
			exchange.close();
		});
		server.start();
		Logger logger = (Logger) LoggerFactory.getLogger(HttpAiProviderClient.class);
		ListAppender<ILoggingEvent> appender = new ListAppender<>();
		appender.start();
		logger.addAppender(appender);
		try {
			var environment = new ProxyEnvironmentService(
				new InMemoryNetworkSettingsRepository(), mock(WindowsHostResolver.class));
			var client = new HttpAiProviderClient(
				new NetworkAwareHttpClientFactory(environment), new ObjectMapper(),
				new SecurityRedactor());
			var context = new AiProviderClient.RequestContext("deepseek",
				"ENVIRONMENT:DEEPSEEK_API_KEY", "task-1", "job-1", "run-1", "step-1",
				"attempt-1");

			ProviderHttpException failure = assertThrows(ProviderHttpException.class,
				() -> client.chatCompletion(context, directNetwork(),
				model("http://127.0.0.1:" + server.getAddress().getPort()), "actual-api-key",
				"REQUEST_BODY_SECRET", "user secret"));
			assertEquals("Bearer actual-api-key", authorization.get(),
				"真实 JDK HttpClient 必须向 Provider 发送 Bearer Authorization");
			assertEquals(401, failure.getStatus());
			assertEquals("PROVIDER_AUTHENTICATION_FAILED", failure.getNormalizedErrorCode());
			assertEquals("req-safe-1", failure.getRequestId());
			assertEquals("Bearer realm=provider", failure.getChallenge());
			assertEquals("invalid_api_key", failure.getProviderErrorCode());
			assertFalse(failure.getMessage().contains("actual-api-key"));

			String logs = appender.list.stream().map(ILoggingEvent::getFormattedMessage)
				.reduce("", (left, right) -> left + "\n" + right);
			assertTrue(logs.contains("phase=STARTED"));
			assertTrue(logs.contains("phase=FINISHED"));
			assertTrue(logs.contains("credentialLength=14"));
			assertTrue(logs.contains("httpStatus=401"));
			assertTrue(logs.contains("providerRequestId=req-safe-1"));
			assertTrue(logs.contains("proxyRoute=DIRECT"));
			assertTrue(logs.contains("taskId=task-1"));
			assertTrue(logs.contains(
				"exceptionType=com.aidevos.orchestrator.validationplan.ProviderHttpException"));
			assertFalse(logs.contains("actual-api-key"));
			assertFalse(logs.contains("Authorization"));
			assertFalse(logs.contains("REQUEST_BODY_SECRET"));
			assertFalse(logs.contains("RESPONSE_BODY_SECRET"));
		}
		finally {
			logger.detachAppender(appender);
			server.stop(0);
		}
	}

	@Test
	void classifies403OnlyAsAuthenticationWithStructuredInvalidCredentialEvidence()
			throws Exception {
		ProviderHttpException invalid = failure(403, """
			{"error":{"code":"invalid_api_key","type":"authentication_error",\
			"message":"credential rejected"}}
			""");
		ProviderHttpException denied = failure(403, """
			{"error":{"code":"model_access_denied","type":"permission_error",\
			"message":"model permission denied"}}
			""");
		ProviderHttpException unknown = failure(403, "forbidden by upstream policy");

		assertEquals("PROVIDER_AUTHENTICATION_FAILED", invalid.getNormalizedErrorCode());
		assertEquals("PROVIDER_ACCESS_DENIED", denied.getNormalizedErrorCode());
		assertEquals("PROVIDER_ACCESS_DENIED", unknown.getNormalizedErrorCode());
		assertEquals("Non-JSON provider error response", unknown.getResponseSummary(),
			"原始非 JSON body 不得进入异常");
		assertFalse(unknown.getMessage().contains("upstream policy"));
	}

	@Test
	void preservesExistingRetryClassificationFor429And5xx() throws Exception {
		assertEquals("PROXY_AUTHENTICATION_FAILED", failure(407,
			"proxy authentication required").getNormalizedErrorCode());
		assertEquals("RATE_LIMITED", failure(429,
			"{\"error\":{\"code\":\"rate_limit\",\"message\":\"slow down\"}}")
			.getNormalizedErrorCode());
		assertEquals("TEMPORARY_PROVIDER_FAILURE", failure(503,
			"{\"error\":{\"code\":\"unavailable\",\"message\":\"try later\"}}")
			.getNormalizedErrorCode());
	}

	@Test
	void unauthenticatedCustomProxyPreservesBearerClassificationAndRedaction() throws Exception {
		HttpServer provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
		List<String> providerAuthorization = new CopyOnWriteArrayList<>();
		List<String> leakedProxyAuthorization = new CopyOnWriteArrayList<>();
		provider.createContext("/chat/completions", exchange -> {
			providerAuthorization.add(exchange.getRequestHeaders().getFirst("Authorization"));
			String leaked = exchange.getRequestHeaders().getFirst("Proxy-Authorization");
			if (leaked != null) leakedProxyAuthorization.add(leaked);
			int status = calls.getAndIncrement() == 0 ? 401 : 403;
			String body = status == 401
				? "{\"error\":{\"code\":\"invalid_api_key\",\"message\":\"invalid key\"}}"
				: "{\"error\":{\"code\":\"model_access_denied\",\"message\":\"denied\"}}";
			if (status == 401) exchange.getResponseHeaders()
				.add("WWW-Authenticate", "Bearer realm=provider");
			byte[] response = body.getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(status, response.length);
			exchange.getResponseBody().write(response);
			exchange.close();
		});
		provider.start();
		try (LocalHttpProxy proxy = new LocalHttpProxy(provider.getAddress().getPort())) {
			proxy.start();
			InMemoryNetworkSettingsRepository repository = new InMemoryNetworkSettingsRepository();
			ProxyEnvironmentService environment = new ProxyEnvironmentService(repository,
				mock(WindowsHostResolver.class));
			ProxySettings settings = new ProxySettings();
			settings.setMode(ProxyMode.CUSTOM);
			settings.setHostStrategy(ProxyHostStrategy.MANUAL);
			settings.setHttpProxy("http://127.0.0.1:" + proxy.port());
			environment.save(settings);
			HttpAiProviderClient client = new HttpAiProviderClient(
				new NetworkAwareHttpClientFactory(environment), new ObjectMapper(),
				new SecurityRedactor());
			String baseUrl = "http://provider.test:" + provider.getAddress().getPort();
			Logger logger = (Logger) LoggerFactory.getLogger(HttpAiProviderClient.class);
			ListAppender<ILoggingEvent> appender = new ListAppender<>();
			appender.start();
			logger.addAppender(appender);
			try {
				NetworkExecutionContext network = customNetwork(proxy.port());
				ProviderHttpException unauthorized = assertThrows(ProviderHttpException.class,
					() -> client.chatCompletion(AiProviderClient.RequestContext.empty(), network,
						model(baseUrl), "provider-key", "system", "user"));
				ProviderHttpException forbidden = assertThrows(ProviderHttpException.class,
					() -> client.chatCompletion(AiProviderClient.RequestContext.empty(), network,
						model(baseUrl), "provider-key", "system", "user"));

				assertEquals("PROVIDER_AUTHENTICATION_FAILED",
					unauthorized.getNormalizedErrorCode());
				assertEquals("PROVIDER_ACCESS_DENIED", forbidden.getNormalizedErrorCode());
				assertEquals(List.of("Bearer provider-key", "Bearer provider-key"),
					providerAuthorization,
					"无认证 CUSTOM Proxy 必须向 Provider 保留 Bearer Authorization");
				assertTrue(leakedProxyAuthorization.isEmpty(),
					"无认证 CUSTOM Proxy 不得产生 Proxy-Authorization");
				assertFalse(unauthorized.getMessage().contains("provider-key"));
				assertFalse(forbidden.getMessage().contains("provider-key"));
				String logs = appender.list.stream().map(ILoggingEvent::getFormattedMessage)
					.reduce("", (left, right) -> left + "\n" + right);
				assertTrue(logs.contains("proxyRoute=PROXY"));
				assertFalse(logs.contains("httpStatus=407"));
				assertFalse(logs.contains("provider-key"));
				proxy.assertHealthy();
			}
			finally {
				logger.detachAppender(appender);
			}
		}
		finally {
			provider.stop(0);
		}
	}

	private ProviderHttpException failure(int status, String body) throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/chat/completions", exchange -> {
			byte[] response = body.getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(status, response.length);
			exchange.getResponseBody().write(response);
			exchange.close();
		});
		server.start();
		try {
			var environment = new ProxyEnvironmentService(
				new InMemoryNetworkSettingsRepository(), mock(WindowsHostResolver.class));
			var client = new HttpAiProviderClient(new NetworkAwareHttpClientFactory(environment),
				new ObjectMapper(), new SecurityRedactor());
			return assertThrows(ProviderHttpException.class, () -> client.chatCompletion(
				AiProviderClient.RequestContext.empty(), directNetwork(),
				model("http://127.0.0.1:" + server.getAddress().getPort()), "test-key",
				"system", "user"));
		}
		finally {
			server.stop(0);
		}
	}

	private static ModelExecutionContext model(String baseUrl) {
		return new ModelExecutionContext("model", "provider", baseUrl, "TEST_API_KEY",
			"codex", 0.0, 256, 10, 0);
	}

	private static NetworkExecutionContext directNetwork() {
		return new NetworkExecutionContext("direct",1,ProxyMode.DIRECT,"direct","",0,
			null,null,null,"localhost,127.0.0.1,::1",10,60);
	}

	private static NetworkExecutionContext customNetwork(int port) {
		String proxy="http://127.0.0.1:"+port;
		return new NetworkExecutionContext("custom",1,ProxyMode.CUSTOM,"http","127.0.0.1",
			port,proxy,null,null,"localhost,127.0.0.1,::1",10,60);
	}

	private static final class LocalHttpProxy implements AutoCloseable {
		private final ServerSocket server;
		private final int providerPort;
		private final AtomicReference<Throwable> failure = new AtomicReference<>();
		private volatile boolean running = true;
		private Thread thread;

		private LocalHttpProxy(int providerPort) throws Exception {
			this.server = new ServerSocket(0, 20, java.net.InetAddress.getByName("127.0.0.1"));
			this.server.setSoTimeout(500);
			this.providerPort = providerPort;
		}

		private int port() { return server.getLocalPort(); }
		private void start() {
			thread = Thread.ofPlatform().name("provider-http-test-proxy").start(() -> {
				while (running) {
					try (Socket socket = server.accept()) {
						handle(socket);
					}
					catch (java.net.SocketTimeoutException ignored) {
						// Periodically observe close().
					}
					catch (Throwable exception) {
						if (running) failure.compareAndSet(null, exception);
					}
				}
			});
		}

		private void handle(Socket socket) throws Exception {
			InputStream input = socket.getInputStream();
			byte[] headerBytes = readHeaders(input);
			String headersText = new String(headerBytes, StandardCharsets.ISO_8859_1);
			String[] lines = headersText.split("\\r\\n");
			String[] requestLine = lines[0].split(" ", 3);
			Map<String, String> headers = new HashMap<>();
			for (int i = 1; i < lines.length; i++) {
				int separator = lines[i].indexOf(':');
				if (separator > 0) headers.put(lines[i].substring(0, separator).toLowerCase(),
					lines[i].substring(separator + 1).trim());
			}
			int length = Integer.parseInt(headers.getOrDefault("content-length", "0"));
			byte[] body = input.readNBytes(length);
			URI original = URI.create(requestLine[1]);
			URI target = URI.create("http://127.0.0.1:" + providerPort + original.getRawPath());
			HttpRequest.Builder forwarded = HttpRequest.newBuilder(target)
				.header("Content-Type", headers.getOrDefault("content-type", "application/json"));
			String authorization = headers.get("authorization");
			if (authorization != null) forwarded.header("Authorization", authorization);
			HttpResponse<byte[]> response = HttpClient.newHttpClient().send(
				forwarded.POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(),
				HttpResponse.BodyHandlers.ofByteArray());
			Map<String, String> responseHeaders = new HashMap<>();
			response.headers().firstValue("WWW-Authenticate")
				.ifPresent(value -> responseHeaders.put("WWW-Authenticate", value));
			write(socket.getOutputStream(), response.statusCode(), responseHeaders,
				new String(response.body(), StandardCharsets.UTF_8));
		}

		private byte[] readHeaders(InputStream input) throws Exception {
			ByteArrayOutputStream output = new ByteArrayOutputStream();
			int matched = 0;
			while (matched < 4) {
				int value = input.read();
				if (value < 0) throw new IllegalStateException("Proxy request ended before headers");
				output.write(value);
				byte expected = new byte[] {'\r', '\n', '\r', '\n'}[matched];
				matched = value == expected ? matched + 1 : value == '\r' ? 1 : 0;
			}
			return output.toByteArray();
		}

		private void write(OutputStream output, int status, Map<String, String> headers,
				String body) throws Exception {
			byte[] content = body.getBytes(StandardCharsets.UTF_8);
			String reason = status == 407 ? "Proxy Authentication Required"
				: status == 401 ? "Unauthorized" : status == 403 ? "Forbidden" : "Response";
			StringBuilder head = new StringBuilder("HTTP/1.1 ").append(status).append(' ')
				.append(reason).append("\r\nContent-Length: ").append(content.length)
				.append("\r\nConnection: close\r\n");
			headers.forEach((name, value) -> head.append(name).append(": ").append(value)
				.append("\r\n"));
			output.write((head + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
			output.write(content);
			output.flush();
		}

		private void assertHealthy() {
			if (failure.get() != null) throw new AssertionError("Local proxy failed", failure.get());
		}

		@Override
		public void close() throws Exception {
			running = false;
			server.close();
			if (thread != null) thread.join(2000);
			assertHealthy();
		}
	}
}
