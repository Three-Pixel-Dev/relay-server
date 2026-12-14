package com.expnai.relay.features.whop.service;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import javax.imageio.ImageIO;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.domain.entity.RelaySection;

/**
 * Deterministically derives Whop listing description (honoring Whop's 1,500-char limit),
 * included sections, and a bounded sample-page excerpt + PNG image from real product sections.
 */
public final class WhopListingContentBuilder {

	public static final int WHOP_DESCRIPTION_LIMIT = 1500;
	public static final String ACCESS_FOOTER_MARKER = "Already bought?";
	public static final int DEFAULT_ACCESS_FOOTER_RESERVE = 160;
	private static final Pattern ACCESS_FOOTER_BLOCK = Pattern.compile(
			"(?m)^Already bought\\? Get your files anytime:[^\\n]*(?:\\n\\(Sign in[^\\n]*\\))?");
	private static final int SAMPLE_MAX_CHARS = 520;
	private static final int SAMPLE_MIN_SOURCE_CHARS = 60;
	private static final double SAMPLE_MAX_PRODUCT_SHARE = 0.35;

	private WhopListingContentBuilder() {
	}

	public record SamplePreview(String title, String excerpt, String note) {
		public boolean hasContent() {
			return excerpt != null && !excerpt.isBlank();
		}
	}

	public static List<String> extractSectionTitles(List<RelaySection> sections) {
		if (sections == null || sections.isEmpty()) {
			return List.of();
		}
		List<String> titles = new ArrayList<>();
		for (RelaySection section : sections) {
			if (section == null || section.getTitle() == null || section.getTitle().isBlank()) {
				continue;
			}
			String clean = section.getTitle().replaceAll("\\s+", " ").trim();
			if (!clean.isEmpty()) {
				titles.add(clean);
			}
		}
		return List.copyOf(titles);
	}

	public static String accessFooter(String deliveryUrl) {
		if (deliveryUrl == null || deliveryUrl.isBlank()) {
			return "";
		}
		return "\n\n" + ACCESS_FOOTER_MARKER + " Get your files anytime: " + deliveryUrl.trim()
				+ "\n(Sign in with the same Whop account you used to buy.)";
	}

	public static int accessFooterReserve(String deliveryUrl) {
		if (deliveryUrl == null || deliveryUrl.isBlank()) {
			return DEFAULT_ACCESS_FOOTER_RESERVE;
		}
		return accessFooter(deliveryUrl).length();
	}

	public static int effectiveDescriptionLimit(String deliveryUrl) {
		return Math.max(0, WHOP_DESCRIPTION_LIMIT - accessFooterReserve(deliveryUrl));
	}

	public static String stripAccessFooter(String description) {
		if (description == null || description.isBlank()) {
			return "";
		}
		String normalized = description.replace("\r\n", "\n").replace("\r", "\n");
		String stripped = ACCESS_FOOTER_BLOCK.matcher(normalized).replaceAll("");
		return stripped.replaceAll("\n{3,}", "\n\n").trim();
	}

	/**
	 * Appends the buyer access footer to a Whop listing description idempotently, replacing any older
	 * access footer block and shortening only the body at a word boundary if needed so the footer
	 * always fits within Whop's 1,500-character limit.
	 */
	public static String withAccessFooter(String description, String deliveryUrl) {
		if (deliveryUrl == null || deliveryUrl.isBlank()) {
			return description;
		}
		String footer = accessFooter(deliveryUrl);
		String footerTrimmed = footer.trim();
		String normalized = normalizeMultiline(description);
		if (normalized.length() <= WHOP_DESCRIPTION_LIMIT) {
			int first = normalized.indexOf(footerTrimmed);
			if (first >= 0 && normalized.indexOf(footerTrimmed, first + footerTrimmed.length()) < 0) {
				String withoutThis = normalized.substring(0, first)
						+ normalized.substring(first + footerTrimmed.length());
				if (!ACCESS_FOOTER_BLOCK.matcher(withoutThis).find()) {
					return normalized;
				}
			}
		}
		String body = stripAccessFooter(normalized);
		if (body.isEmpty()) {
			return footerTrimmed;
		}
		int maxBody = WHOP_DESCRIPTION_LIMIT - footer.length();
		if (maxBody <= 0) {
			return footerTrimmed;
		}
		if (body.length() > maxBody) {
			body = clampAtWordBoundary(body, maxBody);
		}
		return body + footer;
	}

