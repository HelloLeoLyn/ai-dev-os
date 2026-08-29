package com.aidevos.orchestrator.executor.structured;

import java.util.List;
import java.util.Map;

import com.aidevos.orchestrator.execution.CodeChangeProposalParser;
import com.aidevos.orchestrator.execution.ExecutionArtifact;
import com.aidevos.orchestrator.execution.ExecutionContext;
import com.aidevos.orchestrator.execution.ExecutionResult;
import com.aidevos.orchestrator.executor.codex.CodexOutputSchemaProvider;
import com.aidevos.orchestrator.modelregistry.ModelResolver;
import com.aidevos.orchestrator.modelregistry.ResolvedModel;
import com.aidevos.orchestrator.modelregistry.ModelExecutionContext;
import com.aidevos.orchestrator.validationplan.AiProviderClient;
import com.aidevos.orchestrator.validationplan.ProviderHttpException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * STRUCTURED-PROPOSAL-NO-TOOLS-EXECUTOR-V1：无工具结构化生成执行器测试。
 *
 * 覆盖：合法 proposal → artifact；伪工具文本 → INVALID_CODE_CHANGE_PROPOSAL；
 * Provider 不可用 → 明确失败不回退 Codex；请求只含 system/user + schema + model 参数。
 */
class StructuredGenerationExecutorTest {

	@Test
	void routeSnapshotOverridesTaskRequestedModelAndMissingSnapshotFailsBeforeProvider() {
		when(schemaProvider.proposalSchemaText()).thenReturn(PROPOSAL_SCHEMA);
		org.mockito.Mockito.doReturn(VALID_PROPOSAL).when(providerClient).chatCompletion(org.mockito.ArgumentMatchers.any(AiProviderClient.RequestContext.class),
			org.mockito.ArgumentMatchers.any(com.aidevos.orchestrator.network.NetworkExecutionContext.class),
			org.mockito.ArgumentMatchers.any(ModelExecutionContext.class),
			org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
			org.mockito.ArgumentMatchers.anyString());
		ExecutionContext routed = context();
		routed.getParameters().put("requestedModelId", "task-model-must-be-ignored");
		ExecutionResult success = executor().execute(routed);
		assertTrue(success.isSuccess());
		assertEquals("deepseek-v4-flash", success.getMetadata().get("requestedModelId"));
		assertEquals("deepseek-v4-flash", success.getMetadata().get("resolvedModelId"));
		verifyNoInteractions(modelResolver);

		ExecutionContext invalid = new ExecutionContext();
		invalid.setInput("must fail closed");
		invalid.setRouteSnapshot(Map.of("providerId", "deepseek", "executorType", "codex"));
		ExecutionResult failure = executor().execute(invalid);
		assertFalse(failure.isSuccess());
		assertTrue(failure.getMessage().contains("MODEL_EXECUTION_CONTEXT_REQUIRED"));
		verify(providerClient, org.mockito.Mockito.times(1)).chatCompletion(
			org.mockito.ArgumentMatchers.any(AiProviderClient.RequestContext.class),
			org.mockito.ArgumentMatchers.any(com.aidevos.orchestrator.network.NetworkExecutionContext.class),
			org.mockito.ArgumentMatchers.any(ModelExecutionContext.class), org.mockito.ArgumentMatchers.anyString(),
			org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());
	}

	private static final ResolvedModel RESOLVED = new ResolvedModel("AUTO",
		"deepseek-v4-flash", "deepseek", "codex", "https://api.deepseek.com",
		"DEEPSEEK_API_KEY");

	private static final String PROPOSAL_SCHEMA = """
		{
		  "type": "object",
		  "additionalProperties": false,
		  "required": ["summary", "changes"],
		  "properties": {
		    "summary": {"type": "string"},
		    "changes": {
		      "type": "array",
		      "minItems": 1,
		      "items": {
		        "type": "object",
		        "additionalProperties": false,
		        "required": ["operation", "path", "oldText", "newText"],
		        "properties": {
		          "operation": {"type": "string", "enum": ["replace_text", "create_file"]},
		          "path": {"type": "string"},
		          "oldText": {"type": "string"},
		          "newText": {"type": "string"}
		        }
		      }
		    }
		  }
		}
		""";

