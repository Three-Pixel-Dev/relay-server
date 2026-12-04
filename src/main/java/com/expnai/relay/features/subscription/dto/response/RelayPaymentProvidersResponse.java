package com.expnai.relay.features.subscription.dto.response;

import java.util.List;

public record RelayPaymentProvidersResponse(
		String defaultProvider,
		List<String> enabled,
		/** Paddle.js client-side token when Paddle is enabled; null otherwise. */
		String paddleClientToken) {
}