	/**
	 * Returns the maximum character length allowed for the user's description intro
	 * so that appending the "What's inside:" section block and buyer access footer
	 * never exceeds Whop's 1,500-char limit.
	 */
	public static int maxIntroLengthForSections(List<String> sectionTitles) {
		return maxIntroLengthForSections(sectionTitles, null);
	}

	public static int maxIntroLengthForSections(List<String> sectionTitles, String deliveryUrl) {
		int limit = effectiveDescriptionLimit(deliveryUrl);
		if (sectionTitles == null || sectionTitles.isEmpty()) {
			return limit;
		}
		String sectionBlock = buildSectionBlock(sectionTitles, Math.min(750, limit));
		return Math.max(0, limit - 2 - sectionBlock.length());
	}

	/**
	 * Validates and builds the seller description + section list while reserving room for the
	 * buyer access footer within Whop's 1,500-char limit without silently truncating user-written text.
	 */
	public static String validateAndBuildWhopDescription(String rawDescription, List<String> sectionTitles) {
		return validateAndBuildWhopDescription(rawDescription, sectionTitles, null);
	}

	public static String validateAndBuildWhopDescription(
			String rawDescription,
			List<String> sectionTitles,
			String deliveryUrl) {
		int limit = effectiveDescriptionLimit(deliveryUrl);
		String intro = normalizeMultiline(rawDescription);
		if (sectionTitles == null || sectionTitles.isEmpty()) {
			if (intro.length() > limit) {
				throw new BusinessRuleException(
						"Description is " + intro.length() + " characters, which exceeds the "
								+ limit + "-character limit (Whop allows " + WHOP_DESCRIPTION_LIMIT
								+ " characters including the buyer access link). Shorten it before saving or publishing.");
			}
			return intro;
		}
		boolean alreadyHasSections = intro.toLowerCase().contains("what's inside");
		if (alreadyHasSections) {
			if (intro.length() > limit) {
				throw new BusinessRuleException(
						"Description is " + intro.length() + " characters, which exceeds the "
								+ limit + "-character limit (Whop allows " + WHOP_DESCRIPTION_LIMIT
								+ " characters including the buyer access link). Shorten it before saving or publishing.");
			}
			return intro;
		}

		String sectionBlock = buildSectionBlock(sectionTitles, Math.min(750, limit));
		if (intro.isEmpty()) {
			return sectionBlock;
		}
		String combined = intro + "\n\n" + sectionBlock;
		if (combined.length() > limit) {
			int maxIntro = maxIntroLengthForSections(sectionTitles, deliveryUrl);
			throw new BusinessRuleException(
					"Description plus included sections is " + combined.length()
							+ " characters, exceeding the " + limit
							+ "-character limit (Whop allows " + WHOP_DESCRIPTION_LIMIT
							+ " characters including the buyer access link). Keep the description at or under "
							+ maxIntro + " characters so nothing is shortened on Whop.");
		}
		return combined;
	}

	/**
	 * Builds a non-throwing preview of the Whop description (for initial draft load before user edits).
	 */
	public static String buildWhopDescription(String rawDescription, List<String> sectionTitles) {
		return buildWhopDescription(rawDescription, sectionTitles, null);
	}

	public static String buildWhopDescription(
			String rawDescription,
			List<String> sectionTitles,
			String deliveryUrl) {
		int limit = effectiveDescriptionLimit(deliveryUrl);
		String intro = normalizeMultiline(rawDescription);
		if (sectionTitles == null || sectionTitles.isEmpty()) {
			return clamp(intro, limit);
		}
		boolean alreadyHasSections = intro.toLowerCase().contains("what's inside");
		if (alreadyHasSections) {
			return clamp(intro, limit);
		}

		String sectionBlock = buildSectionBlock(sectionTitles, Math.min(750, limit));
		if (intro.isEmpty()) {
			return clamp(sectionBlock, limit);
		}
		String separator = "\n\n";
		int maxIntro = limit - separator.length() - sectionBlock.length();
		if (maxIntro <= 40) {
			return clamp(sectionBlock, limit);
		}
		return clamp(intro, maxIntro) + separator + sectionBlock;
	}

