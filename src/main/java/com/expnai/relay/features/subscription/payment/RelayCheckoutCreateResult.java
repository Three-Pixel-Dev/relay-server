package com.expnai.relay.features.subscription.payment;

/**
 * Unified checkout session for Stripe Embedded Checkout or Paddle overlay/redirect.
 */
public record RelayCheckoutCreateResult(
		RelayPaymentProvider provider,
		String sessionId,
		String clientSecret,
		String publishableKey,
		String plan,
		String mode,
		String checkoutUrl) {
}
