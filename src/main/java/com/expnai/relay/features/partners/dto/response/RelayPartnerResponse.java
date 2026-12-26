package com.expnai.relay.features.partners.dto.response;

public record RelayPartnerResponse(
		String id,
		String name,
		String handle,
		String plat,
		String url,
		String followers,
		String niche,
		String signal,
		String list,
		String product,
		String email,
		String status,
		int step,
		String reply,
		String productId,
		Integer split,
		String from,
		String sentAt,
		String nextFollowUpAt
) {
}
