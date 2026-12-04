package com.expnai.relay.features.subscription.payment;

import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelaySubscriptionPlan;

public interface RelayPaymentCheckoutStrategy {

	RelayPaymentProvider provider();

	/** True when credentials required for checkout are present. */
	boolean isConfigured();

	RelayCheckoutCreateResult createCheckout(RelayUser user, RelaySubscriptionPlan plan);
}
