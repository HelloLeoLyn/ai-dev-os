package com.aidevos.orchestrator.executor.codex;

import java.util.ArrayList;
import java.util.List;

import com.aidevos.orchestrator.execution.ExecutionContext;
import org.springframework.stereotype.Component;

/**
 * Builds the codex CLI command line for a coding execution:
 * codex --ask-for-approval &lt;policy&gt; --model &lt;model&gt; [-c provider config] exec
 * --cd &lt;workspace&gt; --sandbox &lt;sandbox&gt; --json
 * --output-schema &lt;schema&gt; &lt;prompt&gt;. All codex invocations go
 * through this builder so the CLI contract stays in one place.
 *
 * The resolved model/provider come from the trusted ModelResolver and are
 * passed through execution context parameters; the builder never hardcodes a
 * model and never omits --model, so the CLI can never silently fall back to
 * its default OpenAI provider.
 */
@Component
public class CodexCommandBuilder {

	private final CodexProperties codexProperties;
	private final CoderPromptBuilder promptBuilder;
	private final CodexOutputSchemaProvider schemaProvider;
	private final CodexModelCatalogProvider catalogProvider;

	/**
	 * Compatibility constructor for tests that do not exercise custom provider
	 * base URLs. When a provider base URL is configured and the catalog
	 * provider is missing the builder fails closed instead of letting codex
	 * fall back to remote models discovery.
	 */
	public CodexCommandBuilder(CodexProperties codexProperties, CoderPromptBuilder promptBuilder,
			CodexOutputSchemaProvider schemaProvider) {
		this(codexProperties, promptBuilder, schemaProvider, null);
	}

	@org.springframework.beans.factory.annotation.Autowired
	public CodexCommandBuilder(CodexProperties codexProperties, CoderPromptBuilder promptBuilder,
			CodexOutputSchemaProvider schemaProvider, CodexModelCatalogProvider catalogProvider) {
		this.codexProperties = codexProperties;
		this.promptBuilder = promptBuilder;
		this.schemaProvider = schemaProvider;
		this.catalogProvider = catalogProvider;
	}

	public List<String> build(ExecutionContext context, String workspacePath, CodexSandbox sandbox) {
		return build(context, workspacePath, sandbox, null);
	}

	public List<String> build(ExecutionContext context, String workspacePath, CodexSandbox sandbox,
			ApprovedExecutionHandoff handoff) {
		List<String> command = new ArrayList<>(List.of(codexProperties.getExecutable(),
			"--ask-for-approval", codexProperties.getApprovalPolicy().cliValue()));
		command.add("--model");
		command.add(resolvedModel(context));
		addProviderOverrides(context, command);
		command.addAll(List.of("exec", "--cd", workspacePath, "--sandbox", sandbox.cliValue(),
			"--json", "--output-schema", outputSchemaPath(context)));
		command.add(handoff == null ? promptBuilder.build(context) : promptBuilder.build(context, handoff));
		return List.copyOf(command);
	}

	/**
	 * STRUCTURED-CODE-CHANGE-EXECUTOR-V1：输出 Schema 选择。
	 * proposal 模式（outputSchema=code-change-proposal）→ CodeChangeProposal Schema；
	 * project-analysis → analysis Schema；其余 → 默认 result Schema。
	 */
	private String outputSchemaPath(ExecutionContext context) {
		if ("code-change-proposal".equals(contextString(context, "outputSchema"))) {
			return schemaProvider.proposalPath();
		}
		return projectAnalysis(context) ? schemaProvider.path(true) : schemaProvider.path();
	}

	private void addProviderOverrides(ExecutionContext context, List<String> command) {
		String providerId = contextString(context, "modelProvider");
		String baseUrl = contextString(context, "providerBaseUrl");
		if (baseUrl == null) {
			return;
		}
		if (providerId == null) {
			throw new IllegalStateException("Provider base URL is set but provider id is missing");
		}
		command.add("-c");
		command.add("model_provider=\"" + providerId + "\"");
		command.add("-c");
		command.add("model_providers." + providerId + ".base_url=\"" + baseUrl + "\"");
		String credentialRef = contextString(context, "credentialRef");
		if (credentialRef != null) {
			command.add("-c");
			command.add("model_providers." + providerId + ".env_key=\"" + credentialRef + "\"");
		}
		// CODEX-PROVIDER-MODEL-DISCOVERY-COMPAT-FIX-V1：codex 0.145.0 启动时会向
		// {base_url}/models 刷新可用模型列表；DeepSeek 返回 OpenAI 兼容的
		// {"object":"list","data":[...]}，而 codex 期望 {"models":[...]} →
		// missing field 'models' → 启动失败。系统已显式配置 model（--model），
		// 远程 discovery 无必要：注入 model_catalog_json 指向本地静态模型目录
		// （StaticModelsManager），codex 完全跳过远程 /models 请求。
		if (catalogProvider == null) {
			throw new IllegalStateException(
				"Model catalog provider is required when a provider base URL is configured");
		}
		String catalogPath = catalogProvider.catalogPath(resolvedModel(context));
		command.add("-c");
		command.add("model_catalog_json=\"" + catalogPath + "\"");
	}

	private String resolvedModel(ExecutionContext context) {
		String model = contextString(context, "model");
		if (model == null) {
			throw new IllegalStateException(
				"Resolved model is missing; model resolution must fail closed before the CLI runs");
		}
		return model;
	}

	private boolean projectAnalysis(ExecutionContext context) {
		return "project-analysis".equals(contextString(context, "taskType"));
	}

	private String contextString(ExecutionContext context, String key) {
		Object value = context.getParameters().get(key);
		return value instanceof String string && !string.isBlank() ? string : null;
	}
}
