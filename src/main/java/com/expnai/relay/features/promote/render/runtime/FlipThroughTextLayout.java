package com.expnai.relay.features.promote.render.runtime;

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import com.expnai.relay.features.promote.service.PromoCaptionBuilder;

/**
 * Pure Java2D text measurement, wrapping, auto-shrinking, and shadow-outlined drawing helpers
 * for flip-through Shorts overlays (hook, section title, end card).
 */
public final class FlipThroughTextLayout {

	private static final Pattern GENERIC_SHORT_TITLE = Pattern.compile("^short\\s+\\d+$", Pattern.CASE_INSENSITIVE);
	private static final Set<String> GENERIC_LEGACY_TITLES = Set.of(
			"3 things inside",
			"the one decision first",
			"set the distance",
			"read the light",
			"ask for space",
			"leave early",
			"recover the walk",
			"14-day plan",
			"decision sheet",
			"worksheet tour",
			"product flip-through");

	private static final String RESOLVED_FONT_FAMILY = detectPreferredSansFont();

	private FlipThroughTextLayout() {
	}

	public record WrappedText(
			Font font,
			List<String> lines,
			int lineHeight,
			int ascent,
			int totalHeight
	) {
		public boolean isEmpty() {
			return lines == null || lines.isEmpty();
		}
	}

	/** Prefers DejaVu Sans when installed (Linux server baseline), else logical SansSerif. */
	public static String preferredFontFamily() {
		return RESOLVED_FONT_FAMILY;
	}

	/**
	 * Resolves the opening hook text: uses a custom non-generic asset clip title if provided,
	 * otherwise builds a deterministic hook from {@link PromoCaptionBuilder#title(String, int)}.
	 */
	public static String resolveHookText(String clipTitle, String bookTitle, int variantIndex) {
		return resolveHookText(clipTitle, bookTitle, variantIndex, null);
	}

	public static String resolveHookText(String clipTitle, String bookTitle, int variantIndex, String promise) {
		if (clipTitle != null && !clipTitle.isBlank()) {
			String trimmed = clipTitle.trim().replaceAll("\\s+", " ");
			if (!isGenericLegacyTitle(trimmed)
					&& !(promise != null && !promise.isBlank() && PromoCaptionBuilder.isAutoTitle(bookTitle, trimmed))) {
				return trimmed;
			}
		}
		if (promise != null && !promise.isBlank()) {
			return PromoCaptionBuilder.title(bookTitle, promise, variantIndex);
		}
		return PromoCaptionBuilder.title(bookTitle, variantIndex);
	}

	public static boolean isGenericLegacyTitle(String title) {
		if (title == null || title.isBlank()) {
			return true;
		}
		String lower = title.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
		return GENERIC_LEGACY_TITLES.contains(lower) || GENERIC_SHORT_TITLE.matcher(lower).matches();
	}

	/**
	 * Wraps and auto-shrinks {@code text} so it fits within {@code maxWidth} pixels and at most
	 * {@code maxLines} lines, never overflowing {@code maxWidth}.
	 */
	public static WrappedText fitText(
			Graphics2D g,
			String text,
			int fontStyle,
			int maxFontSize,
			int minFontSize,
			int maxWidth,
			int maxLines) {
		return fitText(g, text, preferredFontFamily(), fontStyle, maxFontSize, minFontSize, maxWidth, maxLines);
	}

	public static WrappedText fitText(
			Graphics2D g,
			String text,
			String fontFamily,
			int fontStyle,
			int maxFontSize,
			int minFontSize,
			int maxWidth,
			int maxLines) {
		int safeMaxLines = Math.max(1, maxLines);
		int safeMaxWidth = Math.max(20, maxWidth);
		int safeMin = Math.max(8, minFontSize);
		int safeMax = Math.max(safeMin, maxFontSize);
		String family = (fontFamily != null && !fontFamily.isBlank()) ? fontFamily : Font.SANS_SERIF;

		if (text == null || text.isBlank()) {
			Font f = new Font(family, fontStyle, safeMax);
			return new WrappedText(f, List.of(), safeMax, safeMax, 0);
		}

		String cleaned = text.trim().replaceAll("\\s+", " ");
		String[] words = cleaned.split(" ");

		int step = (safeMax - safeMin) > 24 ? 2 : 1;
		for (int size = safeMax; size >= safeMin; size -= step) {
			Font candidate = new Font(family, fontStyle, size);
			FontMetrics fm = g.getFontMetrics(candidate);
			List<String> lines = tryWrapWords(words, fm, safeMaxWidth, safeMaxLines);
			if (lines != null) {
				return buildWrapped(candidate, fm, lines);
			}
			if (size > safeMin && size - step < safeMin) {
				size = safeMin + step; // ensure exact safeMin is checked
			}
		}

		// At minimum font size: wrap greedily and ellipsize to guarantee no overflow.
		Font minFont = new Font(family, fontStyle, safeMin);
		FontMetrics fm = g.getFontMetrics(minFont);
		List<String> forced = forceWrapAndTruncate(words, fm, safeMaxWidth, safeMaxLines);
		return buildWrapped(minFont, fm, forced);
	}

