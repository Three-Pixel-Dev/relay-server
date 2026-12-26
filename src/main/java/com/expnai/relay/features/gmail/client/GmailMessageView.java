package com.expnai.relay.features.gmail.client;

import java.util.List;

public record GmailMessageView(
		String id,
		String threadId,
		String historyId,
		String from,
		String to,
		String subject,
		String snippet,
		String bodyText,
		List<String> headerNames,
		boolean unread,
		String messageIdHeader
) {

	public GmailMessageView(String id, String threadId, String historyId, String from, String to, String subject,
			String snippet, String bodyText, List<String> headerNames, boolean unread) {
		this(id, threadId, historyId, from, to, subject, snippet, bodyText, headerNames, unread, null);
	}
}
