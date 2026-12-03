package com.expnai.relay.features.admin.dto;

/**
 * One subscription row for the admin subscribers list.
 */
public record RelayAdminSubscriberRow(
		long subscriptionId,
		long userId,
		String name,
		String email,
		String plan,
		String status,
		boolean cancelAtPeriodEnd,
		String currentPeriodStart,
		String currentPeriodEnd,
		String canceledAt,
		String createdAt,
		boolean googleLinked) {
}