	/**
	 * Draws wrapped text centered horizontally around {@code centerX}, starting at {@code topY},
	 * with a soft dark drop shadow for strong readability.
	 */
	public static void drawCenteredWithShadow(
			Graphics2D g,
			WrappedText wrapped,
			double centerX,
			double topY,
			Color textColor,
			float opacity,
			double scaleFactor) {
		if (wrapped == null || wrapped.isEmpty() || opacity <= 0.001f) {
			return;
		}
		float clampedOpacity = Math.max(0f, Math.min(1f, opacity));
		g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
		g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

		g.setFont(wrapped.font());
		FontMetrics fm = g.getFontMetrics();
		Composite oldComp = g.getComposite();

		int shadowOffset = Math.max(1, (int) Math.round(3.0 * scaleFactor));
		int softOffset = Math.max(1, (int) Math.round(1.5 * scaleFactor));

		double baselineY = topY + wrapped.ascent();
		for (String line : wrapped.lines()) {
			int lineWidth = fm.stringWidth(line);
			int x = (int) Math.round(centerX - lineWidth / 2.0);
			int y = (int) Math.round(baselineY);

			// Outer soft dark halo / drop shadow
			g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, clampedOpacity * 0.45f));
			g.setColor(Color.BLACK);
			g.drawString(line, x + shadowOffset, y + shadowOffset + 1);
			g.drawString(line, x - softOffset, y + softOffset);
			g.drawString(line, x + softOffset, y - softOffset);

			// Tight shadow directly behind text
			g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, clampedOpacity * 0.65f));
			g.drawString(line, x + softOffset, y + softOffset + 1);

			// Foreground text
			g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, clampedOpacity));
			g.setColor(textColor);
			g.drawString(line, x, y);

			baselineY += wrapped.lineHeight();
		}

		g.setComposite(oldComp);
	}

	private static WrappedText buildWrapped(Font font, FontMetrics fm, List<String> lines) {
		int lineHeight = Math.max(font.getSize(), (int) Math.round(fm.getHeight() * 1.12));
		int totalHeight = lines.isEmpty() ? 0 : (lines.size() - 1) * lineHeight + fm.getHeight();
		return new WrappedText(font, List.copyOf(lines), lineHeight, fm.getAscent(), totalHeight);
	}

	/**
	 * Attempts a clean word-wrap without breaking words or exceeding {@code maxLines}.
	 * Returns {@code null} if a single word overflows {@code maxWidth} or lines exceed {@code maxLines}.
	 */
	private static List<String> tryWrapWords(String[] words, FontMetrics fm, int maxWidth, int maxLines) {
		List<String> lines = new ArrayList<>();
		StringBuilder current = new StringBuilder();
		for (String word : words) {
			if (fm.stringWidth(word) > maxWidth) {
				return null;
			}
			if (current.isEmpty()) {
				current.append(word);
			}
			else {
				String candidate = current + " " + word;
				if (fm.stringWidth(candidate) <= maxWidth) {
					current.append(' ').append(word);
				}
				else {
					lines.add(current.toString());
					if (lines.size() >= maxLines) {
						return null;
					}
					current.setLength(0);
					current.append(word);
				}
			}
		}
		if (!current.isEmpty()) {
			lines.add(current.toString());
		}
		return lines.size() <= maxLines ? lines : null;
	}

	private static List<String> forceWrapAndTruncate(String[] words, FontMetrics fm, int maxWidth, int maxLines) {
		List<String> lines = new ArrayList<>();
		StringBuilder current = new StringBuilder();
		for (int i = 0; i < words.length; i++) {
			String word = words[i];
			boolean hasMore = (i < words.length - 1);
			if (current.isEmpty()) {
				if (fm.stringWidth(word) <= maxWidth) {
					current.append(word);
				}
				else if (lines.size() < maxLines - 1) {
					lines.add(ellipsizeToFit(word, fm, maxWidth));
				}
				else {
					lines.add(ellipsizeToFit(word, fm, maxWidth));
					return lines;
				}
			}
			else {
				String candidate = current + " " + word;
				if (fm.stringWidth(candidate) <= maxWidth) {
					current.append(' ').append(word);
				}
				else if (lines.size() < maxLines - 1) {
					lines.add(current.toString());
					current.setLength(0);
					if (fm.stringWidth(word) <= maxWidth) {
						current.append(word);
					}
					else {
						current.append(ellipsizeToFit(word, fm, maxWidth));
					}
				}
				else {
					// Last allowed line: ellipsize remaining text to fit maxWidth
					String combined = current + " " + word + (hasMore ? "…" : "");
					lines.add(ellipsizeToFit(combined, fm, maxWidth));
					return lines;
				}
			}
		}
		if (!current.isEmpty() && lines.size() < maxLines) {
			lines.add(ellipsizeToFit(current.toString(), fm, maxWidth));
		}
		return lines;
	}

	private static String ellipsizeToFit(String text, FontMetrics fm, int maxWidth) {
		if (fm.stringWidth(text) <= maxWidth) {
			return text;
		}
		String ellipsis = "…";
		int ellipsisW = fm.stringWidth(ellipsis);
		if (ellipsisW >= maxWidth) {
			return "";
		}
		int lo = 0;
		int hi = text.length();
		while (lo < hi) {
			int mid = (lo + hi + 1) / 2;
			String sub = text.substring(0, mid).trim();
			if (fm.stringWidth(sub) + ellipsisW <= maxWidth) {
				lo = mid;
			}
			else {
				hi = mid - 1;
			}
		}
		return lo > 0 ? text.substring(0, lo).trim() + ellipsis : ellipsis;
	}

	private static String detectPreferredSansFont() {
		try {
			String[] families = GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames();
			for (String family : families) {
				if ("DejaVu Sans".equalsIgnoreCase(family)) {
					return family;
				}
			}
		}
		catch (Throwable ignored) {
		}
		return Font.SANS_SERIF;
	}
}
