package com.aidevos.orchestrator.validationplan;

/**
 * Typed, sanitized evidence for a non-2xx Provider HTTP response. The raw
 * response body and all request credentials deliberately stay outside this
 * exception.
 */
public final class ProviderHttpException extends IllegalStateException {

	private final int status;
	private final String normalizedErrorCode;
	private final String requestId;
	private final String challenge;
	private final String providerErrorCode;
	private final String providerErrorType;
	private final String responseSummary;

	public ProviderHttpException(int status, String normalizedErrorCode, String requestId,
			String challenge, String providerErrorCode, String providerErrorType,
			String responseSummary) {
		super(message(status, normalizedErrorCode, requestId, providerErrorCode,
			providerErrorType, responseSummary));
		this.status = status;
		this.normalizedErrorCode = normalizedErrorCode;
		this.requestId = requestId;
		this.challenge = challenge;
		this.providerErrorCode = providerErrorCode;
		this.providerErrorType = providerErrorType;
		this.responseSummary = responseSummary;
	}

	private static String message(int status, String normalizedErrorCode, String requestId,
			String providerErrorCode, String providerErrorType, String responseSummary) {
		StringBuilder message = new StringBuilder("AI provider returned HTTP ").append(status)
			.append(" (").append(normalizedErrorCode).append(')');
		append(message, "requestId", requestId);
		append(message, "providerErrorCode", providerErrorCode);
		append(message, "providerErrorType", providerErrorType);
		append(message, "summary", responseSummary);
		return message.toString();
	}

	private static void append(StringBuilder target, String name, String value) {
		if (value != null && !value.isBlank()) target.append(' ').append(name).append('=').append(value);
	}

	public int getStatus() { return status; }
	public String getNormalizedErrorCode() { return normalizedErrorCode; }
	public String getRequestId() { return requestId; }
	public String getChallenge() { return challenge; }
	public String getProviderErrorCode() { return providerErrorCode; }
	public String getProviderErrorType() { return providerErrorType; }
	public String getResponseSummary() { return responseSummary; }
}
