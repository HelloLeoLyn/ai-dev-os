package com.aidevos.orchestrator.executor.structured;

import java.util.Map;

import com.aidevos.orchestrator.execution.CodeChangeProposalParser;
import com.aidevos.orchestrator.execution.ExecutionArtifact;
import com.aidevos.orchestrator.execution.ExecutionContext;
import com.aidevos.orchestrator.execution.ExecutionResult;
import com.aidevos.orchestrator.executor.AgentExecutor;
import com.aidevos.orchestrator.executor.codex.CodexOutputSchemaProvider;
import com.aidevos.orchestrator.modelregistry.ModelResolutionException;
import com.aidevos.orchestrator.modelregistry.ModelResolver;
import com.aidevos.orchestrator.modelregistry.ResolvedModel;
import com.aidevos.orchestrator.validationplan.AiProviderClient;
import com.aidevos.orchestrator.validationplan.ProviderHttpException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * STRUCTURED-PROPOSAL-NO-TOOLS-EXECUTOR-V1：无工具结构化生成执行器。
 *
 * 背景：proposal 模式（outputSchema=code-change-proposal）此前经过
 * CodexExecutor → Codex CLI Agent → Provider。Codex CLI 注入编程工具语境
 * （exec/apply_patch/read_file 工具定义），DeepSeek 因此输出
 * &lt;tool_calls&gt; / functions.exec 伪工具文本而非 CodeChangeProposal JSON，
 * 最终 fail-closed 为 INVALID_CODE_CHANGE_PROPOSAL。
 *
 * 本执行器不走 Codex CLI / CodexCommandBuilder / codex exec，直接通过
 * AiProviderClient（OpenAI 兼容 chat/completions）以纯 system/user messages
 * + CodeChangeProposal JSON Schema 约束调用 Provider：
 *
 *   请求 = system(user messages) + CodeChangeProposal Schema + model/provider 参数
 *   禁止 = tools / function_call / tool_choice / exec|apply_patch|read_file 定义 / Codex Agent 提示
 *
 * 响应一律经 CodeChangeProposalParser 校验：
 *   合法 → code-change-proposal artifact（canonical JSON，patch.apply 契约不变）
 *   非法 → INVALID_CODE_CHANGE_PROPOSAL（fail-closed，不解析/不执行伪工具文本）
 *   Provider 不可用 → 明确失败（STRUCTURED_GENERATION_FAILED），绝不回退 Codex CLI。
 *
 * 保留：ModelResolver 模型解析、model evidence、ExecutionRecord、timeout
 * （AiProviderClient 60s）、audit（上层）、budget（RecoveryCoordinator 层）、
 * 敏感信息脱敏（上层）。本执行器不修改文件，不做 git snapshot。
 */
@Component
public class StructuredGenerationExecutor implements AgentExecutor {

	private static final String EXECUTOR_TYPE = "structured-generation";

	private final ModelResolver modelResolver;
	private final AiProviderClient providerClient;
	private final CodexOutputSchemaProvider schemaProvider;
	private final ObjectMapper mapper;

	public StructuredGenerationExecutor(ModelResolver modelResolver,
			AiProviderClient providerClient, CodexOutputSchemaProvider schemaProvider,
			ObjectMapper mapper) {
		this.modelResolver = modelResolver;
		this.providerClient = providerClient;
		this.schemaProvider = schemaProvider;
		this.mapper = mapper;
	}

	@Override
	public String getType() {
		return EXECUTOR_TYPE;
	}

	@Override
	public ExecutionResult execute(ExecutionContext context) {
		ResolvedModel resolved;
		String credential;
		try {
			resolved = resolveModel(context);
			credential = credentialValue(resolved.credentialRef());
		}
		catch (RuntimeException exception) {
			// 模型解析 / 凭据缺失：明确失败，绝不回退 Codex CLI。
			return failure("Structured generation failed: " + exception.getMessage(),
				"STRUCTURED_GENERATION_FAILED", null);
		}
		String schema = schemaProvider.proposalSchemaText();
		String systemPrompt = buildSystemPrompt(schema);
		String userPrompt = buildUserPrompt(context);

		String content;
		try {
			content = providerClient.chatCompletion(requestContext(context, resolved),
				resolved.baseUrl(), credential,
				resolved.resolvedModelId(), systemPrompt, userPrompt);
		}
		catch (ProviderHttpException exception) {
			return failure("Structured generation failed: " + exception.getMessage(),
				exception.getNormalizedErrorCode(), resolved);
		}
		catch (RuntimeException exception) {
			// Provider 不可用 / timeout / 4xx：明确失败，绝不回退 Codex CLI。
			return failure("Structured generation failed: " + exception.getMessage(),
				"STRUCTURED_GENERATION_FAILED", resolved);
		}

		CodeChangeProposalParser.ParseResult parsed = CodeChangeProposalParser.parse(content);
		ExecutionResult result = new ExecutionResult();
		if (!parsed.ok()) {
			// fail-closed：伪工具文本 / 非法 JSON 一律拒绝，不尝试执行文本、不猜测修改。
			result.setSuccess(false);
			result.setMessage("Invalid code change proposal: " + parsed.error());
			result.getMetadata().put("errorCode", "INVALID_CODE_CHANGE_PROPOSAL");
			result.getMetadata().put("errorMessage", result.getMessage());
		}
		else {
			result.setSuccess(true);
			result.setMessage("Task executed successfully");
			result.setOutput(parsed.proposal().summary());
			ExecutionArtifact proposal = new ExecutionArtifact();
			proposal.setType("code-change-proposal");
			proposal.setName("code-change-proposal.json");
			proposal.setMediaType("application/json");
			proposal.setContent(parsed.canonicalJson());
			result.getArtifacts().add(proposal);
		}
		applyModelEvidence(result, resolved);
		return result;
	}

