package com.expnai.relay.features.promote.service;

import java.util.Locale;

/**
 * Pure URL helper for attaching Promote UTM tracking parameters to a Whop checkout URL.
 */
public final class PromoLinkBuilder {

	private PromoLinkBuilder() {
	}

	/**
	 * Appends a raw query string (without leading '?' or '&') to a checkout URL.
	 * Returns null when checkoutUrl is null or blank.
	 */
	public static String appendUtm(String checkoutUrl, String utm) {
		if (checkoutUrl == null || checkoutUrl.isBlank()) {
			return null;
		}
		String trimmed = checkoutUrl.trim();
		if (utm == null || utm.isBlank()) {
			return trimmed;
		}
		String sep = trimmed.contains("?") ? "&" : "?";
		return trimmed + sep + utm.trim();
	}

	/**
	 * Builds a Whop checkout link with Shorts UTM parameters for the given platform and 1-based Short index.
	 * Returns null when checkoutUrl is null or blank.
	 */
	public static String shortUtmLink(String checkoutUrl, String platform, int shortNumber) {
		if (checkoutUrl == null || checkoutUrl.isBlank()) {
			return null;
		}
		String source = platform != null && !platform.isBlank()
				? platform.trim().toLowerCase(Locale.ROOT)
				: "youtube";
		int n = Math.max(1, shortNumber);
		String utm = "utm_source=" + source
				+ "&utm_medium=shorts"
				+ "&utm_campaign=promote"
				+ "&utm_content=short-" + n;
		return appendUtm(checkoutUrl, utm);
	}
}
