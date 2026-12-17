package com.expnai.relay.features.admin.dto;

/**
 * One subscription record in a user's billing history.
 */
public record RelayAdminSubscriptionHistoryItem(
		long subscriptionId,
		String plan,
		String status,
		boolean cancelAtPeriodEnd,
		String currentPeriodStart,
		String currentPeriodEnd,
		String canceledAt,
		String createdAt,
		String amountUsd,
		String amountKind,
		String paymentProvider,
		String paymentReference,
		String refundedAt,
		/** Set when a refund was asked for and Paddle has not approved it yet. */
		String refundRequestedAt) {
}
