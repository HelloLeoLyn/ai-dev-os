package com.aidevos.orchestrator.validationplan;
import com.aidevos.orchestrator.network.NetworkExecutionContext;
import com.aidevos.orchestrator.modelregistry.ModelExecutionContext;

/**
 * AI Provider Chat 调用边界（OpenAI 兼容 chat/completions）。
 * 独立小接口，便于测试注入 fake；不建立新 LLM framework。
 */
public interface AiProviderClient {

	record RequestContext(String providerId, String credentialSource, String taskId,
			String jobId, String planRunId, String stepId, String attemptId) {
		public static RequestContext empty() {
			return new RequestContext(null, null, null, null, null, null, null);
		}
	}

	/**
	 * 调用 provider chat completions，返回 assistant content。
	 *
	 * @param baseUrl   provider base url（如 https://api.deepseek.com）
	 * @param apiKey    credential 值（环境变量解析后）
	 * @param model     resolved model id
	 * @param systemPrompt 系统提示（结构化输出约束）
	 * @param userPrompt    压缩后的验证输入
	 * @throws RuntimeException 任何 provider/timeout/rate limit/401 失败（调用方 fallback）
	 */
	String chatCompletion(String baseUrl, String apiKey, String model,
			String systemPrompt, String userPrompt);

	default String chatCompletion(RequestContext requestContext, String baseUrl, String apiKey,
			String model, String systemPrompt, String userPrompt) {
		return chatCompletion(baseUrl, apiKey, model, systemPrompt, userPrompt);
	}
	default String chatCompletion(RequestContext requestContext, NetworkExecutionContext networkContext, String baseUrl, String apiKey, String model, String systemPrompt, String userPrompt) { throw new IllegalStateException("NETWORK_EXECUTION_CONTEXT_REQUIRED"); }
	default String chatCompletion(RequestContext requestContext, NetworkExecutionContext networkContext,
			ModelExecutionContext modelContext, String apiKey, String systemPrompt,
			String userPrompt) {
		if (modelContext == null) throw new IllegalStateException("MODEL_EXECUTION_CONTEXT_REQUIRED");
		return chatCompletion(requestContext, modelContext.baseUrl(), apiKey,
			modelContext.modelId(), systemPrompt, userPrompt);
	}
}
