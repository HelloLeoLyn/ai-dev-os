package com.aidevos.orchestrator.modelregistry;

import java.util.Map;

/** Immutable model/provider decision frozen with an Execution Route attempt. */
public record ModelExecutionContext(String modelId, String providerId, String baseUrl,
		String credentialRef, String executorType, Double temperature, Integer maxTokens,
		Integer requestTimeoutSeconds, Integer maxRetries) {

	public static ModelExecutionContext fromSnapshot(Map<String, Object> snapshot) {
		if (snapshot == null || snapshot.isEmpty()) {
			throw new IllegalStateException("EXECUTION_ROUTE_SNAPSHOT_REQUIRED");
		}
		String modelId = required(snapshot, "modelId");
		String providerId = required(snapshot, "providerId");
		String executorType = required(snapshot, "executorType");
		return new ModelExecutionContext(modelId, providerId, optional(snapshot, "baseUrl"),
			optional(snapshot, "credentialRef"), executorType, decimal(snapshot, "temperature"),
			integer(snapshot, "maxTokens"), integer(snapshot, "modelTimeout"),
			integer(snapshot, "maxRetries"));
	}

	public ResolvedModel asResolvedModel() {
		return new ResolvedModel(modelId, modelId, providerId, executorType, baseUrl,
			credentialRef);
	}

	private static String required(Map<String, Object> snapshot, String key) {
		String value = optional(snapshot, key);
		if (value == null) throw new IllegalStateException("EXECUTION_ROUTE_MODEL_FIELD_REQUIRED:" + key);
		return value;
	}

	private static String optional(Map<String, Object> snapshot, String key) {
		Object value = snapshot.get(key);
		if (value == null || String.valueOf(value).isBlank()) return null;
		return String.valueOf(value);
	}

	private static Integer integer(Map<String, Object> snapshot, String key) {
		Object value = snapshot.get(key);
		return value == null ? null : Integer.valueOf(String.valueOf(value));
	}

	private static Double decimal(Map<String, Object> snapshot, String key) {
		Object value = snapshot.get(key);
		return value == null ? null : Double.valueOf(String.valueOf(value));
	}
}
