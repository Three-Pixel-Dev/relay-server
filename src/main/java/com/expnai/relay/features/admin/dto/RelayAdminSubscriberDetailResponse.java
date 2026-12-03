package com.expnai.relay.features.admin.dto;

import java.util.List;

/**
 * Subscriber user profile plus full subscription history.
 */
public record RelayAdminSubscriberDetailResponse(
		long userId,
		String name,
		String email,
		boolean googleLinked,
		String joinedAt,
		RelayAdminSubscriberRow current,
		List<RelayAdminSubscriptionHistoryItem> history) {
}
