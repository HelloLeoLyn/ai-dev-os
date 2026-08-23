package com.aidevos.orchestrator.executor.codex;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.aidevos.orchestrator.modelregistry.ModelResolutionException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Generates the codex {@code model_catalog_json} static model directory that
 * lets the codex CLI resolve the configured model without contacting the
 * provider's remote {@code /models} endpoint.
 *
 * <p>codex 0.145.0 refreshes its available-model list on startup by calling
 * {@code {base_url}/models}. DeepSeek answers with the OpenAI-compatible
 * envelope {@code {"object":"list","data":[...]}} while codex's
 * {@code ModelsResponse} expects {@code {"models":[...]}} - the mismatch fails
 * codex startup with {@code missing field 'models'}. Because the configured
 * model is already explicit (resolved by ModelResolver and passed as
 * {@code --model}), the remote discovery is unnecessary; pointing codex at a
 * local static catalog (StaticModelsManager) bypasses it entirely.
 *
 * <p>Fail-closed: a blank model id fails with {@code CONFIGURED_MODEL_UNAVAILABLE}
 * and a catalog write failure fails with {@code PROVIDER_MODEL_DISCOVERY_FAILED}.
 */
@Component
public class CodexModelCatalogProvider {

	private final ObjectMapper objectMapper = new ObjectMapper();
	private final Path catalogDirectory;
	private final Map<String, Path> catalogCache = new ConcurrentHashMap<>();

	public CodexModelCatalogProvider() {
		this(Path.of(System.getProperty("java.io.tmpdir")));
	}

	CodexModelCatalogProvider(Path catalogDirectory) {
		this.catalogDirectory = catalogDirectory;
	}

	/**
	 * Returns the absolute path of a static codex model catalog containing the
	 * given model. The catalog is written once per model id and cached; the
	 * payload uses the codex ModelInfo field set with safe generic defaults
	 * (validated end-to-end against codex 0.145.0).
	 */
	public String catalogPath(String modelId) {
		if (modelId == null || modelId.isBlank()) {
			throw new ModelResolutionException(
				ModelResolutionException.Code.CONFIGURED_MODEL_UNAVAILABLE,
				"Configured model id is blank; cannot build codex model catalog");
		}
		return catalogCache.computeIfAbsent(modelId, this::writeCatalog).toString();
	}

	private Path writeCatalog(String modelId) {
		try {
			Path path = catalogDirectory.resolve("ai-dev-os-codex-model-catalog-" + modelId + ".json");
			Files.writeString(path, buildCatalog(modelId), StandardCharsets.UTF_8);
			return path;
		}
		catch (IOException exception) {
			throw new ModelResolutionException(
				ModelResolutionException.Code.PROVIDER_MODEL_DISCOVERY_FAILED,
				"Failed to write codex model catalog for model " + modelId + ": "
					+ exception.getMessage());
		}
	}

	private String buildCatalog(String modelId) {
		Map<String, Object> model = new LinkedHashMap<>();
		model.put("slug", modelId);
		model.put("display_name", modelId);
		model.put("description", "Configured model for AI Dev OS");
		model.put("default_reasoning_level", "low");
		model.put("supported_reasoning_levels", List.of(
			Map.of("effort", "low", "description", "Fast responses with lighter reasoning"),
			Map.of("effort", "medium", "description", "Balanced reasoning for everyday tasks"),
			Map.of("effort", "high", "description", "Greater reasoning depth for complex problems")));
		model.put("shell_type", "shell_command");
		model.put("visibility", "list");
		model.put("supported_in_api", true);
		model.put("priority", 1);
		model.put("base_instructions",
			"You are Codex, an AI assistant that helps with software engineering tasks.");
		model.put("support_verbosity", true);
		model.put("default_reasoning_summary", "none");
		model.put("default_verbosity", "low");
		model.put("model_messages", Map.of(
			"instructions_template", "You are Codex.",
			"instructions_variables", Map.of(),
			"approvals", Map.of(),
			"auto_review", Map.of(),
			"permissions", Map.of()));
		model.put("include_skills_usage_instructions", false);
		model.put("apply_patch_tool_type", "freeform");
		model.put("web_search_tool_type", "text_and_image");
		model.put("truncation_policy", Map.of("mode", "tokens", "limit", 10000));
		model.put("supports_parallel_tool_calls", true);
		model.put("supports_image_detail_original", true);
		model.put("context_window", 128000);
		model.put("max_context_window", 128000);
		model.put("comp_hash", "3000");
		model.put("effective_context_window_percent", 95);
		model.put("experimental_supported_tools", List.of());
		model.put("input_modalities", List.of("text"));
		model.put("supports_search_tool", true);
		model.put("use_responses_lite", true);
		model.put("tool_mode", "code_mode_only");
		model.put("multi_agent_version", "v2");
		Map<String, Object> catalog = new LinkedHashMap<>();
		catalog.put("models", List.of(model));
		try {
			return objectMapper.writeValueAsString(catalog);
		}
		catch (Exception exception) {
			throw new ModelResolutionException(
				ModelResolutionException.Code.PROVIDER_MODEL_DISCOVERY_FAILED,
				"Failed to serialize codex model catalog for model " + modelId + ": "
					+ exception.getMessage());
		}
	}
}
