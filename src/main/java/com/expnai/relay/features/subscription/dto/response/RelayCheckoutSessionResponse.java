package com.expnai.relay.features.subscription.dto.response;

/**
 * Stripe Embedded Checkout returns {@code clientSecret} + {@code publishableKey} with mode {@code embedded}.
 * Paddle returns {@code sessionId} (txn_…) and optional {@code checkoutUrl} with mode {@code redirect}
 * or {@code paddle_overlay}; {@code publishableKey} carries the Paddle.js client token when set.
 */
public record RelayCheckoutSessionResponse(
		String sessionId,
		String clientSecret,
		String publishableKey,
		String plan,
		String mode,
		String provider,
		String checkoutUrl) {
}
