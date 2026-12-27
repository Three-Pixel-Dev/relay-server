package com.expnai.relay.features.distribute.affiliate;

/**
 * @param link null until the seller asked for it
 * @param whopPays false when the creator has a link but no Whop account, so the seller pays the commission
 */
public record AffiliateCreatorDto(Long id, String name, String handle, String url, String email,
		String link, boolean whopPays, int clicks, long sales) {
}
