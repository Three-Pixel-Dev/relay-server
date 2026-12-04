package com.expnai.relay.features.partners.mail;

import org.springframework.util.StringUtils;

/**
 * Shared unsubscribe / sender footer for Partners outreach (SMTP and Gmail).
 */
public final class OutreachComplianceFooter {

	private OutreachComplianceFooter() {
	}

	public static String append(String body, String fromAddress) {
		String from = StringUtils.hasText(fromAddress) ? fromAddress.trim() : "the sender";
		String base = body != null ? body : "";
		return base
				+ "\n\n—\nReply STOP to unsubscribe. Sent by RelayGuy on behalf of "
				+ from
				+ ".";
	}

	public static String listUnsubscribeHeader(String fromAddress) {
		String from = StringUtils.hasText(fromAddress) ? fromAddress.trim() : "";
		if (!StringUtils.hasText(from)) {
			return null;
		}
		return "<mailto:" + from + "?subject=unsubscribe>";
	}
}
