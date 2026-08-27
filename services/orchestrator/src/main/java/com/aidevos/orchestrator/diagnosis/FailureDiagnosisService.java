package com.aidevos.orchestrator.diagnosis;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import com.aidevos.orchestrator.delivery.DeliveryPipeline;
import com.aidevos.orchestrator.delivery.DeliveryStage;
import com.aidevos.orchestrator.delivery.DeliveryStatus;
import com.aidevos.orchestrator.execution.ExecutionReport;
import com.aidevos.orchestrator.execution.query.ExecutionRecordDetail;
import com.aidevos.orchestrator.taskcenter.TaskStatus;
import com.aidevos.orchestrator.validation.security.SecurityRedactor;
import org.springframework.stereotype.Service;

/**
 * V1 Deterministic Failure Diagnosis Engine。
 *
 * 确定性规则优先，不调用 LLM；无法确定时给 UNKNOWN（仍带 stage + 原始 errorCode + 关键 evidence）。
 * 正常人工 Gate（WAITING_APPROVAL 等）不产生 diagnosis。
 * FAILURE-DIAGNOSTICS-V1：诊断出口统一脱敏（密钥/Token/连接串）；unknown 时 rootCause 透传真实错误。
 */
@Service
public class FailureDiagnosisService {

	private static final int MAX_EVIDENCE = 12;
	private static final int MAX_ROOT_CAUSE_CHARS = 2000;
	private static final SecurityRedactor REDACTOR = new SecurityRedactor();
	/** FAILURE-DIAGNOSTICS-V1：URL 连接串凭据（postgres://user:pass@host 等）脱敏。 */
	private static final java.util.regex.Pattern URL_CREDENTIAL = java.util.regex.Pattern
		.compile("([a-zA-Z][a-zA-Z0-9+.-]*://)([^:/@\\s]+):([^@\\s/]+)@");

	private final FailureEvidenceCollector collector;
	private volatile KnownFailureService knownFailures;

	public FailureDiagnosisService(FailureEvidenceCollector collector) {
		this.collector = collector;
	}

	@org.springframework.beans.factory.annotation.Autowired(required = false)
	public void setKnownFailureService(KnownFailureService knownFailures) {
		this.knownFailures = knownFailures;
	}

	public FailureDiagnosis diagnose(String taskId) {
		if (taskId == null || taskId.isBlank()) {
			return null;
		}
		return finalize(collector.collect(taskId));
	}

	public FailureDiagnosis diagnose(TaskFailureEvidence evidence) {
		if (evidence == null) {
			return null;
		}
		return finalize(evidence);
	}

	private FailureDiagnosis finalize(TaskFailureEvidence evidence) {
		FailureDiagnosis base = diagnoseInternal(evidence);
		if (base == null) {
			return null;
		}
		// FAILURE-DIAGNOSTICS-V1：回填原始异常类型（来自失败 ExecutionRecord 的 report）。
		base = withExceptionType(base, evidence);
		FailureDiagnosis merged = mergeTimelineEvidence(base, evidence.timelineEvidence());
		return recordKnownFailure(merged);
	}

	/** 从失败执行的 ExecutionReport 取 exceptionType 回填到诊断。 */
	private FailureDiagnosis withExceptionType(FailureDiagnosis diagnosis,
			TaskFailureEvidence evidence) {
		if (evidence == null || evidence.failedExecution() == null) {
			return diagnosis;
		}
		ExecutionReport report = evidence.failedExecution().report();
		if (report == null || report.getExceptionType() == null
				|| report.getExceptionType().isBlank()) {
			return diagnosis;
		}
		return diagnosis.withExceptionType(report.getExceptionType());
	}

	/** 阶段 F：合并 Timeline 关键失败事件（去重、有限数量），不塞整份 timeline。 */
	private FailureDiagnosis mergeTimelineEvidence(FailureDiagnosis diagnosis,
			java.util.List<String> timelineEvidence) {
		if (timelineEvidence == null || timelineEvidence.isEmpty()) {
			return diagnosis;
		}
		java.util.List<String> merged = new java.util.ArrayList<>(diagnosis.evidence());
		for (String item : timelineEvidence) {
			if (merged.size() >= MAX_EVIDENCE) {
				break;
			}
			if (!merged.contains(item)) {
				merged.add(item);
			}
		}
		return new FailureDiagnosis(diagnosis.taskId(), diagnosis.source(), diagnosis.stage(),
			diagnosis.failedStepId(), diagnosis.errorCode(), diagnosis.exceptionType(),
			diagnosis.code(), diagnosis.category(), diagnosis.summary(), diagnosis.rootCause(),
			merged, diagnosis.recommendedAction(), diagnosis.retryable(), diagnosis.fingerprint(),
			diagnosis.diagnosedAt(), diagnosis.knownFailure(), diagnosis.occurrenceCount(),
			diagnosis.firstSeenAt(), diagnosis.lastSeenAt());
	}

