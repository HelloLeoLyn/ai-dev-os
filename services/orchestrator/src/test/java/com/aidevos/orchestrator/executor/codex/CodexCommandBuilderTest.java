package com.aidevos.orchestrator.executor.codex;

import java.time.Duration;
import java.util.List;

import com.aidevos.orchestrator.execution.ExecutionContext;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CodexCommandBuilderTest {

	@Test
	void shouldBuildCodexExecCommandWithDefaults() {
		CodexProperties properties = properties("codex", CodexApprovalPolicy.NEVER);
		CodexCommandBuilder builder = new CodexCommandBuilder(properties,
			prompt("Implement a new feature"), schemaProvider("/tmp/schema.json"));

		ExecutionContext context = new ExecutionContext();
		context.setDescription("Implement a new feature");
		context.getParameters().put("model", "gpt-5.4");
		List<String> command = builder.build(context, "/workspace/project", CodexSandbox.WORKSPACE_WRITE);

		assertEquals(List.of("codex", "--ask-for-approval", "never", "--model", "gpt-5.4",
			"exec", "--cd", "/workspace/project", "--sandbox", "workspace-write", "--json",
			"--output-schema", "/tmp/schema.json", "Implement a new feature"), command);
	}

	@Test
	void shouldRouteDeepSeekThroughProviderOverrides() {
		CodexProperties properties = properties("codex", CodexApprovalPolicy.NEVER);
		CodexModelCatalogProvider catalogProvider = mock(CodexModelCatalogProvider.class);
		when(catalogProvider.catalogPath("deepseek-v4-flash")).thenReturn("/tmp/ai-dev-os-model-catalog.json");
		CodexCommandBuilder builder = new CodexCommandBuilder(properties,
			prompt("Implement a new feature"), schemaProvider("/tmp/schema.json"), catalogProvider);

		ExecutionContext context = new ExecutionContext();
		context.setDescription("Implement a new feature");
		context.getParameters().put("model", "deepseek-v4-flash");
		context.getParameters().put("modelProvider", "deepseek");
		context.getParameters().put("providerBaseUrl", "https://api.deepseek.com");
		context.getParameters().put("credentialRef", "OPENAI_API_KEY");
		List<String> command = builder.build(context, "/workspace/project", CodexSandbox.WORKSPACE_WRITE);

		assertEquals(List.of("codex", "--ask-for-approval", "never", "--model", "deepseek-v4-flash",
			"-c", "model_provider=\"deepseek\"",
			"-c", "model_providers.deepseek.base_url=\"https://api.deepseek.com\"",
			"-c", "model_providers.deepseek.env_key=\"OPENAI_API_KEY\"",
			"-c", "model_catalog_json=\"/tmp/ai-dev-os-model-catalog.json\"",
			"exec", "--cd", "/workspace/project", "--sandbox", "workspace-write", "--json",
			"--output-schema", "/tmp/schema.json", "Implement a new feature"), command);
	}

	@Test
	void failsClosedWhenProviderBaseUrlConfiguredWithoutCatalogProvider() {
		CodexProperties properties = properties("codex", CodexApprovalPolicy.NEVER);
		CodexCommandBuilder builder = new CodexCommandBuilder(properties,
			prompt("Implement a new feature"), schemaProvider("/tmp/schema.json"));

		ExecutionContext context = new ExecutionContext();
		context.setDescription("Implement a new feature");
		context.getParameters().put("model", "deepseek-v4-flash");
		context.getParameters().put("modelProvider", "deepseek");
		context.getParameters().put("providerBaseUrl", "https://api.deepseek.com");
		IllegalStateException exception = org.junit.jupiter.api.Assertions.assertThrows(
			IllegalStateException.class,
			() -> builder.build(context, "/workspace/project", CodexSandbox.WORKSPACE_WRITE));
		org.junit.jupiter.api.Assertions.assertTrue(
			exception.getMessage().contains("Model catalog provider is required"));
	}

	@Test
	void coderAndAnalystUseSameProviderTransportConfiguration() {
		CodexProperties properties = properties("codex", CodexApprovalPolicy.NEVER);
		CodexModelCatalogProvider catalogProvider = mock(CodexModelCatalogProvider.class);
		when(catalogProvider.catalogPath("deepseek-v4-flash")).thenReturn("/tmp/ai-dev-os-model-catalog.json");
		CodexCommandBuilder builder = new CodexCommandBuilder(properties,
			prompt("Implement a new feature"), schemaProvider("/tmp/schema.json"), catalogProvider);

		ExecutionContext context = new ExecutionContext();
		context.setDescription("Implement a new feature");
		context.getParameters().put("model", "deepseek-v4-flash");
		context.getParameters().put("modelProvider", "deepseek");
		context.getParameters().put("providerBaseUrl", "https://api.deepseek.com");
		context.getParameters().put("credentialRef", "OPENAI_API_KEY");

		List<String> coderCommand = builder.build(context, "/workspace/project", CodexSandbox.WORKSPACE_WRITE);
		List<String> analystCommand = builder.build(context, "/workspace/project", CodexSandbox.READ_ONLY);

		// Provider/model transport 配置完全一致（coder 与 analyst 只应在 sandbox 上不同）
		List<String> coderTransport = coderCommand.subList(0, coderCommand.indexOf("exec"));
		List<String> analystTransport = analystCommand.subList(0, analystCommand.indexOf("exec"));
		assertEquals(coderTransport, analystTransport);
		assertEquals("workspace-write", coderCommand.get(coderCommand.indexOf("--sandbox") + 1));
		assertEquals("read-only", analystCommand.get(analystCommand.indexOf("--sandbox") + 1));
	}

	@Test
	void failsClosedWhenResolvedModelIsMissing() {
		CodexProperties properties = properties("codex", CodexApprovalPolicy.NEVER);
		CodexCommandBuilder builder = new CodexCommandBuilder(properties,
			prompt("Implement a new feature"), schemaProvider("/tmp/schema.json"));

		ExecutionContext context = new ExecutionContext();
		context.setDescription("Implement a new feature");
		IllegalStateException exception = org.junit.jupiter.api.Assertions.assertThrows(
			IllegalStateException.class,
			() -> builder.build(context, "/workspace/project", CodexSandbox.WORKSPACE_WRITE));
		org.junit.jupiter.api.Assertions.assertTrue(exception.getMessage().contains("Resolved model is missing"));
	}

	@Test
	void shouldHonourModelAndSandboxConfiguration() {
		CodexProperties properties = properties("/opt/codex/bin/codex", CodexApprovalPolicy.ON_REQUEST);
		CodexCommandBuilder builder = new CodexCommandBuilder(properties,
			prompt("Refactor the login module"), schemaProvider("/tmp/schema.json"));

		ExecutionContext context = new ExecutionContext();
		context.setDescription("Refactor the login module");
		context.getParameters().put("model", "gpt-5.4");
		List<String> command = builder.build(context, "/tmp/repo", CodexSandbox.READ_ONLY);

		assertEquals("/opt/codex/bin/codex", command.getFirst());
		assertTrue(command.contains("--model"));
		assertTrue(command.contains("gpt-5.4"));
		assertTrue(command.contains("--cd"));
		assertTrue(command.contains("/tmp/repo"));
		assertTrue(command.contains("--sandbox"));
		assertTrue(command.contains("read-only"));
		assertEquals("Refactor the login module", command.getLast());
	}

	@Test
	void shouldUseProjectAnalysisOutputSchemaForProjectAnalysisTasks() {
		CodexProperties properties = properties("codex", CodexApprovalPolicy.NEVER);
		CodexCommandBuilder builder = new CodexCommandBuilder(properties,
			prompt("Analyze the project"), schemaProvider("/tmp/schema.json", "/tmp/analysis-schema.json"));

		ExecutionContext context = new ExecutionContext();
		context.setDescription("Analyze the project");
		context.getParameters().put("model", "gpt-5.4");
		context.getParameters().put("taskType", "project-analysis");
		List<String> command = builder.build(context, "/workspace/project", CodexSandbox.READ_ONLY);

		assertEquals("/tmp/analysis-schema.json", command.get(command.indexOf("--output-schema") + 1));
	}

	@Test
	void analystProjectAnalysisCommandUsesAnalysisSchemaAndReadOnlySandbox() {
		// CODEX-ANALYSIS-SCHEMA-COMPAT-FIX-V1：analyst（README_ONLY + project-analysis）
		// 必须使用 analysis schema（显式展开版），且 sandbox 保持 read-only。
		CodexProperties properties = properties("codex", CodexApprovalPolicy.NEVER);
		CodexModelCatalogProvider catalogProvider = mock(CodexModelCatalogProvider.class);
		when(catalogProvider.catalogPath("deepseek-v4-flash")).thenReturn("/tmp/ai-dev-os-model-catalog.json");
		CodexCommandBuilder builder = new CodexCommandBuilder(properties,
			prompt("Analyze the project"), schemaProvider("/tmp/schema.json", "/tmp/analysis-schema.json"),
			catalogProvider);

		ExecutionContext context = new ExecutionContext();
		context.setDescription("Analyze the project");
		context.getParameters().put("model", "deepseek-v4-flash");
		context.getParameters().put("taskType", "project-analysis");
		context.getParameters().put("modelProvider", "deepseek");
		context.getParameters().put("providerBaseUrl", "https://api.deepseek.com");
		context.getParameters().put("credentialRef", "OPENAI_API_KEY");
		List<String> command = builder.build(context, "/workspace/project", CodexSandbox.READ_ONLY);

		assertEquals("/tmp/analysis-schema.json", command.get(command.indexOf("--output-schema") + 1));
		assertEquals("read-only", command.get(command.indexOf("--sandbox") + 1));
		assertTrue(command.contains("-c"));
		assertTrue(command.contains("model_catalog_json=\"/tmp/ai-dev-os-model-catalog.json\""));
	}

	@Test
	void projectAnalysisPromptDefinesSafeEvidenceReferences() {
		CodexCommandBuilder builder=new CodexCommandBuilder(properties("codex",CodexApprovalPolicy.NEVER),
			new CoderPromptBuilder(),schemaProvider("/tmp/schema.json","/tmp/analysis-schema.json"));
		ExecutionContext context=new ExecutionContext(); context.setDescription("Analyze safely");
		context.getParameters().put("model","gpt-5.4");
		context.getParameters().put("taskType","project-analysis");
		String prompt=builder.build(context,"/workspace/project",CodexSandbox.READ_ONLY).getLast();
		assertTrue(prompt.contains("use only SOURCE_FILE or ARTIFACT"));
		assertTrue(prompt.contains("git diff --check")); assertTrue(prompt.contains("codex-events.jsonl"));
		assertTrue(prompt.contains("empty evidenceRefs array is valid"));
	}

	@Test
	void shouldUseProposalOutputSchemaForProposalModeSteps() {
		// STRUCTURED-CODE-CHANGE-EXECUTOR-V1：outputSchema=code-change-proposal → proposal schema。
		CodexProperties properties = properties("codex", CodexApprovalPolicy.NEVER);
		CodexCommandBuilder builder = new CodexCommandBuilder(properties,
			prompt("Produce a proposal"), schemaProvider("/tmp/schema.json", "/tmp/analysis-schema.json"));

		ExecutionContext context = new ExecutionContext();
		context.setDescription("Produce a proposal");
		context.getParameters().put("model", "gpt-5.4");
		context.getParameters().put("outputSchema", "code-change-proposal");
		List<String> command = builder.build(context, "/workspace/project", CodexSandbox.READ_ONLY);

		assertEquals("/tmp/proposal-schema.json",
			command.get(command.indexOf("--output-schema") + 1));
	}

	private CodexProperties properties(String executable, CodexApprovalPolicy policy) {
		CodexProperties properties = new CodexProperties();
		properties.setExecutable(executable);
		properties.setApprovalPolicy(policy);
		properties.setTimeout(Duration.ofMinutes(1));
		return properties;
	}

	private CoderPromptBuilder prompt(String prompt) {
		CoderPromptBuilder promptBuilder = mock(CoderPromptBuilder.class);
		when(promptBuilder.build(any())).thenReturn(prompt);
		return promptBuilder;
	}

	private CodexOutputSchemaProvider schemaProvider(String path) {
		return schemaProvider(path, "/tmp/analysis-schema.json");
	}

	private CodexOutputSchemaProvider schemaProvider(String path, String analysisPath) {
		CodexOutputSchemaProvider provider = mock(CodexOutputSchemaProvider.class);
		when(provider.path()).thenReturn(path);
		when(provider.path(true)).thenReturn(analysisPath);
		when(provider.proposalPath()).thenReturn("/tmp/proposal-schema.json");
		return provider;
	}
}
