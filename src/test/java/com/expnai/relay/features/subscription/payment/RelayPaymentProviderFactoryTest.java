package com.expnai.relay.features.subscription.payment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelaySubscriptionPlan;

class RelayPaymentProviderFactoryTest {

	@Test
	void enablesConfiguredProvidersWhenAllowListEmpty() {
		RelayPaymentProviderFactory factory = new RelayPaymentProviderFactory(
				List.of(stub(RelayPaymentProvider.STRIPE, true), stub(RelayPaymentProvider.PADDLE, true)),
				"stripe",
				"");
		assertEquals(List.of("stripe", "paddle"), factory.enabledProviderNames());
		assertEquals(RelayPaymentProvider.STRIPE, factory.resolve(null).provider());
		assertEquals(RelayPaymentProvider.PADDLE, factory.resolve("paddle").provider());
	}

	@Test
	void allowListFiltersEvenWhenCredentialsPresent() {
		RelayPaymentProviderFactory factory = new RelayPaymentProviderFactory(
				List.of(stub(RelayPaymentProvider.STRIPE, true), stub(RelayPaymentProvider.PADDLE, true)),
				"paddle",
				"stripe");
		assertEquals(List.of("stripe"), factory.enabledProviderNames());
		assertThrows(BusinessRuleException.class, () -> factory.resolve("paddle"));
		assertEquals(RelayPaymentProvider.STRIPE, factory.resolve(null).provider());
	}

	@Test
	void skipsUnconfiguredProviders() {
		RelayPaymentProviderFactory factory = new RelayPaymentProviderFactory(
				List.of(stub(RelayPaymentProvider.STRIPE, false), stub(RelayPaymentProvider.PADDLE, true)),
				"stripe",
				"");
		assertTrue(factory.isEnabled(RelayPaymentProvider.PADDLE));
		assertFalse(factory.isEnabled(RelayPaymentProvider.STRIPE));
		assertEquals(RelayPaymentProvider.PADDLE, factory.resolve(null).provider());
	}

	private static RelayPaymentCheckoutStrategy stub(RelayPaymentProvider provider, boolean configured) {
		return new RelayPaymentCheckoutStrategy() {
			@Override
			public RelayPaymentProvider provider() {
				return provider;
			}

			@Override
			public boolean isConfigured() {
				return configured;
			}

			@Override
			public RelayCheckoutCreateResult createCheckout(RelayUser user, RelaySubscriptionPlan plan) {
				return new RelayCheckoutCreateResult(provider, "id", null, null, plan.name(), "test", null);
			}
		};
	}
}
