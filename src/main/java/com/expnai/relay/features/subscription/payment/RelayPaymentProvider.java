package com.expnai.relay.features.subscription.payment;

import org.springframework.util.StringUtils;

import com.expnai.relay.common.exception.BusinessRuleException;

public enum RelayPaymentProvider {
	STRIPE,
	PADDLE;

	public static RelayPaymentProvider fromClient(String raw) {
		if (!StringUtils.hasText(raw)) {
			return null;
		}
		String normalized = raw.trim().toUpperCase();
		try {
			return RelayPaymentProvider.valueOf(normalized);
		}
		catch (IllegalArgumentException ex) {
			throw new BusinessRuleException("Unknown payment provider: " + raw + ". Use stripe or paddle.");
		}
	}

	public String wireName() {
		return name().toLowerCase();
	}
}