	private static final String VALID_PROPOSAL = """
		{"summary":"fix greeting", "changes":[{"operation":"replace_text","path":"src/a.txt","oldText":"hello","newText":"hi"}]}
		""";

	private final ModelResolver modelResolver = mock(ModelResolver.class);
	private final AiProviderClient providerClient = mock(AiProviderClient.class,
		org.mockito.Mockito.CALLS_REAL_METHODS);
	private final CodexOutputSchemaProvider schemaProvider = mock(CodexOutputSchemaProvider.class);
	private final ObjectMapper mapper = new ObjectMapper();

	private StructuredGenerationExecutor executor() {
		when(schemaProvider.proposalSchemaText()).thenReturn(PROPOSAL_SCHEMA);
		return new StructuredGenerationExecutor(modelResolver, providerClient,
			schemaProvider, mapper) {
			@Override
			protected String lookupEnv(String name) {
				return "secret-key";
			}
		};
	}

	private ExecutionContext context() {
		ExecutionContext context = new ExecutionContext();
		context.setInput("Fix the greeting");
		context.setDescription("Fix the greeting");
		context.getParameters().put("inputs", Map.of("files", List.of("src/a.txt")));
		context.setTaskId("task-1");
		context.setJobId("job-1");
		context.getMetadata().put("planRunId", "run-1");
		context.getMetadata().put("stepId", "step-1");
		context.getMetadata().put("attemptId", "attempt-1");
		context.setRouteSnapshot(routeSnapshot());
		context.setModelExecutionContext(ModelExecutionContext.fromSnapshot(context.getRouteSnapshot()));
		return context;
	}

	private Map<String,Object> routeSnapshot() {
		return Map.ofEntries(Map.entry("modelId", "deepseek-v4-flash"),
			Map.entry("providerId", "deepseek"), Map.entry("executorType", "codex"),
			Map.entry("baseUrl", "https://api.deepseek.com"),
			Map.entry("credentialRef", "DEEPSEEK_API_KEY"), Map.entry("temperature", 0.2),
			Map.entry("maxTokens", 2048), Map.entry("networkProfileId", "direct"),
			Map.entry("networkProfileVersion", 1), Map.entry("networkMode", "DIRECT"),
			Map.entry("noProxy", "localhost,127.0.0.1,::1"));
	}

	@Test
	void validProposalProducesCodeChangeProposalArtifact() {
		when(providerClient.chatCompletion(org.mockito.ArgumentMatchers.eq("https://api.deepseek.com"),
			org.mockito.ArgumentMatchers.eq("secret-key"),
			org.mockito.ArgumentMatchers.eq("deepseek-v4-flash"),
			org.mockito.ArgumentMatchers.anyString(),
			org.mockito.ArgumentMatchers.anyString())).thenReturn(VALID_PROPOSAL);

		ExecutionResult result = executor().execute(context());

		assertTrue(result.isSuccess());
		assertEquals("fix greeting", result.getOutput());
		ExecutionArtifact proposal = result.getArtifacts().stream()
			.filter(artifact -> "code-change-proposal".equals(artifact.getType()))
			.findFirst().orElse(null);
		assertNotNull(proposal, "合法 proposal 必须产出 code-change-proposal artifact");
		assertEquals("code-change-proposal.json", proposal.getName());
		assertEquals("application/json", proposal.getMediaType());
		// artifact 内容必须是 canonical JSON，且能再次通过 Parser 校验（patch.apply 契约不变）
		CodeChangeProposalParser.ParseResult reparsed =
			CodeChangeProposalParser.parse(proposal.getContent());
		assertTrue(reparsed.ok(), "artifact 内容必须保持 CodeChangeProposal 契约");
		assertEquals("deepseek-v4-flash", result.getMetadata().get("resolvedModelId"));
		assertEquals("deepseek", result.getMetadata().get("modelProvider"));
	}

