package com.expnai.relay.features.subscription.dto.response;

import java.util.List;

public record RelayPaymentProvidersResponse(
		String defaultProvider,
		List<String> enabled) {
}
