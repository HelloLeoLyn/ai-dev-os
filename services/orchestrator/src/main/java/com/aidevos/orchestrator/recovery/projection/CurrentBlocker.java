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
 * @param occurredAt  FAILURE-DIAGNOSTICS-V1：失败发生时间（诊断时间，可空）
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
		java.time.Instant occurredAt) {

	public CurrentBlocker(String code, FailureCategory category, String summary, String detail,
			Stage sourceStage, DeliveryFailureClass failureClass, boolean retryable) {
		this(code, category, summary, detail, sourceStage, failureClass, retryable, null, null, null);
	}

	public static CurrentBlocker none() {
		return null;
	}
}