	/** 阶段 D/E：记录 Known Failure（幂等计数）并回填 known 信息。 */
	private FailureDiagnosis recordKnownFailure(FailureDiagnosis diagnosis) {
		if (knownFailures == null || diagnosis.taskId() == null) {
			return diagnosis;
		}
		KnownFailureService.KnownFailureRecorded recorded =
			knownFailures.record(diagnosis, diagnosis.taskId());
		return diagnosis.withKnownFailure(recorded.failure(), recorded.knownFailure());
	}

	private FailureDiagnosis diagnoseInternal(TaskFailureEvidence evidence) {
		// 阶段 H：正常人工 Gate / 等待审批 → 不是失败，不伪造 diagnosis
		if (isWaitingApproval(evidence)) {
			return null;
		}
		// DeliveryPipeline FAILED：最具体，优先（必须指出具体 stage + failureReason）
		if (evidence.pipeline() != null && evidence.pipeline().getStatus() == DeliveryStatus.FAILED) {
			FailureDiagnosis delivery = diagnoseDelivery(evidence);
			if (delivery != null) {
				return delivery;
			}
		}
		if (evidence.failedExecution() != null) {
			FailureDiagnosis execution = diagnoseExecution(evidence);
			if (execution != null) {
				return execution;
			}
		}
		if (evidence.task() != null && evidence.task().getStatus() == TaskStatus.FAILED) {
			return unknown(evidence);
		}
		return null; // no active failure
	}

	// ==================== 阶段 H：正常 Gate 不误报 ====================

	private boolean isWaitingApproval(TaskFailureEvidence evidence) {
		return evidence.pipeline() != null
			&& evidence.pipeline().getStatus() == DeliveryStatus.WAITING_APPROVAL;
	}

	// ==================== Delivery 规则 ====================

	private FailureDiagnosis diagnoseDelivery(TaskFailureEvidence evidence) {
		DeliveryPipeline pipeline = evidence.pipeline();
		String failureReason = pipeline.getFailureReason() == null ? "" : pipeline.getFailureReason();
		String stage = deliveryStageLabel(pipeline.getCurrentStage());
		List<String> evidenceItems = new ArrayList<>();
		evidenceItems.add("stage=" + stage);
		evidenceItems.add("failureReason=" + FailureEvidenceCollector.snippet(failureReason));
		if (pipeline.getFailureClass() != null) {
			evidenceItems.add("failureClass=" + pipeline.getFailureClass());
		}

		// 规则 4：PullRequest not found → PERSISTED_REFERENCE_NOT_RESOLVABLE（重启悬空引用）
		if (containsAny(failureReason, "PullRequest not found", "pull request not found")) {
			return build(evidence.task() == null ? null : evidence.task().getTaskId(),
				"DELIVERY", "CI", null, "CI_CHECK_FAILED", "PERSISTED_REFERENCE_NOT_RESOLVABLE",
				FailureCategory.DELIVERY,
				"CI check failed: a persisted delivery reference cannot be resolved",
				"DeliveryPipeline 引用的实体（如 PullRequest）在重启后无法解析，通常因为该实体未被持久化或已被清除。",
				evidenceItems, RecommendedAction.RETRY, true,
				fingerprint("DELIVERY", "PERSISTED_REFERENCE_NOT_RESOLVABLE",
					"persisted reference not resolvable", "ci-check"));
		}
		// 规则 7：Validation failed → VALIDATION_FAILED
		if (containsAny(failureReason, "Validation failed", "validation failed")) {
			return build(evidence.task() == null ? null : evidence.task().getTaskId(),
				"VALIDATION", "Validation", null, "VALIDATION_FAILED", "VALIDATION_FAILED",
				FailureCategory.VALIDATION,
				"Delivery validation failed",
				"Validation 未通过（代码/环境/测试原因），Delivery 停在 VALIDATING 后失败。",
				evidenceItems, RecommendedAction.RETRY, true,
				fingerprint("VALIDATION", "VALIDATION_FAILED", "validation failed", "delivery-validation"));
		}
		// 规则 9（PUSH-EVIDENCE-CLOSEOUT）：Push 超时 → PUSH_TIMEOUT。仅 timeout
		// evidence 命中；ssh 认证失败 / remote reject 等其他 push 失败不归 transient，
		// 走下方通用 DELIVERY_STAGE_FAILED。category 保持 DELIVERY（既有 RecoveryPolicy
		// 已把 DELIVERY → RETRY_DELIVERY 有限自动重试），不改 Recovery budget。
		if (containsAny(failureReason, "Remote push failed", "git push failed")
				&& containsAny(failureReason, "timed out", "Command timed out after")) {
			evidenceItems.add("timeoutEvidence=command timeout (PT60S)");
			return build(evidence.task() == null ? null : evidence.task().getTaskId(),
				"DELIVERY", "Push", null, "PUSH_TIMEOUT", "PUSH_TIMEOUT",
				FailureCategory.DELIVERY,
				"Git push timed out (transient delivery/network failure)",
				"git push 命令级超时被强制终止（CommandExecutor timeout），属瞬时网络/交付问题，可直接重试推送（RETRY_DELIVERY）。",
				evidenceItems, RecommendedAction.RETRY_DELIVERY, true,
				fingerprint("DELIVERY", "PUSH_TIMEOUT", "git push timed out", "delivery-push"));
		}
		// 规则 8：其他 Delivery FAILED → 具体 stage + failureReason（不显示裸 DELIVERY_FAILED）
		return build(evidence.task() == null ? null : evidence.task().getTaskId(),
			"DELIVERY", stage, null, pipeline.getFailureClass() == null
				? "DELIVERY_FAILED" : pipeline.getFailureClass().name(),
			"DELIVERY_STAGE_FAILED", FailureCategory.DELIVERY,
			"Delivery failed at " + stage,
			failureReason.isBlank() ? "Delivery stage " + stage + " failed." : failureReason,
			evidenceItems, RecommendedAction.RETRY, true,
			fingerprint("DELIVERY", "DELIVERY_STAGE_FAILED", failureReason, stage));
	}

