package com.expnai.relay.features.promote.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure, deterministic title and caption builder for YouTube Shorts and TikTok promo videos.
 */
public final class PromoCaptionBuilder {

	public static final int MAX_TITLE_LENGTH = 90;
	public static final int MAX_TIKTOK_CAPTION_LENGTH = 300;
	public static final String YOUTUBE_HASHTAGS = "#Shorts #ebook #digitalproduct";
	public static final String TIKTOK_HASHTAGS = "#ebook #digitalproduct";

	private static final List<String> TITLE_TEMPLATES = List.of(
			"Inside “%s” — a 20-second flip-through",
			"3 pages from “%s” you can use today",
			"Before you buy “%s”, see the pages",
			"A quick look inside “%s”",
			"What’s actually inside “%s”",
			"Flipping through “%s” — page by page",
			"A closer look at the spreads in “%s”",
			"Peek inside the layout of “%s”",
			"Inside the pages of “%s”",
			"Preview “%s” in 20 seconds");

	private static final List<String> BASE_CAPTION_TEMPLATES = List.of(
			"Take a 20-second flip-through of “%s” before you download.",
			"Here are a few practical pages straight from “%s”.",
			"See the actual pages inside “%s” — no fluff, just the layout.",
			"A quick look inside “%s” so you know what you’re getting.",
			"Flipping through “%s” so you can preview the guide firsthand.",
			"Here’s what the pages look like inside “%s”.",
			"A closer peek at the spreads and checklists inside “%s”.",
			"Preview the formatting and exercises inside “%s”.",
			"Everything shown here is pulled directly from “%s”.",
			"Watch this quick preview of “%s” from cover to interior pages.");

	private static final List<String> VERB_TITLE_TEMPLATES = List.of(
			"%s",
			"Want to %s?",
			"How to %s",
			"Ready to %s?",
			"Looking to %s?",
			"Need to %s?",
			"How do you %s?",
			"How can you %s?",
			"Ever wanted to %s?",
			"What if you could %s?");

	private static final List<String> NON_VERB_TITLE_TEMPLATES = List.of(
			"%s",
			"The goal: %s",
			"%s — here’s how",
			"The promise: %s",
			"What you get: %s",
			"%s — start here",
			"The idea: %s",
			"Made for this: %s",
			"%s — step by step",
			"Your next step: %s");

	private static final List<String> PROMISE_CAPTION_BOOK_TEMPLATES = List.of(
			"It’s all in “%s”.",
			"All inside “%s”.",
			"Find it all in “%s”.",
			"It’s all inside “%s”.");

	private PromoCaptionBuilder() {
	}

	/**
	 * Generates a neutral hook-style title (at most 90 chars) for the given book title and 0-based variant index.
	 */
	public static String title(String bookTitle, int variantIndex) {
		String clean = normalizeBookTitle(bookTitle);
		String template = TITLE_TEMPLATES.get(Math.floorMod(variantIndex, TITLE_TEMPLATES.size()));
		return formatWithLimit(template, clean, MAX_TITLE_LENGTH);
	}

	/**
	 * Generates a concise one-line hook caption for the given book title and 0-based variant index.
	 */
	public static String baseCaption(String bookTitle, int variantIndex) {
		String clean = normalizeBookTitle(bookTitle);
		String template = BASE_CAPTION_TEMPLATES.get(Math.floorMod(variantIndex, BASE_CAPTION_TEMPLATES.size()));
		return formatWithLimit(template, clean, 180);
	}

	public static String title(String bookTitle, String promise, int variantIndex) {
		if (promise == null || promise.isBlank()) {
			return title(bookTitle, variantIndex);
		}
		String cleanPromise = normalizePromise(promise);
		if (cleanPromise == null) {
			return title(bookTitle, variantIndex);
		}
		List<String> templates = PromoPromiseResolver.startsWithKnownVerb(cleanPromise)
				? VERB_TITLE_TEMPLATES : NON_VERB_TITLE_TEMPLATES;
		String template = templates.get(Math.floorMod(variantIndex, templates.size()));
		return fitPromiseTitle(template, cleanPromise, MAX_TITLE_LENGTH,
				PromoPromiseResolver.startsWithKnownVerb(cleanPromise));
	}

	public static String baseCaption(String bookTitle, String promise, int variantIndex) {
		if (promise == null || promise.isBlank()) {
			return baseCaption(bookTitle, variantIndex);
		}
		String cleanPromise = normalizePromise(promise);
		if (cleanPromise == null) {
			return baseCaption(bookTitle, variantIndex);
		}
		String hook = title(bookTitle, cleanPromise, variantIndex + 3);
		String book = normalizeBookTitle(bookTitle);
		String bookTemplate = PROMISE_CAPTION_BOOK_TEMPLATES.get(
				Math.floorMod(variantIndex, PROMISE_CAPTION_BOOK_TEMPLATES.size()));
		String bookLine = formatWithLimit(bookTemplate, book, 180);
		String separator = needsPunctuation(hook) ? ". " : " ";
		String combined = hook + separator + bookLine;
		if (combined.length() <= 180) {
			return combined;
		}
		// Shorten book title first, then hook if still too long
		int budget = 180 - hook.length() - separator.length();
		if (budget >= 10) {
			String fitted = formatWithLimit(bookTemplate, book, budget);
			String rebuilt = hook + separator + fitted;
			if (rebuilt.length() <= 180) {
				return rebuilt;
			}
		}
		return truncateWordBoundary(combined, 180);
	}

	private static boolean needsPunctuation(String hook) {
		if (hook == null || hook.isEmpty()) {
			return false;
		}
		char last = hook.charAt(hook.length() - 1);
		return last != '?' && last != '!' && last != '.' && last != '…';
	}