	private AiProviderClient.RequestContext requestContext(ExecutionContext context,
			ResolvedModel resolved) {
		return new AiProviderClient.RequestContext(resolved.providerId(),
			"ENVIRONMENT:" + resolved.credentialRef(), context.getTaskId(), context.getJobId(),
			contextString(context, "planRunId"), contextString(context, "stepId"),
			contextString(context, "attemptId"));
	}

	private String contextString(ExecutionContext context, String key) {
		Object value = context.getMetadata().get(key);
		if (value == null) {
			value = context.getParameters().get(key);
		}
		return value == null ? null : String.valueOf(value);
	}

	private ExecutionResult failure(String message, String errorCode, ResolvedModel resolved) {
		ExecutionResult result = new ExecutionResult();
		result.setSuccess(false);
		result.setMessage(message);
		result.getMetadata().put("errorCode", errorCode);
		result.getMetadata().put("errorMessage", message);
		applyModelEvidence(result, resolved);
		return result;
	}

	/** 模型解析复用 ModelResolver（provider/baseUrl/credentialRef/model）。 */
	private ResolvedModel resolveModel(ExecutionContext context) {
		if (modelResolver == null) {
			throw new IllegalStateException(
				"Model resolver is not configured; model resolution must fail closed");
		}
		String requestedModelId = parameterString(context, "requestedModelId");
		String agentDefaultModelId = parameterString(context, "agentDefaultModelId");
		try {
			// 注意：不调用 requireExecutor —— ModelDefinition.executorType 是 "codex"
			// （Provider/凭据解析路径），本执行器只是用同一 provider/baseUrl/model 走
			// HTTP chat/completions，不依赖 codex CLI，不存在 executor 不匹配。
			return modelResolver.resolve(requestedModelId, agentDefaultModelId);
		}
		catch (ModelResolutionException exception) {
			throw new ModelResolutionException(exception.code(),
				"Model resolution failed: " + exception.getMessage());
		}
	}

	private String credentialValue(String credentialRef) {
		if (credentialRef == null || credentialRef.isBlank()) {
			throw new IllegalStateException("AI provider credential reference is missing");
		}
		String value = lookupEnv(credentialRef);
		if (value == null || value.isBlank()) {
			throw new IllegalStateException("AI provider credential not set: " + credentialRef
				+ " (structured generation must fail closed instead of falling back to Codex CLI)");
		}
		return value;
	}

	/** 环境变量读取 hook（测试可覆盖注入受控值）。 */
	protected String lookupEnv(String name) {
		return System.getenv(name);
	}

	/**
	 * System prompt：无工具、纯 JSON 输出，内嵌 CodeChangeProposal JSON Schema
	 * （与 Codex CLI --output-schema 同一份定义）。
	 */
	private String buildSystemPrompt(String schema) {
		return """
			You are a code-change planner. You have NO tools: no exec, no apply_patch, no read_file,
			no shell, no Codex CLI. You cannot modify any files.
			Analyze the task and return ONLY a single JSON object matching this exact JSON Schema:

			%s

			Rules:
			- Respond with the JSON object only. No markdown fences, no <tool_calls>, no function
			  calls, no commentary, no keys outside the schema.
			- "changes" must be a non-empty array; every item must satisfy the schema exactly.
			- replace_text: oldText must be copied verbatim from the provided inputs and match the
			  current file content exactly and uniquely.
			- create_file: oldText must be an empty string and the target file must not exist yet.
			- path is workspace-relative; never absolute, never '..'.
			- Never emit shell commands, pseudo tool calls, or any keys outside the schema.
			""".formatted(schema);
	}

	private String buildUserPrompt(ExecutionContext context) {
		String task = context.getInput() == null || context.getInput().isBlank()
			? context.getDescription() : context.getInput();
		Object inputs = context.getParameters().get("inputs");
		String inputsJson = "{}";
		if (inputs != null) {
			try {
				inputsJson = mapper.writeValueAsString(inputs);
			}
			catch (Exception exception) {
				inputsJson = String.valueOf(inputs);
			}
		}
		return "Task: " + (task == null ? "" : task)
			+ "\nExplicit inputs from approved predecessor artifacts: " + inputsJson;
	}

	private String parameterString(ExecutionContext context, String key) {
		Object value = context.getParameters().get(key);
		return value == null ? null : String.valueOf(value);
	}

	private void applyModelEvidence(ExecutionResult result, ResolvedModel resolved) {
		if (resolved == null) {
			return;
		}
		result.getMetadata().put("requestedModelId", resolved.requestedModelId());
		result.getMetadata().put("resolvedModelId", resolved.resolvedModelId());
		result.getMetadata().put("modelProvider", resolved.providerId());
		result.getMetadata().put("modelExecutor", resolved.executorType());
	}
}
