package com.expnai.relay.features.admin.dto;

import java.util.List;

/**
 * Paginated admin subscriber list with status summary chips.
 */
public record RelayAdminSubscribersResponse(
		List<RelayAdminSubscriberRow> items,
		long total,
		int page,
		int size,
		int totalPages,
		Summary summary) {

	public record Summary(
			long total,
			long active,
			long trialing,
			long pastDue,
			long canceled,
			long expired,
			long none) {
	}
}
