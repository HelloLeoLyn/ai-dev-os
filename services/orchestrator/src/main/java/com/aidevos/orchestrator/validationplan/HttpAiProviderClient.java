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
import com.aidevos.orchestrator.network.NetworkExecutionContext;
import com.aidevos.orchestrator.modelregistry.ModelExecutionContext;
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
		throw new IllegalStateException("NETWORK_EXECUTION_CONTEXT_REQUIRED");
	}
	@Override public String chatCompletion(RequestContext context, NetworkExecutionContext networkContext, String baseUrl, String apiKey, String model, String systemPrompt, String userPrompt) {
		if(networkContext==null) throw new IllegalStateException("NETWORK_EXECUTION_CONTEXT_REQUIRED");
		return chatCompletionWithClient(context,networkContext,baseUrl,apiKey,model,systemPrompt,userPrompt);
	}
	@Override public String chatCompletion(RequestContext context, NetworkExecutionContext networkContext,
			ModelExecutionContext modelContext, String apiKey, String systemPrompt, String userPrompt) {
		if(networkContext==null) throw new IllegalStateException("NETWORK_EXECUTION_CONTEXT_REQUIRED");
		if(modelContext==null) throw new IllegalStateException("MODEL_EXECUTION_CONTEXT_REQUIRED");
		if(modelContext.requestTimeoutSeconds()==null||modelContext.requestTimeoutSeconds()<=0) {
			throw new IllegalStateException("EXECUTION_ROUTE_MODEL_FIELD_REQUIRED:modelTimeout");
		}
		return chatCompletionWithClient(context,networkContext,modelContext.baseUrl(),apiKey,
			modelContext.modelId(),systemPrompt,userPrompt,modelContext.temperature(),
			modelContext.maxTokens(),Duration.ofSeconds(modelContext.requestTimeoutSeconds()));
	}
	private String chatCompletionWithClient(RequestContext context, NetworkExecutionContext nc, String baseUrl,String apiKey,String model,String systemPrompt,String userPrompt){
		return chatCompletionWithClient(context,nc,baseUrl,apiKey,model,systemPrompt,userPrompt,0.0,null,TIMEOUT);
	}
	private String chatCompletionWithClient(RequestContext context, NetworkExecutionContext nc,
			String baseUrl,String apiKey,String model,String systemPrompt,String userPrompt,
			Double temperature,Integer maxTokens,Duration timeout){
		if(baseUrl==null||baseUrl.isBlank()) throw new IllegalStateException("EXECUTION_ROUTE_MODEL_FIELD_REQUIRED:baseUrl");
		URI target=URI.create(baseUrl.endsWith("/")?baseUrl+"chat/completions":baseUrl+"/chat/completions");
		HttpClientObservation observation=null;
		Integer status=null;
		String providerRequestId=null;
		try {
			Map<String,Object> payload=new java.util.LinkedHashMap<>();
			payload.put("model",model);
			payload.put("messages",java.util.List.of(Map.of("role","system","content",systemPrompt),Map.of("role","user","content",userPrompt)));
			if(temperature!=null)payload.put("temperature",temperature);
			if(maxTokens!=null)payload.put("max_tokens",maxTokens);
			payload.put("response_format",Map.of("type","json_object"));
			String body=mapper.writeValueAsString(payload);
			HttpRequest req=HttpRequest.newBuilder(target).timeout(timeout).header("Content-Type","application/json").header("Authorization","Bearer "+apiKey).POST(HttpRequest.BodyPublishers.ofString(body)).build();
			observation=httpClientFactory.observation(target,nc,timeout);
			log("STARTED",context,model,target,apiKey,observation,null,null,null);
			HttpResponse<String> response=observation.client().send(req,HttpResponse.BodyHandlers.ofString());
			status=response.statusCode();providerRequestId=requestId(response);
			if(response.statusCode()<200||response.statusCode()>=300) throw providerFailure(response,providerRequestId);
			Map<?,?> json=mapper.readValue(response.body(),Map.class); java.util.List<?> choices=(java.util.List<?>)json.get("choices");
			if(choices==null||choices.isEmpty()) throw new IllegalStateException("AI provider returned no choices");
			Map<?,?> message=(Map<?,?>)((Map<?,?>)choices.get(0)).get("message"); Object content=message==null?null:message.get("content");
			if(content==null) throw new IllegalStateException("AI provider returned empty content");
			log("FINISHED",context,model,target,apiKey,observation,status,providerRequestId,null);
			return String.valueOf(content);
		} catch (ProviderHttpException e){log("FINISHED",context,model,target,apiKey,observation,status,providerRequestId,e.getClass().getName());throw e;} catch(Exception e){log("FINISHED",context,model,target,apiKey,observation,status,providerRequestId,e.getClass().getName());throw new IllegalStateException("AI provider request failed",e);}
	}

	private ProviderHttpException providerFailure(HttpResponse<String> response,
			String providerRequestId) {
		Map<?, ?> error = errorObject(response.body());
		String providerErrorCode = safeEvidence(value(error, "code"));
		String providerErrorType = safeEvidence(value(error, "type"));
		String responseSummary = error.isEmpty()
			? "Non-JSON provider error response"
			: safeEvidence(value(error, "message"));
		String challengeHeader = response.statusCode() == 407
			? "Proxy-Authenticate" : "WWW-Authenticate";
		String challenge = safeEvidence(response.headers().firstValue(challengeHeader).orElse(null));
		return new ProviderHttpException(response.statusCode(), normalizedErrorCode(
			response.statusCode(), providerErrorCode, providerErrorType), providerRequestId,
			challenge, providerErrorCode, providerErrorType, responseSummary);
	}

	private Map<?, ?> errorObject(String responseBody) {
		if (responseBody == null || responseBody.isBlank()) return Map.of();
		try {
			Map<?, ?> root = mapper.readValue(responseBody, Map.class);
			Object nested = root.get("error");
			return nested instanceof Map<?, ?> error ? error : root;
		}
		catch (Exception ignored) {
			// Raw non-JSON response bodies are never retained in exceptions or logs.
			return Map.of();
		}
	}

	private String value(Map<?, ?> source, String key) {
		Object value = source.get(key);
		return value == null ? null : String.valueOf(value);
	}

	private String normalizedErrorCode(int status, String providerErrorCode,
			String providerErrorType) {
		if (status == 401) return "PROVIDER_AUTHENTICATION_FAILED";
		if (status == 407) return "PROXY_AUTHENTICATION_FAILED";
		if (status == 429) return "RATE_LIMITED";
		if (status >= 500) return "TEMPORARY_PROVIDER_FAILURE";
		if (status == 403) {
			return explicitInvalidCredential(providerErrorCode, providerErrorType)
				? "PROVIDER_AUTHENTICATION_FAILED" : "PROVIDER_ACCESS_DENIED";
		}
		return "PROVIDER_HTTP_ERROR";
	}

	private boolean explicitInvalidCredential(String... values) {
		for (String value : values) {
			if (value == null) continue;
			String normalized = value.toLowerCase(java.util.Locale.ROOT)
				.replace('-', '_').replace(' ', '_');
			if (normalized.contains("invalid_api_key")
					|| normalized.contains("revoked_api_key")
					|| normalized.contains("invalid_credential")
					|| normalized.contains("revoked_credential")
					|| normalized.contains("invalid_token")
					|| normalized.contains("revoked_token")) return true;
		}
		return false;
	}

	private String safeEvidence(String value) {
		if (value == null || value.isBlank()) return null;
		String safe = redactor.redact(value)
			.replaceAll("(?i)(proxy-authorization|authorization)\\s*[:=]\\s*[^\\s,;}]+",
				"$1=[REDACTED]")
			.replaceAll("(?i)bearer\\s+(?![A-Za-z][A-Za-z0-9_-]*=)[A-Za-z0-9._~+/-]+",
				"Bearer [REDACTED]");
		return safe.length() <= 240 ? safe : safe.substring(0, 240) + "…";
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
