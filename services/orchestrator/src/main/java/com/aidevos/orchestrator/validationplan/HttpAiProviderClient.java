package com.aidevos.orchestrator.validationplan;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;

import com.aidevos.orchestrator.network.NetworkAwareHttpClientFactory;
import com.aidevos.orchestrator.network.NetworkAwareHttpClientFactory.HttpClientObservation;
import com.aidevos.orchestrator.validation.security.SecurityRedactor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * HTTP 版 AiProviderClient：OpenAI 兼容 /chat/completions。
 * 复用 NetworkAwareHttpClientFactory（代理/网络感知），不建立新 framework。
 */
@Component
public class HttpAiProviderClient implements AiProviderClient {

	private static final Duration TIMEOUT = Duration.ofSeconds(60);
	private static final Logger logger = LoggerFactory.getLogger(HttpAiProviderClient.class);

	private final NetworkAwareHttpClientFactory httpClientFactory;
	private final ObjectMapper mapper;
	private final SecurityRedactor redactor;

	public HttpAiProviderClient(NetworkAwareHttpClientFactory httpClientFactory,
			ObjectMapper mapper, SecurityRedactor redactor) {
		this.httpClientFactory = httpClientFactory;
		this.mapper = mapper;
		this.redactor = redactor;
	}

	@Override
	public String chatCompletion(String baseUrl, String apiKey, String model,
			String systemPrompt, String userPrompt) {
		return chatCompletion(RequestContext.empty(), baseUrl, apiKey, model, systemPrompt,
			userPrompt);
	}

	@Override
	public String chatCompletion(RequestContext context, String baseUrl, String apiKey,
			String model, String systemPrompt, String userPrompt) {
		URI target = null;
		HttpClientObservation observation = null;
		Integer status = null;
		String providerRequestId = null;
		try {
			String url = baseUrl.endsWith("/") ? baseUrl + "chat/completions"
				: baseUrl + "/chat/completions";
			target = URI.create(url);
			String body = mapper.writeValueAsString(Map.of(
				"model", model,
				"messages", java.util.List.of(
					Map.of("role", "system", "content", systemPrompt),
					Map.of("role", "user", "content", userPrompt)),
				"temperature", 0,
				"response_format", Map.of("type", "json_object")));
			HttpRequest request = HttpRequest.newBuilder(target)
				.timeout(TIMEOUT)
				.header("Content-Type", "application/json")
				.header("Authorization", "Bearer " + apiKey)
				.POST(HttpRequest.BodyPublishers.ofString(body))
				.build();
			observation = httpClientFactory.observation(target, TIMEOUT);
			log("STARTED", context, model, target, apiKey, observation, null, null, null);
			HttpResponse<String> response = observation.client()
				.send(request, HttpResponse.BodyHandlers.ofString());
			status = response.statusCode();
			providerRequestId = requestId(response);
			if (response.statusCode() != 200) {
				throw new IllegalStateException("AI provider returned HTTP "
					+ response.statusCode());
			}
			Map<?, ?> json = mapper.readValue(response.body(), Map.class);
			java.util.List<?> choices = (java.util.List<?>) json.get("choices");
			if (choices == null || choices.isEmpty()) {
				throw new IllegalStateException("AI provider returned no choices");
			}
			Map<?, ?> message = (Map<?, ?>) ((Map<?, ?>) choices.get(0)).get("message");
			Object content = message == null ? null : message.get("content");
			if (content == null) {
				throw new IllegalStateException("AI provider returned empty content");
			}
			log("FINISHED", context, model, target, apiKey, observation, status,
				providerRequestId, null);
			return String.valueOf(content);
		}
		catch (Exception exception) {
			log("FINISHED", context, model, target, apiKey, observation, status,
				providerRequestId, exception.getClass().getName());
			if (exception instanceof RuntimeException runtime) {
				throw runtime;
			}
			throw new IllegalStateException("AI provider call failed: " + exception.getMessage(),
				exception);
		}
	}

	private String requestId(HttpResponse<?> response) {
		for (String name : java.util.List.of("x-request-id", "request-id", "x-ds-request-id",
				"cf-ray")) {
			String value = response.headers().firstValue(name).orElse(null);
			if (value != null && !value.isBlank()) return redactor.redact(value);
		}
		return null;
	}

	private void log(String phase, RequestContext context, String model, URI target,
			String apiKey, HttpClientObservation observation, Integer status,
			String providerRequestId, String exceptionType) {
		RequestContext safeContext = context == null ? RequestContext.empty() : context;
		logger.info("AI_PROVIDER_REQUEST phase={} providerId={} resolvedModelId={} targetHost={} targetPath={} credentialSource={} credentialLength={} credentialSha256Prefix={} networkMode={} networkVersion={} httpClientCacheKey={} httpClientCreatedAt={} proxyRoute={} httpStatus={} providerRequestId={} exceptionType={} taskId={} jobId={} planRunId={} stepId={} attemptId={}",
			phase, safe(safeContext.providerId()), safe(model),
			target == null ? "" : safe(target.getHost()),
			target == null ? "" : safe(target.getPath()), safe(safeContext.credentialSource()),
			apiKey == null ? 0 : apiKey.length(), fingerprint(apiKey),
			observation == null ? "" : observation.networkMode(),
			observation == null ? "" : observation.networkVersion(),
			observation == null ? "" : safe(observation.cacheKey()),
			observation == null ? "" : observation.createdAt(),
			observation == null ? "" : observation.proxyRoute(), status == null ? "" : status,
			safe(providerRequestId), safe(exceptionType), safe(safeContext.taskId()),
			safe(safeContext.jobId()), safe(safeContext.planRunId()), safe(safeContext.stepId()),
			safe(safeContext.attemptId()));
	}

	private String safe(Object value) {
		return redactor.redact(value == null ? "" : String.valueOf(value));
	}

	private String fingerprint(String apiKey) {
		if (apiKey == null) return "";
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256")
				.digest(apiKey.getBytes(java.nio.charset.StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest).substring(0, 8);
		}
		catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 unavailable", exception);
		}
	}
}