	// ==================== Execution 规则 ====================

	private FailureDiagnosis diagnoseExecution(TaskFailureEvidence evidence) {
		ExecutionRecordDetail execution = evidence.failedExecution();
		String taskId = evidence.task() == null ? null : evidence.task().getTaskId();
		String errorCode = execution.errorCode() == null ? "" : execution.errorCode();
		String errorMessage = execution.errorMessage() == null ? "" : execution.errorMessage();
		String message = execution.message() == null ? "" : execution.message();
		String output = execution.output() == null ? "" : execution.output();
		String combined = errorCode + " " + errorMessage + " " + message + " " + output;
		String stepId = execution.stepRunId();
		List<String> evidenceItems = new ArrayList<>();
		if (execution.workspace() != null) {
			evidenceItems.add("workingDirectory=" + execution.workspace());
		}
		if (execution.exitCode() != null) {
			evidenceItems.add("exitCode=" + execution.exitCode());
		}
		if (execution.errorCode() != null) {
			evidenceItems.add("errorCode=" + execution.errorCode());
		}

		// 规则 1：Maven no-project → WRONG_WORKING_DIRECTORY
		// 仅匹配明确 project-directory failure evidence；Maven 正常 banner
		// “from pom.xml” 或 “Building … from pom.xml” 绝不命中。
		if ((containsAny(errorCode, "BUILD_FAILED", "BUILD FAILURE")
				|| containsAny(combined, "BUILD FAILURE", "build failed"))
				&& containsAny(combined.toLowerCase(), "no pom", "no pom.xml",
					"there is no pom", "does not have a pom",
					"requires a project to execute",
					"the goal you specified requires a project to execute")) {
			evidenceItems.add("pom.xml not found");
			return build(taskId, "EXECUTION", "Execution/Maven", stepId, "BUILD_FAILED",
				"WRONG_WORKING_DIRECTORY", FailureCategory.CONFIGURATION,
				"Build failed: working directory has no pom.xml",
				"Maven 在缺少 pom.xml 的目录执行（工作目录错误或未检出源码）。",
				evidenceItems, RecommendedAction.RETRY, true,
				fingerprint("CONFIGURATION", "WRONG_WORKING_DIRECTORY",
					"maven working directory without pom", "build"));
		}
		// 规则 2：MODEL_NOT_FOUND + agent default missing → AGENT_DEFAULT_MODEL_MISSING
		if (containsAny(errorCode, "MODEL_NOT_FOUND", "Model resolution failed")
				|| containsAny(combined, "No model requested and the agent has no default model")) {
			evidenceItems.add("requestedModelId=" + (execution.requestedModelId() == null
				? "" : execution.requestedModelId()));
			return build(taskId, "EXECUTION", "Model Resolution", stepId, "MODEL_NOT_FOUND",
				"AGENT_DEFAULT_MODEL_MISSING", FailureCategory.MODEL,
				"Model resolution failed: no model requested and no agent default model",
				"Agent 未配置默认模型（agents.yaml executorConfig.model 为空）且 Task 未传 requestedModelId。",
				evidenceItems, RecommendedAction.FIX_CONFIGURATION, true,
				fingerprint("MODEL", "AGENT_DEFAULT_MODEL_MISSING",
					"no model requested and no agent default", "model-resolution"));
		}
		// Provider HTTP 结构化错误码优先；字符串识别仅兼容历史 ExecutionRecord。
		if (containsAny(errorCode, "PROVIDER_ACCESS_DENIED")) {
			return build(taskId, "EXECUTION", "Code Generation", stepId, errorCode,
				"PROVIDER_ACCESS_DENIED", FailureCategory.PERMISSION,
				"AI provider access denied",
				"Provider returned HTTP 403 without explicit invalid/revoked credential evidence.",
				evidenceItems, RecommendedAction.HUMAN_INTERVENTION, false,
				fingerprint("PERMISSION", "PROVIDER_ACCESS_DENIED",
					"provider access denied", "code-generation"));
		}
		if (containsAny(errorCode, "PROXY_AUTHENTICATION_FAILED")) {
			return build(taskId, "EXECUTION", "Code Generation", stepId, errorCode,
				"PROXY_AUTHENTICATION_FAILED", FailureCategory.CONFIGURATION,
				"HTTP proxy authentication failed",
				"The configured HTTP proxy rejected or did not receive valid proxy credentials (HTTP 407).",
				evidenceItems, RecommendedAction.HUMAN_INTERVENTION, false,
				fingerprint("CONFIGURATION", "PROXY_AUTHENTICATION_FAILED",
					"proxy authentication failed", "code-generation"));
		}
		if (containsAny(errorCode, "RATE_LIMITED")) {
			return build(taskId, "EXECUTION", "Code Generation", stepId, errorCode,
				"RATE_LIMITED", FailureCategory.MODEL, "AI provider rate limited the request",
				firstNonBlank(errorMessage, "Provider returned HTTP 429."), evidenceItems,
				RecommendedAction.RETRY, true,
				fingerprint("MODEL", "RATE_LIMITED", "provider rate limited", "code-generation"));
		}
		if (containsAny(errorCode, "TEMPORARY_PROVIDER_FAILURE")) {
			return build(taskId, "EXECUTION", "Code Generation", stepId, errorCode,
				"TEMPORARY_PROVIDER_FAILURE", FailureCategory.MODEL,
				"Temporary AI provider failure",
				firstNonBlank(errorMessage, "Provider returned a temporary HTTP 5xx response."),
				evidenceItems, RecommendedAction.RETRY, true,
				fingerprint("MODEL", "TEMPORARY_PROVIDER_FAILURE",
					"temporary provider failure", "code-generation"));
		}
		if (containsAny(errorCode, "PROVIDER_AUTHENTICATION_FAILED")
				|| isProviderAuthenticationFailure(combined)) {
			List<String> authEvidence = authenticationEvidence(combined, execution);
			// STRUCTURED-GENERATION-CREDENTIAL-CLOSED-LOOP-V1：
			// 无工具结构化生成（STRUCTURED_GENERATION_FAILED）的 401/403 发生在 Code Generation 阶段；
			// 其余（Codex/executor 路径）保持 Model Resolution。凭据修正后可重试（retryable=true）。
			String authStage = containsAny(errorCode, "STRUCTURED_GENERATION_FAILED")
				? "Code Generation" : "Model Resolution";
			return build(taskId, "EXECUTION", authStage, stepId,
				firstNonBlank(errorCode, "EXECUTOR_FAILED"), "PROVIDER_AUTHENTICATION_FAILED",
				FailureCategory.CONFIGURATION,
				"AI provider authentication failed",
				"The configured AI provider credentials were rejected by the provider "
					+ "(missing/invalid credential reference or HTTP 401/403).",
				authEvidence, RecommendedAction.FIX_CONFIGURATION, true,
				fingerprint("CONFIGURATION", "PROVIDER_AUTHENTICATION_FAILED",
					"provider authentication failed", "model-resolution"));
		}
		if (isHistoricalProviderForbidden(combined)) {
			return build(taskId, "EXECUTION", "Code Generation", stepId,
				firstNonBlank(errorCode, "PROVIDER_ACCESS_DENIED"), "PROVIDER_ACCESS_DENIED",
				FailureCategory.PERMISSION, "AI provider access denied",
				"Provider returned HTTP 403 without explicit invalid/revoked credential evidence.",
				evidenceItems, RecommendedAction.HUMAN_INTERVENTION, false,
				fingerprint("PERMISSION", "PROVIDER_ACCESS_DENIED",
					"provider access denied", "code-generation"));
		}
		if (containsAny(errorCode, "AI_FINAL_ANSWER_REQUIRED")) {
			return build(taskId, "EXECUTION", "Project Analysis", stepId, errorCode,
				"AI_FINAL_ANSWER_REQUIRED", FailureCategory.MODEL,
				"AI did not return a valid final Analysis result",
				"The provider completed, but the response did not satisfy the declared Analysis Schema. "
					+ "No final artifact was persisted and automatic retry is disabled.",
				evidenceItems, RecommendedAction.HUMAN_INTERVENTION, false,
				fingerprint("EXECUTION", "AI_FINAL_ANSWER_REQUIRED",
					"analysis final answer required", "project-analysis"));
		}
		// 规则 3：MODE_CONFLICT → TASK_MODE_CONFLICT
		if (containsAny(combined, "MODE_CONFLICT")) {
			return build(taskId, "EXECUTION", "Preflight", stepId, "MODE_CONFLICT",
				"TASK_MODE_CONFLICT", FailureCategory.CONFIGURATION,
				"Task mode conflicts with the work required",
				"READ_ONLY 任务收到需要写代码的目标（CODE_GENERATION），应在进入执行前改为 READ_WRITE。",
				evidenceItems, RecommendedAction.FIX_CONFIGURATION, true,
				fingerprint("CONFIGURATION", "TASK_MODE_CONFLICT",
					"read-only task requires write", "preflight"));
		}
		// 规则 5：Bean 冲突 → SPRING_BEAN_CONFLICT
		if (containsAny(combined, "expected single matching bean but found",
				"expected single bean but found", "required a single bean")) {
			return build(taskId, "SYSTEM", "Startup", stepId, "SPRING_BEAN_CONFLICT",
				"SPRING_BEAN_CONFLICT", FailureCategory.CONFIGURATION,
				"Spring context failed: multiple beans of the same type",
				"同一接口存在多个候选 Bean（条件装配未互斥），需检查 @ConditionalOnProperty 配置。",
				evidenceItems, RecommendedAction.FIX_CONFIGURATION, true,
				fingerprint("CONFIGURATION", "SPRING_BEAN_CONFLICT",
					"expected single bean but found", "spring-context"));
		}
		// FAILURE-DIAGNOSTICS-V1 规则：模型输出的 CodeChangeProposal 无法解析（含文本伪工具调用）。
		if (containsAny(errorCode, "INVALID_CODE_CHANGE_PROPOSAL")) {
			evidenceItems.add("exceptionType=" + firstNonBlank(
				execution.report() == null ? null : execution.report().getExceptionType(), "-"));
			return build(taskId, "EXECUTION", "Code Generation", stepId, errorCode,
				"INVALID_CODE_CHANGE_PROPOSAL", FailureCategory.TOOL,
				"Model output is not a valid CodeChangeProposal",
				firstNonBlank(errorMessage,
					"模型输出的 Proposal 无法解析（JSON 语法错误 / 结构不合规 / 被文本伪工具调用包裹），详见 Root Cause 与原始输出。"),
				evidenceItems, RecommendedAction.RETRY, true,
				fingerprint("EXECUTION", "INVALID_CODE_CHANGE_PROPOSAL",
					"invalid code change proposal", "code-generation"));
		}
		// STRUCTURED-GENERATION-HTTP-PROXY-V1：无工具结构化生成失败（StructuredGenerationExecutor）。
		// connect timeout / 网络与代理类失败 → NETWORK + 检查模型网络/代理后重试；
		// 其他（Provider 4xx/5xx、空响应等）→ MODEL + RETRY。
		if (containsAny(errorCode, "STRUCTURED_GENERATION_FAILED")) {
			String sgCombined = (errorCode + " " + errorMessage).toLowerCase();
			boolean network = containsAny(sgCombined, "timeout", "timed out", "connect",
				"network", "proxy", "refused", "unreachable");
			if (network) {
				return build(taskId, "EXECUTION", "Code Generation", stepId, errorCode,
					"STRUCTURED_GENERATION_FAILED", FailureCategory.NETWORK,
					"Structured generation network failure",
					firstNonBlank(errorMessage,
						"无工具结构化生成请求网络失败（connect timeout / 代理不可达），详见 Root Cause。"),
					evidenceItems, RecommendedAction.CHECK_NETWORK_RETRY, true,
					fingerprint("EXECUTION", "STRUCTURED_GENERATION_FAILED",
						"structured generation network failure", "code-generation"));
			}
			return build(taskId, "EXECUTION", "Code Generation", stepId, errorCode,
				"STRUCTURED_GENERATION_FAILED", FailureCategory.MODEL,
				"Structured generation failed",
				firstNonBlank(errorMessage,
					"无工具结构化生成请求失败（Provider 错误 / 空响应），详见 Root Cause。"),
				evidenceItems, RecommendedAction.RETRY, true,
				fingerprint("EXECUTION", "STRUCTURED_GENERATION_FAILED",
					"structured generation failed", "code-generation"));
		}
		// FAILURE-DIAGNOSTICS-V1 规则：确定性 patch.apply 应用失败（oldText 缺失/不唯一等）。
		if (containsAny(errorCode, "PATCH_APPLY_FAILED")) {
			return build(taskId, "EXECUTION", "Patch Apply", stepId, errorCode,
				"PATCH_APPLY_FAILED", FailureCategory.TOOL,
				"Deterministic patch.apply failed",
				firstNonBlank(errorMessage,
					"Proposal 无法应用：oldText 不存在/不唯一、路径越界或文件编码问题，详见 Root Cause 与 Git diff。"),
				evidenceItems, RecommendedAction.RETRY, true,
				fingerprint("EXECUTION", "PATCH_APPLY_FAILED", "patch apply failed",
					"patch-apply"));
		}
		// FAILURE-DIAGNOSTICS-V1 规则：Workspace 准备失败（worktree 创建/校验/不可信/缺失）。
		if (containsAny(combined, "execution workspace", "git worktree", "worktree",
				"workspace required for read_write", "workspace validation failed",
				"workspace is not recoverable", "workspace path collision")) {
			return build(taskId, "EXECUTION", "Workspace Preparation", stepId,
				firstNonBlank(errorCode, "WORKSPACE_PREPARATION_FAILED"),
				"WORKSPACE_PREPARATION_FAILED", FailureCategory.TOOL,
				"Isolated workspace preparation failed",
				firstNonBlank(errorMessage,
					"ExecutionWorkspace 创建或校验失败（git worktree / trusted / 路径冲突），详见 Root Cause 与原始错误。"),
				evidenceItems, RecommendedAction.RETRY, true,
				fingerprint("EXECUTION", "WORKSPACE_PREPARATION_FAILED",
					"workspace preparation failed", "workspace"));
		}
		// 无法确定 → UNKNOWN（仍给 stage + errorCode + 关键 evidence）
		return unknown(evidence);
	}

