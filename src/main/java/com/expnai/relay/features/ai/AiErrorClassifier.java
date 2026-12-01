package com.expnai.relay.features.ai;

import java.net.http.HttpTimeoutException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Maps raw Gemini SDK / OpenAI HTTP exceptions into short, user-friendly English messages
 * with stable error codes so raw API traces never reach the UI.
 */
public final class AiErrorClassifier {

	private static final Pattern HTTP_CODE_PATTERN = Pattern.compile("\\b(401|402|403|429|500|502|503|504)\\b");

	public record ClassifiedError(String code, String message) {
	}

	private AiErrorClassifier() {
	}

	public static AiProviderException toException(String provider, Throwable ex) {
		ClassifiedError classified = classify(provider, ex);
		return new AiProviderException(classified.code(), classified.message());
	}

	public static AiProviderException toException(String provider, int httpStatus, String rawMessage) {
		ClassifiedError classified = classify(provider, httpStatus, rawMessage);
		return new AiProviderException(classified.code(), classified.message());
	}

	public static ClassifiedError classify(String provider, Throwable ex) {
		String raw = extractMessages(ex);
		int status = extractStatusCode(raw);
		if (ex instanceof HttpTimeoutException || (ex != null && ex.getCause() instanceof HttpTimeoutException)) {
			status = 504;
		}
		return classify(provider, status, raw);
	}

	public static ClassifiedError classify(String provider, int httpStatus, String rawMessage) {
		String label = (provider != null && !provider.isBlank()) ? provider.trim() : "AI";
		String accountLabel = "Gemini".equalsIgnoreCase(label)
				? "Google AI account"
				: ("OpenAI".equalsIgnoreCase(label) ? "OpenAI account" : label + " account");
		String lower = rawMessage != null ? rawMessage.toLowerCase(Locale.ROOT) : "";

		if (httpStatus == 402
				|| lower.contains("billing")
				|| lower.contains("insufficient_quota")
				|| lower.contains("credit")
				|| lower.contains("payment required")
				|| lower.contains("billing_not_active")) {
			return new ClassifiedError(
					"BILLING",
					"Your " + label + " credit has run out. Top up your " + accountLabel + ", then press Retry.");
		}

		if (httpStatus == 429
				|| lower.contains("rate limit")
				|| lower.contains("rate_limit")
				|| lower.contains("quota")
				|| lower.contains("resource_exhausted")
				|| lower.contains("too many requests")) {
			return new ClassifiedError(
					"RATE_LIMIT",
					label + " is rate-limited right now. Wait a minute, then press Retry.");
		}

		if (httpStatus == 401 || httpStatus == 403
				|| lower.contains("api_key_invalid")
				|| lower.contains("api key not valid")
				|| lower.contains("invalid api key")
				|| lower.contains("incorrect api key")
				|| lower.contains("unauthenticated")
				|| lower.contains("permission_denied")
				|| lower.contains("unauthorized")) {
			return new ClassifiedError(
					"AUTH",
					"Your " + label + " key was rejected. Check it in Connections.");
		}

		if (httpStatus >= 500
				|| lower.contains("timeout")
				|| lower.contains("timed out")
				|| lower.contains("unavailable")
				|| lower.contains("overloaded")
				|| lower.contains("connection reset")
				|| lower.contains("bad gateway")) {
			return new ClassifiedError(
					"TRANSIENT",
					label + " is temporarily unavailable. Press Retry.");
		}

		return new ClassifiedError(
				"AI_ERROR",
				label + " ran into an error while generating this step. Press Retry.");
	}

	private static String extractMessages(Throwable ex) {
		if (ex == null) {
			return "";
		}
		StringBuilder sb = new StringBuilder();
		Throwable cur = ex;
		int depth = 0;
		while (cur != null && depth < 5) {
			if (cur.getMessage() != null && !cur.getMessage().isBlank()) {
				if (!sb.isEmpty()) {
					sb.append(" | ");
				}
				sb.append(cur.getMessage());
			}
			cur = cur.getCause();
			depth++;
		}
		return sb.toString();
	}

	private static int extractStatusCode(String text) {
		if (text == null || text.isBlank()) {
			return 0;
		}
		Matcher m = HTTP_CODE_PATTERN.matcher(text);
		if (m.find()) {
			try {
				return Integer.parseInt(m.group(1));
			}
			catch (NumberFormatException ignored) {
			}
		}
		return 0;
	}
}

