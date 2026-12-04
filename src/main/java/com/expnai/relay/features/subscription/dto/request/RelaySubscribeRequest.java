package com.expnai.relay.features.subscription.dto.request;

import com.expnai.relay.domain.enums.RelaySubscriptionPlan;

import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class RelaySubscribeRequest {

	@NotNull
	private RelaySubscriptionPlan plan;

	/**
	 * Optional checkout provider override: {@code stripe} or {@code paddle}.
	 * When omitted, {@code RELAY_PAYMENT_PROVIDER} default is used (if enabled).
	 */
	private String provider;
}
