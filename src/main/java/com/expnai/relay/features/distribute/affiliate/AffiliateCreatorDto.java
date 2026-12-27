package com.expnai.relay.features.distribute.affiliate;

/** @param link null until Whop confirmed the creator's account; linkStatus is not_asked, ready or no_account */
public record AffiliateCreatorDto(Long id, String name, String handle, String url, String email,
		String linkStatus, String link, int clicks, long sales) {
}
