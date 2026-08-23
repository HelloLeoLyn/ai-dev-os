package com.aidevos.orchestrator.modelregistry;

import java.util.ArrayList;
import java.util.List;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Provider compatibility boundary for model-list responses. Normalizes the two
 * envelope schemas providers actually return into a single
 * {@code List<ModelDescriptor>}:
 * <ul>
 * <li>codex-style {@code {"models":[{"slug": ...}, ...]}}</li>
 * <li>OpenAI-compatible {@code {"object":"list","data":[{"id": ...}, ...]}}</li>
 * </ul>
 * The outer schema difference is absorbed here; executors and agents never see
 * {@code models} vs {@code data}. Every failure mode is fail-closed with a
 * stable code: malformed/unsupported payloads fail with
 * {@code PROVIDER_MODEL_SCHEMA_UNSUPPORTED}, an empty model list fails with
 * {@code PROVIDER_MODEL_DISCOVERY_FAILED}.
 */
public class ProviderModelsParser {

	private final ObjectMapper objectMapper;

	public ProviderModelsParser(ObjectMapper objectMapper) {
		this.objectMapper = objectMapper;
	}

	public record ModelDescriptor(String id, String displayName) {
	}

	/**
	 * Parses a provider /models response body into normalized model
	 * descriptors. Throws {@link ModelResolutionException} fail-closed on
	 * malformed JSON, unsupported schema or an empty model list.
	 */
	public List<ModelDescriptor> parse(String responseBody) {
		if (responseBody == null || responseBody.isBlank()) {
			throw new ModelResolutionException(
				ModelResolutionException.Code.PROVIDER_MODEL_DISCOVERY_FAILED,
				"Provider models response body is empty");
		}
		final JsonNode root;
		try {
			root = objectMapper.readTree(responseBody);
		}
		catch (Exception exception) {
			throw new ModelResolutionException(
				ModelResolutionException.Code.PROVIDER_MODEL_SCHEMA_UNSUPPORTED,
				"Provider models response is not valid JSON: " + exception.getMessage());
		}
		if (root == null || !root.isObject()) {
			throw new ModelResolutionException(
				ModelResolutionException.Code.PROVIDER_MODEL_SCHEMA_UNSUPPORTED,
				"Provider models response is not a JSON object");
		}
		JsonNode models = root.get("models");
		if (models != null && models.isArray()) {
			return collect(models, "slug");
		}
		JsonNode data = root.get("data");
		if (data != null && data.isArray()) {
			return collect(data, "id");
		}
		throw new ModelResolutionException(
			ModelResolutionException.Code.PROVIDER_MODEL_SCHEMA_UNSUPPORTED,
			"Provider models response schema is unsupported; expected {\"models\":[...]} "
				+ "or {\"object\":\"list\",\"data\":[...]}");
	}

	private List<ModelDescriptor> collect(JsonNode array, String idField) {
		List<ModelDescriptor> descriptors = new ArrayList<>();
		for (JsonNode node : array) {
			String id = node.path(idField).asText(null);
			if (id == null || id.isBlank()) {
				continue;
			}
			String displayName = node.path("display_name").asText(null);
			descriptors.add(new ModelDescriptor(id,
				displayName == null || displayName.isBlank() ? id : displayName));
		}
		if (descriptors.isEmpty()) {
			throw new ModelResolutionException(
				ModelResolutionException.Code.PROVIDER_MODEL_DISCOVERY_FAILED,
				"Provider models response contains no models");
		}
		return List.copyOf(descriptors);
	}
}