	@Test
	void toolCallsWrappedOutputFailsClosedWithInvalidCodeChangeProposal() {
		String toolCallsText = """
			<tool_calls>
			<invoke name="exec">
			<parameter name="cmd">sed -i 's/hello/hi/' src/a.txt</parameter>
			</invoke>
			</tool_calls>
			""";
		when(providerClient.chatCompletion(org.mockito.ArgumentMatchers.anyString(),
			org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
			org.mockito.ArgumentMatchers.anyString(),
			org.mockito.ArgumentMatchers.anyString())).thenReturn(toolCallsText);

		ExecutionResult result = executor().execute(context());

		assertFalse(result.isSuccess());
		assertEquals("INVALID_CODE_CHANGE_PROPOSAL",
			result.getMetadata().get("errorCode"));
		assertTrue(result.getMessage().startsWith("Invalid code change proposal:"));
		assertTrue(result.getArtifacts().stream()
			.noneMatch(artifact -> "code-change-proposal".equals(artifact.getType())),
			"伪工具文本绝不产出 proposal artifact，不解析、不执行、不猜测修改");
	}

	@Test
	void providerUnavailableFailsWithoutFallingBackToCodex() {
		when(providerClient.chatCompletion(org.mockito.ArgumentMatchers.anyString(),
			org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
			org.mockito.ArgumentMatchers.anyString(),
			org.mockito.ArgumentMatchers.anyString()))
			.thenThrow(new IllegalStateException("HTTP 503 from provider"));

		ExecutionResult result = executor().execute(context());

		assertFalse(result.isSuccess());
		assertEquals("STRUCTURED_GENERATION_FAILED",
			result.getMetadata().get("errorCode"));
		assertTrue(result.getMessage().contains("HTTP 503"),
			"Provider 失败必须透传可诊断信息");
		assertTrue(result.getArtifacts().isEmpty(),
			"Provider 不可用时不产出任何 artifact，绝不回退 Codex CLI");
	}

	@Test
	void typedProviderHttpFailureUsesNormalizedExecutionErrorCode() {
		when(providerClient.chatCompletion(org.mockito.ArgumentMatchers.anyString(),
			org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
			org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString()))
			.thenThrow(new ProviderHttpException(403, "PROVIDER_ACCESS_DENIED", "req-1",
				null, "model_access_denied", "permission_error", "access denied"));

		ExecutionResult result = executor().execute(context());

		assertFalse(result.isSuccess());
		assertEquals("PROVIDER_ACCESS_DENIED", result.getMetadata().get("errorCode"));
		assertTrue(result.getMessage().contains("HTTP 403"));
		assertTrue(result.getArtifacts().isEmpty());
	}

	@Test
	void typedRateLimitKeepsExistingRetryableErrorCode() {
		when(providerClient.chatCompletion(org.mockito.ArgumentMatchers.anyString(),
			org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
			org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString()))
			.thenThrow(new ProviderHttpException(429, "RATE_LIMITED", "req-2", null,
				"rate_limit", "rate_limit_error", "slow down"));

		ExecutionResult result = executor().execute(context());

		assertFalse(result.isSuccess());
		assertEquals("RATE_LIMITED", result.getMetadata().get("errorCode"));
	}

	@Test
	void connectTimeoutFailureDoesNotLeakCredentialsOrConnectionString() {
		when(providerClient.chatCompletion(org.mockito.ArgumentMatchers.anyString(),
			org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
			org.mockito.ArgumentMatchers.anyString(),
			org.mockito.ArgumentMatchers.anyString()))
			.thenThrow(new IllegalStateException(
				"AI provider call failed: HTTP connect timed out"));

		ExecutionResult result = executor().execute(context());

		assertFalse(result.isSuccess());
		assertEquals("STRUCTURED_GENERATION_FAILED",
			result.getMetadata().get("errorCode"));
		String message = result.getMessage();
		// STRUCTURED-GENERATION-HTTP-PROXY-V1：不打印 API Key、代理凭据或完整连接串
		assertFalse(message.contains("secret-key"), "错误消息不得泄露 API Key");
		assertFalse(message.contains("api.deepseek.com"), "错误消息不得泄露完整连接串");
		assertFalse(message.contains("DEEPSEEK_API_KEY"), "错误消息不得泄露凭据引用名");
		assertTrue(message.contains("connect timed out"), "connect timeout 必须可诊断");
	}

	@Test
	void credentialMissingFailsClosed() {
		StructuredGenerationExecutor executor = new StructuredGenerationExecutor(
			modelResolver, providerClient, schemaProvider, mapper) {
			@Override
			protected String lookupEnv(String name) {
				return null;
			}
		};
		when(modelResolver.resolve(null, null)).thenReturn(RESOLVED);
		when(schemaProvider.proposalSchemaText()).thenReturn(PROPOSAL_SCHEMA);

		ExecutionResult result = executor.execute(context());

		assertFalse(result.isSuccess());
		assertEquals("STRUCTURED_GENERATION_FAILED",
			result.getMetadata().get("errorCode"));
		assertTrue(result.getMessage().contains("credential"),
			"凭据缺失必须明确失败（fail-closed），不得回退 Codex CLI");
	}

