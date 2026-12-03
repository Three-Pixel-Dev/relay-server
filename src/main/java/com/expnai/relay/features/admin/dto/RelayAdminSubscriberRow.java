package com.expnai.relay.features.admin.dto;

/**
 * One unique subscriber (user) with their latest subscription snapshot.
 */
public record RelayAdminSubscriberRow(
		long userId,
		String name,
		String email,
		boolean googleLinked,
		String joinedAt,
		int subscriptionCount,
		Long latestSubscriptionId,
		String plan,
		String status,
		boolean cancelAtPeriodEnd,
		String currentPeriodEnd,
		String canceledAt) {
}