	// ==================== UNKNOWN ====================

	private FailureDiagnosis unknown(TaskFailureEvidence evidence) {
		TaskStatus taskStatus = evidence.task() == null ? null : evidence.task().getStatus();
		ExecutionRecordDetail execution = evidence.failedExecution();
		String taskId = evidence.task() == null ? null : evidence.task().getTaskId();
		String rawCode = execution != null && execution.errorCode() != null
			? execution.errorCode() : taskStatus == null ? "UNKNOWN" : taskStatus.name();
		List<String> evidenceItems = new ArrayList<>();
		java.util.Set<String> seen = new java.util.HashSet<>();
		if (evidence.task() != null && evidence.task().getErrorMessage() != null) {
			addUnique(evidenceItems, seen, "taskError=", evidence.task().getErrorMessage());
		}
		String errorMessage = null;
		if (execution != null) {
			if (execution.errorMessage() != null) {
				addUnique(evidenceItems, seen, "errorMessage=", execution.errorMessage());
				errorMessage = execution.errorMessage();
			}
			if (execution.message() != null) {
				addUnique(evidenceItems, seen, "message=", execution.message());
			}
			if (execution.exitCode() != null) {
				evidenceItems.add("exitCode=" + execution.exitCode());
			}
			ExecutionReport report = execution.report();
			if (report != null && report.getExceptionType() != null) {
				evidenceItems.add("exceptionType=" + report.getExceptionType());
			}
		}
		// FAILURE-DIAGNOSTICS-V1：rootCause 透传真实错误（errorCode + errorMessage），不再只给模板话术。
		String rootCause;
		if (errorMessage != null && !errorMessage.isBlank()) {
			rootCause = rawCode + ": " + errorMessage;
		}
		else {
			rootCause = rawCode + ": 未捕获到错误详情（详见 evidence / execution record）";
		}
		if (rootCause.length() > MAX_ROOT_CAUSE_CHARS) {
			rootCause = rootCause.substring(0, MAX_ROOT_CAUSE_CHARS) + "…";
		}
		return build(taskId, execution == null ? "SYSTEM" : "EXECUTION",
			execution == null ? "Execution" : stageOf(execution), execution == null ? null
				: execution.stepRunId(),
			rawCode, "UNKNOWN", FailureCategory.UNKNOWN,
			"Failure detected but not yet classified",
			rootCause,
			evidenceItems, RecommendedAction.HUMAN_INTERVENTION, false,
			fingerprint("UNKNOWN", rawCode, "unclassified", "unknown"));
	}

