package com.aidevos.orchestrator.validationplan;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.aidevos.orchestrator.network.InMemoryNetworkSettingsRepository;
import com.aidevos.orchestrator.network.NetworkAwareHttpClientFactory;
import com.aidevos.orchestrator.network.ProxyEnvironmentService;
import com.aidevos.orchestrator.network.WindowsHostResolver;
import com.aidevos.orchestrator.validation.security.SecurityRedactor;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class HttpAiProviderClientTest {

	@Test
	void logsSafeProductionRequestObservationWithoutSensitivePayloads() throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/chat/completions", exchange -> {
			exchange.getResponseHeaders().add("x-request-id", "req-safe-1");
			byte[] response = "RESPONSE_BODY_SECRET".getBytes(StandardCharsets.UTF_8);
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

			assertThrows(IllegalStateException.class, () -> client.chatCompletion(context,
				"http://127.0.0.1:" + server.getAddress().getPort(), "actual-api-key",
				"deepseek-v4-flash", "REQUEST_BODY_SECRET", "user secret"));

			String logs = appender.list.stream().map(ILoggingEvent::getFormattedMessage)
				.reduce("", (left, right) -> left + "\n" + right);
			assertTrue(logs.contains("phase=STARTED"));
			assertTrue(logs.contains("phase=FINISHED"));
			assertTrue(logs.contains("credentialLength=14"));
			assertTrue(logs.contains("httpStatus=401"));
			assertTrue(logs.contains("providerRequestId=req-safe-1"));
			assertTrue(logs.contains("proxyRoute=DIRECT"));
			assertTrue(logs.contains("taskId=task-1"));
			assertTrue(logs.contains("exceptionType=java.lang.IllegalStateException"));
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
}