	private static String buildSectionBlock(List<String> sectionTitles, int maxChars) {
		StringBuilder sb = new StringBuilder("What's inside:");
		int total = sectionTitles.size();
		for (int i = 0; i < total; i++) {
			String bullet = "\n- " + clamp(sectionTitles.get(i), 90);
			int remaining = total - i - 1;
			String suffix = remaining > 0 ? "\n- ...and " + remaining + " more sections" : "";
			if (sb.length() + bullet.length() + suffix.length() > maxChars) {
				if (i == 0) {
					return clamp("What's inside:\n- " + sectionTitles.get(0), maxChars);
				}
				int omitted = total - i;
				sb.append("\n- ...and ").append(omitted).append(omitted == 1 ? " more section" : " more sections");
				break;
			}
			sb.append(bullet);
		}
		return sb.toString();
	}

	/**
	 * Derives a partial sample excerpt from the first usable section while explicitly excluding
	 * the complete paid product.
	 */
	public static SamplePreview buildSamplePreview(List<RelaySection> sections) {
		if (sections == null || sections.isEmpty()) {
			return new SamplePreview(null, null, "No finished sections are available for a sample page yet.");
		}
		int totalChars = 0;
		RelaySection candidate = null;
		String candidateClean = null;
		for (RelaySection section : sections) {
			if (section == null || section.getText() == null || section.getText().isBlank()) {
				continue;
			}
			String clean = stripMarkdown(section.getText());
			totalChars += clean.length();
			if (candidate == null && clean.length() >= SAMPLE_MIN_SOURCE_CHARS) {
				candidate = section;
				candidateClean = clean;
			}
		}
		if (candidate == null || candidateClean == null) {
			return new SamplePreview(null, null,
					"Product sections do not have enough readable text yet to generate a partial sample.");
		}
		// Never include the complete paid product: cap at 35% of total text and SAMPLE_MAX_CHARS.
		int shareCap = Math.max(120, (int) Math.floor(totalChars * SAMPLE_MAX_PRODUCT_SHARE));
		int limit = Math.min(SAMPLE_MAX_CHARS, Math.min(shareCap, Math.max(80, candidateClean.length() - 40)));
		if (totalChars <= 160 || limit >= totalChars - 30) {
			return new SamplePreview(
					cleanTitle(candidate.getTitle()),
					null,
					"Content is too short to show a sample without revealing the full paid product.");
		}
		String excerpt = clampAtWordBoundary(candidateClean, limit);
		return new SamplePreview(
				cleanTitle(candidate.getTitle()),
				excerpt,
				"Partial excerpt from Section 1 (full product unlocks after purchase).");
	}

	/**
	 * Renders a clean 1080x1350 PNG image of the partial sample page for Whop gallery_images.
	 */
	public static byte[] renderSamplePagePng(String productTitle, SamplePreview sample) {
		if (sample == null || !sample.hasContent()) {
			return null;
		}
		int width = 1080;
		int height = 1350;
		BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = image.createGraphics();
		try {
			g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
			g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

			// Paper background + subtle inner card
			g.setColor(new Color(0xF6, 0xF5, 0xF1));
			g.fillRect(0, 0, width, height);
			g.setColor(Color.WHITE);
			g.fillRoundRect(72, 72, width - 144, height - 144, 28, 28);
			g.setColor(new Color(0xE2, 0xE0, 0xD8));
			g.drawRoundRect(72, 72, width - 144, height - 144, 28, 28);

			int x = 128;
			int maxWidth = width - 256;
			int y = 160;

			// Header badge
			g.setColor(new Color(0x52, 0x52, 0x5B));
			g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 24));
			g.drawString("SAMPLE PAGE PREVIEW", x, y);
			y += 52;

			// Product title
			g.setColor(new Color(0x18, 0x18, 0x1B));
			g.setFont(new Font(Font.SERIF, Font.BOLD, 42));
			y = drawWrappedText(g, clamp(cleanTitle(productTitle), 80), x, y, maxWidth, 54, 2);
			y += 22;

