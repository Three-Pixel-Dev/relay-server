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

	/**
	 * Browser IANA zone. Required on {@code POST /subscribe}, which records the period.
	 * Ignored on {@code POST /checkout}, which does not record the period yet.
	 */
	private String timezone;

	/**
	 * Wall-clock ISO-8601 datetime with numeric offset in {@link #timezone}.
	 * Required on subscribe. Ignored on checkout.
	 */
	private String localDateTime;
}
