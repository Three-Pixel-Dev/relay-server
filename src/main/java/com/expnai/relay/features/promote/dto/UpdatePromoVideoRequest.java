package com.expnai.relay.features.promote.dto;

/**
 * Request body for {@code PATCH /api/products/{productId}/promote/videos/{assetId}}.
 */
public record UpdatePromoVideoRequest(
		String title,
		String caption
) {
}
