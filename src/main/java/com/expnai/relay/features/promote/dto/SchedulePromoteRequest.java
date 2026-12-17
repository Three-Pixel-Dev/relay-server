package com.expnai.relay.features.promote.dto;

import java.util.List;

/**
 * Optional request body for {@code POST /api/products/{productId}/promote/schedule}.
 */
public record SchedulePromoteRequest(
		List<String> platforms,
		String startDate,
		String time,
		String timezone
) {
}
