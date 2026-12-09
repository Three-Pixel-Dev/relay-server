package com.expnai.relay.features.partners.mail;

import org.springframework.util.StringUtils;

/**
 * Shared unsubscribe / sender footer for Partners outreach (SMTP and Gmail).
 */
public final class OutreachComplianceFooter {

	private OutreachComplianceFooter() {
	}

	public static String append(String body, String fromAddress) {
		return append(body, fromAddress, null);
	}

	public static String append(String body, String fromAddress, String postalAddress) {
		String from = StringUtils.hasText(fromAddress) ? fromAddress.trim() : "the sender";
		String base = body != null ? body : "";
		StringBuilder footer = new StringBuilder();
		footer.append("\n\n—\nReply STOP to unsubscribe. Sent by RelayGuy on behalf of ")
				.append(from)
				.append(".");
		if (StringUtils.hasText(postalAddress)) {
			footer.append("\n").append(postalAddress.trim());
		}
		return base + footer;
	}

	/** Value for List-Unsubscribe-Post; only valid alongside an HTTPS List-Unsubscribe URL (RFC 8058). */
	public static final String LIST_UNSUBSCRIBE_POST = "List-Unsubscribe=One-Click";

	public static String listUnsubscribeHeader(String fromAddress) {
		return listUnsubscribeHeader(fromAddress, null);
	}

	/** HTTPS one-click URL first (Gmail/Yahoo bulk-sender rules), then the mailto fallback. */
	public static String listUnsubscribeHeader(String fromAddress, String oneClickUrl) {
		String from = StringUtils.hasText(fromAddress) ? fromAddress.trim() : "";
		StringBuilder header = new StringBuilder();
		if (StringUtils.hasText(oneClickUrl)) {
			header.append('<').append(oneClickUrl.trim()).append('>');
		}
		if (StringUtils.hasText(from)) {
			if (header.length() > 0) {
				header.append(", ");
			}
			header.append("<mailto:").append(from).append("?subject=unsubscribe>");
		}
		return header.length() == 0 ? null : header.toString();
	}

	public static boolean hasOneClickUrl(String listUnsubscribeHeader) {
		return listUnsubscribeHeader != null && listUnsubscribeHeader.contains("<https://");
	}
}
