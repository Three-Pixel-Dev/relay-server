package com.expnai.relay.features.whop.service;

import java.math.BigDecimal;

import com.expnai.relay.domain.entity.RelayListing;
import com.expnai.relay.domain.entity.RelayWhopProduct;

/** The one affiliate commission of a product, shown on Publish and on the Affiliates card. */
public final class WhopAffiliateRate {

	/** Used when Affiliates is turned on for a product that has no commission yet. */
	public static final BigDecimal DEFAULT = BigDecimal.valueOf(30);

	private WhopAffiliateRate() {
	}

	/**
	 * Null when nothing is saved. Once the product is on Whop its own row holds what Whop was told; before
	 * that the draft on the Publish page is newer.
	 */
	public static BigDecimal saved(RelayWhopProduct whop, RelayListing listing) {
		BigDecimal sent = whop != null ? whop.getAffiliateRate() : null;
		BigDecimal draft = listing != null ? listing.getAffiliateRate() : null;
		boolean live = whop != null && whop.getCheckoutUrl() != null;
		BigDecimal first = live ? sent : draft;
		return first != null ? first : live ? draft : sent;
	}

	public static String text(BigDecimal rate) {
		return rate.stripTrailingZeros().toPlainString() + "%";
	}
}
