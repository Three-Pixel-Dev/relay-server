package com.expnai.relay.features.subscription.payment;

import java.math.BigDecimal;

import com.expnai.relay.domain.enums.RelaySubscriptionPlan;

/**
 * Normalized paid-checkout payload mapped onto the existing subscription model
 * (provider ref stored in stripe_subscription_id / stripe_customer_id columns).
 */
public record RelayPaidCheckoutPayload(
		RelayPaymentProvider provider,
		Long userId,
		RelaySubscriptionPlan plan,
		String providerCheckoutId,
		String providerCustomerId,
		BigDecimal amountUsd) {
}
