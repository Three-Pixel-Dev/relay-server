package com.expnai.relay.features.ai;

import com.expnai.relay.common.exception.BusinessRuleException;

/**
 * Thrown when an external AI provider (Gemini / OpenAI) fails (billing, rate limit, auth, transient),
 * so workers can distinguish provider failures from bad user files or invalid sources.
 */
public class AiProviderException extends BusinessRuleException {

	private final String errorCode;

	public AiProviderException(String errorCode, String message) {
		super(message);
		this.errorCode = (errorCode != null && !errorCode.isBlank()) ? errorCode : "AI_ERROR";
	}

	public String getErrorCode() {
		return errorCode;
	}
}