			// Divider
			g.setColor(new Color(0xE4, 0xE4, 0xE7));
			g.fillRect(x, y, maxWidth, 2);
			y += 48;

			// Section title
			if (sample.title() != null && !sample.title().isBlank()) {
				g.setColor(new Color(0x27, 0x27, 0x2A));
				g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 30));
				y = drawWrappedText(g, clamp(sample.title(), 90), x, y, maxWidth, 42, 2);
				y += 28;
			}

			// Sample excerpt
			g.setColor(new Color(0x3F, 0x3F, 0x46));
			g.setFont(new Font(Font.SERIF, Font.PLAIN, 28));
			drawWrappedText(g, sample.excerpt(), x, y, maxWidth, 46, 15);

			// Footer note
			g.setColor(new Color(0x71, 0x71, 0x7A));
			g.setFont(new Font(Font.SANS_SERIF, Font.ITALIC, 22));
			g.drawString("Partial preview — complete digital product delivered after purchase.", x, height - 122);
		}
		finally {
			g.dispose();
		}

		try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
			ImageIO.write(image, "png", baos);
			return baos.toByteArray();
		}
		catch (IOException ex) {
			return null;
		}
	}

	private static int drawWrappedText(
			Graphics2D g,
			String text,
			int x,
			int startY,
			int maxWidth,
			int lineHeight,
			int maxLines) {
		if (text == null || text.isBlank()) {
			return startY;
		}
		FontMetrics fm = g.getFontMetrics();
		String[] words = text.split("\\s+");
		StringBuilder line = new StringBuilder();
		int y = startY;
		int lines = 0;
		for (int i = 0; i < words.length; i++) {
			String word = words[i];
			String candidate = line.isEmpty() ? word : line + " " + word;
			if (fm.stringWidth(candidate) <= maxWidth) {
				line = new StringBuilder(candidate);
			}
			else {
				if (lines + 1 >= maxLines) {
					String trimmed = line.toString();
					if (!trimmed.endsWith("…")) {
						trimmed = trimmed.length() > 3 ? trimmed.substring(0, trimmed.length() - 1) + "…" : trimmed + "…";
					}
					g.drawString(trimmed, x, y);
					return y + lineHeight;
				}
				g.drawString(line.toString(), x, y);
				y += lineHeight;
				lines++;
				line = new StringBuilder(word);
			}
		}
		if (!line.isEmpty() && lines < maxLines) {
			g.drawString(line.toString(), x, y);
			y += lineHeight;
		}
		return y;
	}

	private static String cleanTitle(String title) {
		return title == null ? "" : title.replaceAll("\\s+", " ").trim();
	}

	private static String normalizeMultiline(String raw) {
		if (raw == null || raw.isBlank()) {
			return "";
		}
		return raw.replace("\r\n", "\n")
				.replace("\r", "\n")
				.replaceAll("\n{3,}", "\n\n")
				.trim();
	}

	private static String stripMarkdown(String raw) {
		if (raw == null) {
			return "";
		}
		return raw.replaceAll("```[\\s\\S]*?```", " ")
				.replaceAll("(?m)^#{1,6}\\s+", "")
				.replaceAll("[*_`~>]", "")
				.replaceAll("\\[([^\\]]+)]\\([^)]*\\)", "$1")
				.replaceAll("\\s+", " ")
				.trim();
	}

	private static String clampAtWordBoundary(String text, int maxChars) {
		if (text.length() <= maxChars) {
			return text;
		}
		int limit = Math.max(1, maxChars - 1);
		int cut = -1;
		for (int i = limit; i >= 0; i--) {
			if (Character.isWhitespace(text.charAt(i))) {
				cut = i;
				break;
			}
		}
		if (cut < maxChars / 2) {
			cut = maxChars - 1;
		}
		return text.substring(0, cut).trim() + "…";
	}

	public static String clamp(String text, int maxChars) {
		if (text == null) {
			return "";
		}
		String trimmed = text.trim();
		if (trimmed.length() <= maxChars) {
			return trimmed;
		}
		return trimmed.substring(0, Math.max(1, maxChars - 1)).trim() + "…";
	}
}
