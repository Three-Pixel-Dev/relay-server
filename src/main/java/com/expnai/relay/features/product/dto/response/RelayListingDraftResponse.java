package com.expnai.relay.features.product.dto.response;

import java.math.BigDecimal;

public record RelayListingDraftResponse(
		String title,
		String headline,
		String description,
		BigDecimal price
) {
	public RelayListingDraftResponse(String title, String headline, BigDecimal price) {
		this(title, headline, null, price);
	}
}
