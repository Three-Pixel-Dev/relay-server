package com.expnai.relay.features.admin.dto;

import java.util.List;

public record RelayAdminSalesResponse(
		String revenueUsd,
		long count,
		List<RelayAdminSaleRow> items) {

	public record RelayAdminSaleRow(
			Long orderId,
			Long productId,
			String productName,
			String sellerEmail,
			String amountUsd,
			String source,
			String externalId,
			String orderedAt) {
	}
}
