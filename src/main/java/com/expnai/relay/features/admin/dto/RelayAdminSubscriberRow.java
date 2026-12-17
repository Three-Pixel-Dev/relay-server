package com.expnai.relay.features.admin.dto;

/**
 * One user, with their latest subscription when they have one.
 * Users who never bought a plan still appear (plan empty, status NONE).
 */
public record RelayAdminSubscriberRow(
		long userId,
		String name,
		String email,
		boolean googleLinked,
		String joinedAt,
		boolean blocked,
		int subscriptionCount,
		Long latestSubscriptionId,
		String plan,
		String status,
		boolean cancelAtPeriodEnd,
		String currentPeriodEnd,
		String canceledAt,
		/** Decimal dollars, or null when there is no payment and no list price. */
		String amountUsd,
		/** paid, list, free, or none. */
		String amountKind,
		String paymentProvider,
		String paymentReference,
		String refundedAt,
		/** Set when a refund was asked for and Paddle has not approved it yet. */
		String refundRequestedAt) {
}
