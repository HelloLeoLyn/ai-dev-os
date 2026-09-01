package com.aidevos.orchestrator.recovery.projection;

import com.aidevos.orchestrator.delivery.DeliveryFailureClass;
import com.aidevos.orchestrator.diagnosis.FailureCategory;

/**
 * 当前阻塞/失败信息（V1-A）。正常等待（WAITING_HUMAN / WAITING_EXTERNAL）不是 blocker。
 *
 * @param code        归一化 blocker code（复用 FailureDiagnosis.code，如 PUSH_TIMEOUT）
 * @param category    领域分类（复用 diagnosis.FailureCategory）
 * @param summary     一句话摘要
 * @param detail      详细原因（rootCause / failureReason）
 * @param sourceStage 出问题的统一 Stage
 * @param failureClass 失败归属（复用 delivery.DeliveryFailureClass；正常等待为 null）
 * @param retryable   是否可安全重试
 * @param errorCode   FAILURE-DIAGNOSTICS-V1：原始错误码（如 INVALID_CODE_CHANGE_PROPOSAL，可空）
 * @param recoveryAction FAILURE-DIAGNOSTICS-V1：确定性处理建议文案（可空）
 * @param occurredAt  真实持久化失败事件时间；没有该证据时为 null
 */
public record CurrentBlocker(
		String code,
		FailureCategory category,
		String summary,
		String detail,
		Stage sourceStage,
		DeliveryFailureClass failureClass,
		boolean retryable,
		String errorCode,
		String recoveryAction,
		java.time.Instant occurredAt,
		String exceptionType,
		String rootCause) {

	private static final java.util.regex.Pattern HEADER_SECRET = java.util.regex.Pattern.compile(
		"(?i)(credential|authorization|proxy-authorization)(\\s*[:=]\\s*)([^\\s,;]+)");
	private static final java.util.regex.Pattern URI_USERINFO = java.util.regex.Pattern.compile(
		"(?i)([a-z][a-z0-9+.-]*://)([^/@\\s]+)@");
	private static final java.util.regex.Pattern PROVIDER_RESPONSE = java.util.regex.Pattern.compile(
		"(?i)(provider(?: raw)? response)(\\s*[:=]\\s*)(.*)");

	public CurrentBlocker {
		summary = sanitize(summary);
		detail = sanitize(detail);
		recoveryAction = sanitize(recoveryAction);
		rootCause = sanitize(rootCause);
	}

	public CurrentBlocker(String code, FailureCategory category, String summary, String detail,
			Stage sourceStage, DeliveryFailureClass failureClass, boolean retryable) {
		this(code, category, summary, detail, sourceStage, failureClass, retryable,
			null, null, null, null, detail);
	}

	public CurrentBlocker(String code, FailureCategory category, String summary, String detail,
			Stage sourceStage, DeliveryFailureClass failureClass, boolean retryable,
			String errorCode, String recoveryAction, java.time.Instant occurredAt) {
		this(code, category, summary, detail, sourceStage, failureClass, retryable,
			errorCode, recoveryAction, occurredAt, null, detail);
	}

	public static CurrentBlocker none() {
		return null;
	}

	private static String sanitize(String value) {
		if (value == null) return null;
		String sanitized = HEADER_SECRET.matcher(value).replaceAll("$1$2[REDACTED]");
		sanitized = URI_USERINFO.matcher(sanitized).replaceAll("$1[REDACTED]@");
		return PROVIDER_RESPONSE.matcher(sanitized).replaceAll("$1$2[REDACTED]");
	}
}
