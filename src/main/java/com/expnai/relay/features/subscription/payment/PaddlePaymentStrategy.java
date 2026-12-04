package com.expnai.relay.features.subscription.payment;

import org.springframework.stereotype.Component;

import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelaySubscriptionPlan;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class PaddlePaymentStrategy implements RelayPaymentCheckoutStrategy {

	private final RelayPaddleCheckoutService paddleCheckoutService;

	@Override
	public RelayPaymentProvider provider() {
		return RelayPaymentProvider.PADDLE;
	}

	@Override
	public boolean isConfigured() {
		return paddleCheckoutService.isConfigured();
	}

	@Override
	public RelayCheckoutCreateResult createCheckout(RelayUser user, RelaySubscriptionPlan plan) {
		return paddleCheckoutService.createTransactionCheckout(user, plan);
	}
}