	public static boolean isAutoTitle(String bookTitle, String title) {
		if (title == null || title.isBlank()) {
			return false;
		}
		String trimmed = title.trim();
		for (int i = 0; i < TITLE_TEMPLATES.size(); i++) {
			if (trimmed.equals(title(bookTitle, i))) {
				return true;
			}
		}
		return false;
	}

	public static boolean isAutoCaption(String bookTitle, String caption) {
		if (caption == null || caption.isBlank()) {
			return false;
		}
		String trimmed = caption.trim();
		for (int i = 0; i < BASE_CAPTION_TEMPLATES.size(); i++) {
			if (trimmed.equals(baseCaption(bookTitle, i))) {
				return true;
			}
		}
		return false;
	}

	private static String normalizePromise(String promise) {
		String s = promise.trim().replaceAll("\\s+", " ");
		while (s.endsWith(".")) {
			s = s.substring(0, s.length() - 1).trim();
		}
		return s.isBlank() ? null : s;
	}

	private static String fitPromiseTitle(String template, String promise, int maxLength, boolean verb) {
		int overhead = template.length() - 2;
		int budget = Math.max(4, maxLength - overhead);
		String fitted = promise.length() <= budget ? promise : truncateWordBoundary(promise, budget);
		if (verb && !"%s".equals(template) && !fitted.isEmpty()) {
			fitted = Character.toLowerCase(fitted.charAt(0)) + fitted.substring(1);
		}
		String formatted = String.format(Locale.ROOT, template, fitted);
		if (formatted.length() <= maxLength) {
			return formatted;
		}
		return truncateWordBoundary(formatted, maxLength);
	}

	/**
	 * Builds the final per-platform post caption from a base hook, optional checkout link, and platform.
	 * YouTube includes {@code #Shorts #ebook #digitalproduct} and a {@code Get it here:} link line.
	 * TikTok includes {@code #ebook #digitalproduct} (no {@code #Shorts}), uses {@code Link in bio}
	 * instead of a URL (links are not clickable on TikTok), and is kept within 300 characters.
	 */
	public static String caption(String baseCaption, String link, String platform) {
		boolean tiktok = isTikTok(platform);
		String hashtags = tiktok ? TIKTOK_HASHTAGS : YOUTUBE_HASHTAGS;
		String hook = baseCaption != null ? baseCaption.trim() : "";
		String linkLine = null;
		if (link != null && !link.isBlank()) {
			linkLine = tiktok ? "Link in bio" : "Get it here: " + link.trim();
		}

		String full = joinLines(hook, linkLine, hashtags);
		if (!tiktok || full.length() <= MAX_TIKTOK_CAPTION_LENGTH) {
			return full;
		}

		// Preserve link + hashtags on TikTok by trimming the hook first.
		String suffix = joinLines("", linkLine, hashtags);
		int budgetForHook = MAX_TIKTOK_CAPTION_LENGTH - suffix.length() - 1; // -1 for newline
		if (budgetForHook >= 10 && !hook.isEmpty()) {
			String trimmedHook = truncateWithEllipsis(hook, budgetForHook);
			String rebuilt = joinLines(trimmedHook, linkLine, hashtags);
			if (rebuilt.length() <= MAX_TIKTOK_CAPTION_LENGTH) {
				return rebuilt;
			}
		}
		return truncateWithEllipsis(full, MAX_TIKTOK_CAPTION_LENGTH);
	}

	private static String joinLines(String hook, String linkLine, String hashtags) {
		List<String> lines = new ArrayList<>(3);
		if (hook != null && !hook.isBlank()) {
			lines.add(hook.trim());
		}
		if (linkLine != null && !linkLine.isBlank()) {
			lines.add(linkLine.trim());
		}
		if (hashtags != null && !hashtags.isBlank()) {
			lines.add(hashtags.trim());
		}
		return String.join("\n", lines);
	}

	private static String normalizeBookTitle(String bookTitle) {
		if (bookTitle == null || bookTitle.isBlank()) {
			return "this guide";
		}
		return bookTitle.trim().replaceAll("\\s+", " ");
	}

	private static String formatWithLimit(String template, String bookTitle, int maxLength) {
		int overhead = template.length() - 2; // length without "%s"
		int maxTitleBudget = Math.max(4, maxLength - overhead);
		String fittedTitle = bookTitle.length() <= maxTitleBudget
				? bookTitle
				: truncateWithEllipsis(bookTitle, maxTitleBudget);
		String formatted = String.format(Locale.ROOT, template, fittedTitle);
		if (formatted.length() <= maxLength) {
			return formatted;
		}
		return truncateWithEllipsis(formatted, maxLength);
	}

	private static String truncateWithEllipsis(String value, int maxLength) {
		if (value == null) {
			return "";
		}
		if (maxLength <= 0) {
			return "";
		}
		if (value.length() <= maxLength) {
			return value;
		}
		if (maxLength == 1) {
			return value.substring(0, 1);
		}
		return value.substring(0, maxLength - 1).trim() + "…";
	}

	private static String truncateWordBoundary(String value, int maxLength) {
		if (value == null) {
			return "";
		}
		if (maxLength <= 0) {
			return "";
		}
		if (value.length() <= maxLength) {
			return value;
		}
		if (maxLength == 1) {
			return value.substring(0, 1);
		}
		String cut = value.substring(0, maxLength - 1);
		int lastSpace = cut.lastIndexOf(' ');
		if (lastSpace > 0) {
			cut = cut.substring(0, lastSpace);
		}
		return cut.trim() + "…";
	}

	private static boolean isTikTok(String platform) {
		return platform != null && "tiktok".equalsIgnoreCase(platform.trim());
	}
}
