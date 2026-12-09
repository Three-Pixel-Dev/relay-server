package com.expnai.relay.features.gmail.reply;

import java.util.Locale;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import com.expnai.relay.features.gmail.client.GmailMessageView;

@Component
public class GmailReplyClassifier {

	private static final Pattern EMAIL = Pattern.compile("(?i)<([^>]+)>|([\\w.+%-]+@[\\w.-]+\\.[A-Za-z]{2,})");
	/** A first line that is only "stop" (optionally with "please" before or after). */
	private static final Pattern STOP_ALONE = Pattern.compile(
			"(?i)^\\s*(?:please\\s+)?stop(?:\\s+please)?\\s*[.!?]*\\s*$");
	/** Explicit removal request; "remove me" alone or "remove me from (your|the) list/emails", never "remove me from CC". */
	private static final String REMOVE_ME =
			"remove\\s+me(?=\\s*[.!?]*\\s*$)"
			+ "|remove\\s+me\\s+from\\s+(?:your|this|the|all|any|these)?\\s*(?:mailing\\s+|email\\s+|contact\\s+)?(?:list|lists|emails?|outreach|database)\\b";
	private static final Pattern UNSUBSCRIBE_START = Pattern.compile(
			"(?im)^\\s*(?:please\\s+)?(?:unsubscribe\\b|opt\\s+(?:me\\s+)?out\\b|" + REMOVE_ME + ")");
	private static final Pattern UNSUBSCRIBE_PHRASE = Pattern.compile(
			"(?im)\\b(?:stop\\s+(?:emailing|contacting|messaging|sending|reaching\\s+out)"
			+ "|please\\s+unsubscribe|unsubscribe\\s+me|opt\\s+me\\s+out"
			+ "|take\\s+me\\s+off\\s+(?:your|this|the)\\s+(?:mailing\\s+|email\\s+)?list"
			+ "|" + REMOVE_ME + ")");
	/** A first line that is only a short refusal. */
	private static final Pattern DECLINED_LINE = Pattern.compile(
			"(?i)^\\s*(?:no|nope|pass|no\\s+way)\\s*[.!]*\\s*$");
	private static final Pattern DECLINED = Pattern.compile(
			"(?i)\\b(no[,!]?\\s+thanks?(?:\\s+you)?|not\\s+interested|not\\s+for\\s+me|not\\s+now|not\\s+right\\s+now|no\\s+need|hard\\s+pass|i'?ll\\s+pass(?!\\s+(?:this|it|that|along|to|on\\s+to)\\b)|pass\\s+on\\s+(?:this|it)(?!\\s+to\\b)|pass\\s+for\\s+now)\\b");
	private static final Pattern NEGATIVE_QUALIFIER = Pattern.compile(
			"(?i)\\b(not\\s+now|not\\s+right\\s+now|not\\s+interested|no\\s+thanks?|but\\s+not|cannot|can't|won't|don't\\s+want|later\\s+maybe)\\b");
	private static final Pattern INTERESTED_START = Pattern.compile(
			"(?i)^\\s*(?:hi\\b[^.!?\n]{0,30}[,!.]\\s*)?(yes|yeah|yep|sure|i'?m\\s+in|send\\s+it|send\\s+the\\s+outline|sounds\\s+good|let'?s\\s+do\\s+it|interested)(?:\\b|$|[.!?,:])");
	private static final Pattern INTERESTED_SHORT = Pattern.compile(
			"(?i)\\b(yes|i'?m\\s+in|send\\s+it|send\\s+the\\s+outline|sounds\\s+good|let'?s\\s+do\\s+it)\\b");
	private static final Pattern QUOTE_HEADER_FIELD = Pattern.compile("(?i)^(sent|date|to|cc|subject):\\s*.*");

	/**
	 * Classifies a candidate reply. Requires thread match and prospect-as-sender / mailbox-as-recipient.
	 */
	public ReplyClassification classify(
			GmailMessageView message,
			String prospectEmail,
			String mailboxEmail,
			boolean threadMatchesOutreach) {
		if (!threadMatchesOutreach) {
			return ReplyClassification.UNRELATED;
		}
		if (isBounce(message)) {
			return ReplyClassification.BOUNCE;
		}
		if (isAutoReply(message)) {
			return ReplyClassification.AUTO_REPLY;
		}

		String from = extractEmail(message.from());
		if (!StringUtils.hasText(from) || !from.equalsIgnoreCase(prospectEmail)) {
			return ReplyClassification.UNRELATED;
		}
		if (StringUtils.hasText(mailboxEmail)
				&& StringUtils.hasText(message.to())
				&& !message.to().toLowerCase(Locale.ROOT).contains(mailboxEmail.toLowerCase(Locale.ROOT))) {
			return ReplyClassification.UNRELATED;
		}
		if (isUnsubscribe(message)) {
			return ReplyClassification.UNSUBSCRIBE;
		}

		String body = cleanBody(message);
		if (DECLINED_LINE.matcher(firstLine(body)).matches() || DECLINED.matcher(body).find()) {
			return ReplyClassification.HUMAN_DECLINED;
		}
		if (!NEGATIVE_QUALIFIER.matcher(body).find() && isClearlyInterested(body)) {
			return ReplyClassification.HUMAN_INTERESTED;
		}
		return ReplyClassification.HUMAN_OTHER;
	}