	private String stageOf(ExecutionRecordDetail execution) {
		String type = execution.executionType() == null ? "" : execution.executionType();
		return type.isBlank() ? "Execution" : type;
	}

	// ==================== fingerprint（E） ====================

	/**
	 * 稳定 fingerprint：category + code + normalized rootCause + failedOperation。
	 * 归一化排除 taskId / UUID / 时间戳 / 绝对路径；同类错误重复出现时一致。
	 */
	public String fingerprint(String category, String code, String rootCause, String failedOperation) {
		String raw = category + "|" + code + "|" + normalize(rootCause)
			+ "|" + normalize(failedOperation);
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			byte[] hash = digest.digest(raw.getBytes(StandardCharsets.UTF_8));
			StringBuilder hex = new StringBuilder();
			for (int i = 0; i < 8; i++) {
				hex.append(String.format("%02x", hash[i]));
			}
			return hex.toString();
		}
		catch (Exception exception) {
			return Integer.toHexString(raw.hashCode());
		}
	}

	static String normalize(String value) {
		if (value == null) {
			return "";
		}
		return value
			.replaceAll("task-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", "task-<id>")
			.replaceAll("[0-9a-f]{40}", "<sha>")
			.replaceAll("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", "<uuid>")
			.replaceAll("\\d{4}-\\d{2}-\\d{2}T[\\d:.]+(Z|\\+\\d{2}:\\d{2})?", "<ts>")
			.replaceAll("/tmp/[^\\s\"']+", "/tmp/<path>")
			.replaceAll("/home/[^\\s\"']+", "/home/<path>")
			.replaceAll("\\s+", " ")
			.trim();
	}

	// ==================== 通用 Provider 认证失败（规则 9） ====================

	/**
	 * 通用认证失败匹配：HTTP 401 / Unauthorized / Authentication failed(Fails) /
	 * invalid api key / invalid token / credential。不绑定具体 provider，不按 URL 判断。
	 */
	private static boolean isProviderAuthenticationFailure(String combined) {
		if (combined == null) {
			return false;
		}
		boolean http401 = containsAny(combined, "401", "HTTP 401", "status 401");
		boolean authPhrase = containsAny(combined, "Unauthorized", "unauthorized",
			"Authentication failed", "Authentication Fails", "authentication failed",
			"invalid api key", "invalid API key", "invalid token", "invalid credential");
		return http401 || authPhrase;
	}

	private static boolean isHistoricalProviderForbidden(String combined) {
		if (combined == null) return false;
		return java.util.regex.Pattern.compile("(?i)\\b(?:HTTP(?: status)?\\s*)?403\\b|\\bForbidden\\b")
			.matcher(combined).find();
	}

	/**
	 * 认证失败 evidence 提炼：HTTP status / 认证消息 / provider endpoint / exitCode。
	 * 去重 + 关键片段，不重复展示同一原始错误。
	 */
	private List<String> authenticationEvidence(String combined, ExecutionRecordDetail execution) {
		List<String> items = new ArrayList<>();
		java.util.Set<String> seen = new java.util.HashSet<>();
		String httpStatus = extractHttpStatus(combined);
		addUnique(items, seen, null, httpStatus);
		String authMessage = extractAuthMessage(combined);
		addUnique(items, seen, null, authMessage);
		String endpoint = extractEndpoint(combined);
		if (endpoint != null) {
			String line = "Provider endpoint: " + endpoint;
			if (seen.add(line)) {
				items.add(line);
			}
		}
		if (execution.exitCode() != null) {
			items.add("exitCode=" + execution.exitCode());
		}
		return items;
	}

	private static String extractHttpStatus(String combined) {
		java.util.regex.Matcher matcher = java.util.regex.Pattern
			.compile("(?i)(HTTP status |status |HTTP )?401([^,;.\n]{0,40})")
			.matcher(combined == null ? "" : combined);
		if (matcher.find()) {
			String value = matcher.group().trim();
			return value.startsWith("HTTP") || value.startsWith("status") ? value
				: "HTTP " + value;
		}
		return null;
	}

	private static String extractAuthMessage(String combined) {
		if (combined == null) {
			return null;
		}
		java.util.regex.Matcher matcher = java.util.regex.Pattern
			.compile("(?i)(Authentication (failed|fails)|Unauthorized|invalid (api key|API key|token|credential))")
			.matcher(combined);
		if (matcher.find()) {
			return matcher.group();
		}
		return null;
	}

	private static String extractEndpoint(String combined) {
		if (combined == null) {
			return null;
		}
		java.util.regex.Matcher matcher = java.util.regex.Pattern
			.compile("https?://[^\\s\"'，,;]+|\\b(?:api|api[.-]?\\w+)[.-]?\\w+\\.[a-z]{2,}(?:/[^\\s\"'，,;]*)?")
			.matcher(combined);
		return matcher.find() ? matcher.group().replaceAll("[\"']$", "") : null;
	}

	private static String firstNonBlank(String... values) {
		for (String value : values) {
			if (value != null && !value.isBlank()) {
				return value;
			}
		}
		return "UNKNOWN";
	}

	// ==================== helpers ====================

	private FailureDiagnosis build(String taskId, String source, String stage, String failedStepId,
			String errorCode, String code, FailureCategory category, String summary,
			String rootCause, List<String> evidence, RecommendedAction recommendedAction,
			boolean retryable, String fingerprint) {
		// FAILURE-DIAGNOSTICS-V1：诊断出口统一脱敏（密钥/Token/连接串），敏感信息不泄露。
		return new FailureDiagnosis(taskId, source, stage, failedStepId, errorCode, null, code,
			category, redactText(summary), redactText(rootCause),
			redactList(evidence), recommendedAction,
			retryable, fingerprint, Instant.now(), false, 1, null, null);
	}

	private static String redactText(String value) {
		if (value == null) {
			return null;
		}
		String redacted = REDACTOR.redact(value);
		return URL_CREDENTIAL.matcher(redacted).replaceAll("$1$2:[REDACTED]@");
	}

	private static List<String> redactList(List<String> evidence) {
		if (evidence == null || evidence.isEmpty()) {
			return List.of();
		}
		return evidence.stream().map(FailureDiagnosisService::redactText).toList();
	}

	private static void addUnique(List<String> items, java.util.Set<String> seen,
			String label, String content) {
		if (content == null || content.isBlank()) {
			return;
		}
		String snippet = FailureEvidenceCollector.snippet(content);
		// 以内容为去重键：taskError/errorMessage/message 相同文本只保留一份
		if (!seen.add(snippet)) {
			return;
		}
		items.add(label == null ? snippet : label + snippet);
	}

	private static boolean containsAny(String value, String... needles) {
		if (value == null) {
			return false;
		}
		for (String needle : needles) {
			if (value.contains(needle)) {
				return true;
			}
		}
		return false;
	}

	private static String deliveryStageLabel(DeliveryStage stage) {
		if (stage == null) {
			return "DELIVERY";
		}
		return switch (stage) {
			case CHANGE_READY -> "Change";
			case VALIDATING -> "Validation";
			case QUALITY_GATE -> "Quality Gate";
			case COMMITTING -> "Commit";
			case WAITING_REMOTE_PUSH_APPROVAL -> "Remote Push Approval";
			case PUSHING -> "Push";
			case CREATING_PR -> "Pull Request";
			case CI_CHECKING -> "CI";
			case FAILED -> "FAILED";
			default -> stage.name();
		};
	}
}
