package com.expnai.relay.features.subscription.payment;

import org.springframework.stereotype.Component;

import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelaySubscriptionPlan;
import com.expnai.relay.features.subscription.service.RelayStripeCardCheckoutService;
import com.expnai.relay.features.subscription.service.RelayStripeCardCheckoutService.SessionCreateResult;

import lombok.RequiredArgsConstructor;

/**
 * Keeps the existing Stripe Embedded Checkout path behind the payment strategy interface.
 */
@Component
@RequiredArgsConstructor
public class StripePaymentStrategy implements RelayPaymentCheckoutStrategy {

	private final RelayStripeCardCheckoutService stripeCardCheckoutService;

	@Override
	public RelayPaymentProvider provider() {
		return RelayPaymentProvider.STRIPE;
	}

	@Override
	public boolean isConfigured() {
		return stripeCardCheckoutService.isConfigured();
	}

	@Override
	public RelayCheckoutCreateResult createCheckout(RelayUser user, RelaySubscriptionPlan plan) {
		SessionCreateResult session = stripeCardCheckoutService.createEmbeddedCheckout(user, plan);
		return new RelayCheckoutCreateResult(
				RelayPaymentProvider.STRIPE,
				session.sessionId(),
				session.clientSecret(),
				session.publishableKey(),
				session.plan(),
				"embedded",
				null);
	}
}