	@Test
	void requestContainsOnlySystemUserMessagesAndSchemaNoTools() {
		CapturingClient capturing = new CapturingClient(VALID_PROPOSAL);
		when(modelResolver.resolve(null, null)).thenReturn(RESOLVED);
		when(schemaProvider.proposalSchemaText()).thenReturn(PROPOSAL_SCHEMA);
		StructuredGenerationExecutor executor = new StructuredGenerationExecutor(
			modelResolver, capturing, schemaProvider, mapper) {
			@Override
			protected String lookupEnv(String name) {
				return "secret-key";
			}
		};

		executor.execute(context());

		// 请求参数集合 = model/provider 参数 + system/user messages，无任何 tools 通道
		assertEquals(5, capturing.call.size());
		assertEquals("https://api.deepseek.com", capturing.call.get(0));
		assertEquals("secret-key", capturing.call.get(1));
		assertEquals("deepseek-v4-flash", capturing.call.get(2));
		String system = capturing.call.get(3);
		String user = capturing.call.get(4);
		// system prompt 内嵌 CodeChangeProposal JSON Schema
		assertTrue(system.contains("\"changes\""), "system prompt 必须包含 proposal schema");
		assertTrue(system.contains("replace_text"));
		assertTrue(system.contains("oldText"));
		// 无工具语境：无 function definitions / tool_choice / 伪调用结构；
		// system 中 "no exec, no apply_patch, no read_file" 是禁令声明（告知模型无工具），
		// 不是工具定义。
		assertFalse(system.contains("function_call"));
		assertFalse(system.contains("tool_choice"));
		assertFalse(system.contains("\"functions\""));
		assertTrue(system.contains("no <tool_calls>"), "system 必须显式禁止伪工具调用");
		assertTrue(system.contains("NO tools"));
		assertTrue(system.contains("no apply_patch"));
		// user prompt 携带任务与 inputs，无工具指令
		assertTrue(user.contains("Fix the greeting"));
		assertTrue(user.contains("src/a.txt"));
		assertFalse(user.contains("apply_patch"));
		assertEquals("deepseek", capturing.context.providerId());
		assertEquals("ENVIRONMENT:DEEPSEEK_API_KEY", capturing.context.credentialSource());
		assertEquals("task-1", capturing.context.taskId());
		assertEquals("job-1", capturing.context.jobId());
		assertEquals("run-1", capturing.context.planRunId());
		assertEquals("step-1", capturing.context.stepId());
		assertEquals("attempt-1", capturing.context.attemptId());
	}

	@Test
	void invalidJsonProposalFailsClosed() {
		when(providerClient.chatCompletion(org.mockito.ArgumentMatchers.anyString(),
			org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
			org.mockito.ArgumentMatchers.anyString(),
			org.mockito.ArgumentMatchers.anyString())).thenReturn("not json at all");

		ExecutionResult result = executor().execute(context());

		assertFalse(result.isSuccess());
		assertEquals("INVALID_CODE_CHANGE_PROPOSAL",
			result.getMetadata().get("errorCode"));
	}

	/** 捕获真实 Provider 请求参数的 fake AiProviderClient。 */
	private static final class CapturingClient implements AiProviderClient {
		private final String response;
		private final List<String> call = new java.util.ArrayList<>();
		private RequestContext context;

		private CapturingClient(String response) {
			this.response = response;
		}

		@Override
		public String chatCompletion(String baseUrl, String apiKey, String model,
				String systemPrompt, String userPrompt) {
			call.add(baseUrl);
			call.add(apiKey);
			call.add(model);
			call.add(systemPrompt);
			call.add(userPrompt);
			return response;
		}

		@Override
		public String chatCompletion(RequestContext context, String baseUrl, String apiKey,
				String model, String systemPrompt, String userPrompt) {
			this.context = context;
			return chatCompletion(baseUrl, apiKey, model, systemPrompt, userPrompt);
		}
	}
}