	private static boolean isClearlyInterested(String cleanedBody) {
		if (!StringUtils.hasText(cleanedBody)) {
			return false;
		}
		String trimmed = cleanedBody.trim();
		if (INTERESTED_START.matcher(trimmed).find()) {
			return true;
		}
		// Short body that is mainly a clear positive phrase
		if (trimmed.length() <= 80 && INTERESTED_SHORT.matcher(trimmed).find()) {
			return true;
		}
		return false;
	}

	public static String extractEmail(String headerValue) {
		if (!StringUtils.hasText(headerValue)) {
			return "";
		}
		var matcher = EMAIL.matcher(headerValue);
		if (matcher.find()) {
			String a = matcher.group(1);
			String b = matcher.group(2);
			return (a != null ? a : b).trim().toLowerCase(Locale.ROOT);
		}
		return headerValue.trim().toLowerCase(Locale.ROOT);
	}

	public static String stripQuoted(String body) {
		if (body == null) {
			return "";
		}
		String[] lines = body.split("\\R");
		StringBuilder out = new StringBuilder();
		for (int i = 0; i < lines.length; i++) {
			String line = lines[i];
			String trimmed = line.trim();
			if (trimmed.startsWith(">")) {
				break;
			}
			if (trimmed.matches("(?i)^on .+ wrote:$")
					|| trimmed.startsWith("---------- Forwarded message")
					|| trimmed.matches("(?i)^-{2,}\\s*original message\\s*-{2,}$")
					|| trimmed.matches("^_{5,}$")
					|| isQuotedHeaderBlock(lines, i)) {
				break;
			}
			// Cut our own quoted outreach compliance footer if a client preserves it without '>'
			if (trimmed.equals("—") || trimmed.equals("--")) {
				String nextLine = (i + 1 < lines.length) ? lines[i + 1].trim().toLowerCase(Locale.ROOT) : "";
				if (nextLine.contains("reply stop to unsubscribe") || nextLine.contains("sent by relayguy")) {
					break;
				}
			}
			if (trimmed.toLowerCase(Locale.ROOT).startsWith("reply stop to unsubscribe")) {
				break;
			}
			out.append(line).append('\n');
		}
		return out.toString().trim();
	}

	/** "From: x" starts a quoted Outlook header only when Sent:/Date:/To:/Subject: lines follow it. */
	private static boolean isQuotedHeaderBlock(String[] lines, int i) {
		if (!lines[i].trim().matches("(?i)^from:\\s+.+")) {
			return false;
		}
		for (int j = i + 1; j < lines.length && j <= i + 4; j++) {
			if (QUOTE_HEADER_FIELD.matcher(lines[j].trim()).matches()) {
				return true;
			}
		}
		return false;
	}

	/** Quote-stripped body with curly apostrophes normalised, so phone-typed replies match. */
	static String cleanBody(GmailMessageView message) {
		String raw = message.bodyText() != null ? message.bodyText() : message.snippet();
		return stripQuoted(raw).replace('\u2019', '\'').replace('\u2018', '\'').replace('\u02BC', '\'');
	}

	/** First non-blank line; signatures below it ("Sent from my iPhone", "Best, John") are ignored. */
	static String firstLine(String body) {
		if (body == null) {
			return "";
		}
		for (String line : body.split("\\R")) {
			if (!line.isBlank()) {
				return line.trim();
			}
		}
		return "";
	}

	private static boolean isAutoReply(GmailMessageView message) {
		String subject = message.subject() != null ? message.subject().toLowerCase(Locale.ROOT) : "";
		if (subject.contains("out of office") || subject.contains("automatic reply") || subject.startsWith("auto:")) {
			return true;
		}
		for (String name : message.headerNames()) {
			String n = name.toLowerCase(Locale.ROOT);
			if (n.equals("auto-submitted") || n.equals("x-autoreply") || n.equals("x-autorespond")) {
				return true;
			}
		}
		return false;
	}

	private static boolean isBounce(GmailMessageView message) {
		String from = message.from() != null ? message.from().toLowerCase(Locale.ROOT) : "";
		String subject = message.subject() != null ? message.subject().toLowerCase(Locale.ROOT) : "";
		return from.contains("mailer-daemon") || from.contains("postmaster")
				|| subject.contains("delivery status") || subject.contains("undeliverable")
				|| subject.contains("returned mail");
	}

	public static boolean isListUnsubscribeMailto(GmailMessageView message) {
		if (message == null || !StringUtils.hasText(message.subject())) {
			return false;
		}
		return "unsubscribe".equalsIgnoreCase(message.subject().trim());
	}

	private static boolean isUnsubscribe(GmailMessageView message) {
		if (isListUnsubscribeMailto(message)) {
			return true;
		}
		String body = cleanBody(message);
		if (!StringUtils.hasText(body)) {
			return false;
		}
		return STOP_ALONE.matcher(firstLine(body)).matches()
				|| UNSUBSCRIBE_START.matcher(body).find()
				|| UNSUBSCRIBE_PHRASE.matcher(body).find();
	}
}
