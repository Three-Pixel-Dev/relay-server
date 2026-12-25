package com.expnai.relay.features.subscription.payment;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.springframework.util.StringUtils;

import com.expnai.relay.domain.entity.RelaySubscription;

/**
 * Resolves a stored {@link RelaySubscription} to its Paddle subscription id.
 * Shared by the admin subscribers service and the self-service subscription
 * service so the reference/provider rules live in one place.
 */
public final class RelayPaddleSubscriptionResolver {

	private RelayPaddleSubscriptionResolver() {
	}

	/** Distinct Paddle subscription ids across a user's history, in history order. */
	public static Set<String> paddleSubscriptionIds(
			RelayPaddleCheckoutService paddle, List<RelaySubscription> history) {
		Set<String> subscriptionIds = new LinkedHashSet<>();
		for (RelaySubscription sub : history) {
			String reference = paymentReference(sub);
			if ("PADDLE".equals(paymentProvider(sub, reference))) {
				String subscriptionId = paddleSubscriptionId(paddle, reference);
				if (subscriptionId != null) {
					subscriptionIds.add(subscriptionId);
				}
			}
		}
		return subscriptionIds;
	}

	/** Checkouts are stored by transaction id, so the subscription id comes from Paddle. */
	public static String paddleSubscriptionId(RelayPaddleCheckoutService paddle, String reference) {
		if (isPaddleSubscription(reference)) {
			return reference;
		}
		if (reference != null && reference.startsWith("txn_")) {
			return paddle.subscriptionIdFor(reference);
		}
		return null;
	}

	public static String paddleTransactionId(RelayPaddleCheckoutService paddle, String reference) {
		if (!StringUtils.hasText(reference)) {
			return null;
		}
		if (reference.startsWith("txn_")) {
			return reference;
		}
		if (isPaddleSubscription(reference)) {
			return paddle.latestTransactionId(reference);
		}
		return null;
	}

	public static boolean isPaddleSubscription(String reference) {
		return reference != null && reference.startsWith("sub_01");
	}

	public static String paymentReference(RelaySubscription sub) {
		if (StringUtils.hasText(sub.getPaymentReference())) {
			return sub.getPaymentReference().trim();
		}
		return StringUtils.hasText(sub.getStripeSubscriptionId()) ? sub.getStripeSubscriptionId().trim() : null;
	}

	public static String paymentProvider(RelaySubscription sub, String reference) {
		String stored = StringUtils.hasText(sub.getPaymentProvider())
				? sub.getPaymentProvider().trim().toUpperCase(java.util.Locale.ROOT)
				: null;
		String inferred = providerFromReference(reference);
		if ("PADDLE".equals(inferred) && (stored == null || "STRIPE".equals(stored))) {
			return "PADDLE";
		}
		return stored != null ? stored : inferred;
	}

	public static String providerFromReference(String reference) {
		if (reference == null) {
			return null;
		}
		if (reference.startsWith("txn_") || reference.startsWith("ctm_") || reference.startsWith("sub_01")) {
			return "PADDLE";
		}
		if (reference.startsWith("cs_") || reference.startsWith("sub_")) {
			return "STRIPE";
		}
		return null;
	}
}
