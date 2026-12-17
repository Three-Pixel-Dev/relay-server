package com.expnai.relay.features.promote.render.runtime;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;

import com.expnai.relay.domain.entity.RelayProductFile;

/**
 * Extracts real portrait interior pages from an exported US-Letter PDF using PDFBox,
 * filtering out cover, table-of-contents, and near-empty pages, and mapping each page
 * to its product section title via carry-forward matching.
 */
public final class ProductPdfPageExtractor {

	public static final String PDF_LETTER_FILE_TYPE = "pdf_letter";
	public static final int DEFAULT_MAX_PAGES = 24;
	public static final int TARGET_PAGE_WIDTH_PX = 1020;
	private static final int SECTION_MATCH_MAX_CHARS = 60;
	private static final double NEAR_EMPTY_WHITE_THRESHOLD = 0.98;
	private static final double HARD_BLANK_WHITE_THRESHOLD = 0.994;
	private static final int MIN_TEXT_CHARS_OVERRIDE_WHITE = 120;

	private ProductPdfPageExtractor() {
	}

	public record ExtractedPage(BufferedImage page, String sectionTitle) {
	}

	/**
	 * Returns the storage key ({@code url}) of the latest {@code pdf_letter} row from files
	 * ordered by ascending id, or {@code null} when none exists.
	 */
	public static String findLatestLetterPdfKey(List<RelayProductFile> files) {
		if (files == null || files.isEmpty()) {
			return null;
		}
		RelayProductFile best = null;
		for (RelayProductFile file : files) {
			if (file == null || file.getFileType() == null || file.getUrl() == null || file.getUrl().isBlank()) {
				continue;
			}
			if (!PDF_LETTER_FILE_TYPE.equalsIgnoreCase(file.getFileType().trim())) {
				continue;
			}
			if (best == null || file.getVersion() >= best.getVersion()) {
				best = file;
			}
		}
		return best != null ? best.getUrl().trim() : null;
	}

	/**
	 * Extracts up to {@code maxPages} rendered portrait interior pages from {@code pdfPath}.
	 * Runs purely in memory (caches nothing on disk).
	 */
	public static List<ExtractedPage> extractPages(Path pdfPath, List<String> sectionTitles, int maxPages)
			throws IOException {
		if (pdfPath == null || !Files.exists(pdfPath) || !Files.isRegularFile(pdfPath) || Files.size(pdfPath) == 0) {
			return List.of();
		}
		int cap = Math.max(1, maxPages);
		List<String> safeTitles = sectionTitles != null ? sectionTitles : List.of();

		try (PDDocument doc = Loader.loadPDF(pdfPath.toFile())) {
			int totalPages = doc.getNumberOfPages();
			if (totalPages <= 0) {
				return List.of();
			}

			PDFTextStripper stripper = new PDFTextStripper();
			List<Integer> candidateIndices = new ArrayList<>();
			List<String> candidateTexts = new ArrayList<>();

			// Text-only pass: filter cover (page 0 if cover) and TOC pages before section mapping.
			for (int i = 0; i < totalPages; i++) {
				stripper.setStartPage(i + 1);
				stripper.setEndPage(i + 1);
				String pageText = stripper.getText(doc);
				if (pageText == null) {
					pageText = "";
				}
				if (i == 0 && isLikelyCoverPage(pageText, safeTitles)) {
					continue;
				}
				if (isTableOfContents(pageText)) {
					continue;
				}
				candidateIndices.add(i);
				candidateTexts.add(pageText);
			}

			if (candidateIndices.isEmpty()) {
				return List.of();
			}

			List<String> mappedTitles = mapSectionTitles(candidateTexts, safeTitles);
			PDFRenderer pdfRenderer = new PDFRenderer(doc);
			List<ExtractedPage> extracted = new ArrayList<>(Math.min(cap, candidateIndices.size()));

			for (int c = 0; c < candidateIndices.size() && extracted.size() < cap; c++) {
				int pageIdx = candidateIndices.get(c);
				PDPage pdPage = doc.getPage(pageIdx);
				float widthPt = pdPage.getMediaBox() != null ? pdPage.getMediaBox().getWidth() : 612f;
				if (widthPt <= 0f) {
					widthPt = 612f;
				}
				float dpi = Math.max(72f, Math.min(200f, (float) (TARGET_PAGE_WIDTH_PX * 72.0 / widthPt)));
				BufferedImage rendered = pdfRenderer.renderImageWithDPI(pageIdx, dpi, ImageType.RGB);

				double whiteRatio = sampleWhitePixelRatio(rendered);
				String trimmedText = candidateTexts.get(c).trim();
				if (whiteRatio > HARD_BLANK_WHITE_THRESHOLD
						|| (whiteRatio > NEAR_EMPTY_WHITE_THRESHOLD && trimmedText.length() < MIN_TEXT_CHARS_OVERRIDE_WHITE)) {
					continue;
				}

				extracted.add(new ExtractedPage(rendered, mappedTitles.get(c)));
			}
			return List.copyOf(extracted);
		}
	}

	/**
	 * Pure section-title carry-forward mapper.
	 * Walks pages in order; when a page's normalized text contains a normalized product section title
	 * (first ~60 chars, case-insensitive), that section becomes active and carries forward to following
	 * pages until the next section matches. Pages before the first section match receive {@code null}.
	 */
	public static List<String> mapSectionTitles(List<String> pageTexts, List<String> sectionTitles) {
		if (pageTexts == null || pageTexts.isEmpty()) {
			return List.of();
		}
		List<NormalizedSection> sections = new ArrayList<>();
		if (sectionTitles != null) {
			for (String rawTitle : sectionTitles) {
				if (rawTitle == null || rawTitle.isBlank()) {
					continue;
				}
				String display = rawTitle.trim().replaceAll("\\s+", " ");
				String needle = normalizeForMatch(display);
				if (needle.length() > SECTION_MATCH_MAX_CHARS) {
					needle = needle.substring(0, SECTION_MATCH_MAX_CHARS).trim();
				}
				if (!needle.isEmpty()) {
					sections.add(new NormalizedSection(display, needle));
				}
			}
		}

		List<String> result = new ArrayList<>(pageTexts.size());
		if (sections.isEmpty()) {
			for (int i = 0; i < pageTexts.size(); i++) {
				result.add(null);
			}
			return result;
		}

		String carrySection = null;
		int lastMatchedIdx = -1;

		for (String pageText : pageTexts) {
			String normPage = normalizeForMatch(pageText);
			String firstNewOnPage = null;
			String lastNewOnPage = null;
			int highestMatchedIdx = lastMatchedIdx;

			if (!normPage.isEmpty()) {
				for (int s = lastMatchedIdx + 1; s < sections.size(); s++) {
					NormalizedSection sec = sections.get(s);
					if (normPage.contains(sec.needle())) {
						if (firstNewOnPage == null) {
							firstNewOnPage = sec.displayTitle();
						}
						lastNewOnPage = sec.displayTitle();
						highestMatchedIdx = s;
					}
				}
			}

			if (firstNewOnPage != null) {
				result.add(firstNewOnPage);
				carrySection = lastNewOnPage;
				lastMatchedIdx = highestMatchedIdx;
			}
			else {
				result.add(carrySection);
			}
		}
		return result;
	}

	/** Detects a cover on page 0: image-only cover or short title cover without section headings/body prose. */
	static boolean isLikelyCoverPage(String pageText, List<String> sectionTitles) {
		String trimmed = pageText == null ? "" : pageText.trim();
		if (trimmed.length() < 30) {
			return true;
		}
		String normPage = normalizeForMatch(trimmed);
		if (sectionTitles != null) {
			for (String raw : sectionTitles) {
				String needle = normalizeForMatch(raw);
				if (needle.length() > SECTION_MATCH_MAX_CHARS) {
					needle = needle.substring(0, SECTION_MATCH_MAX_CHARS).trim();
				}
				if (!needle.isEmpty() && normPage.contains(needle)) {
					return false;
				}
			}
		}
		int wordCount = trimmed.split("\\s+").length;
		return wordCount < 45;
	}

	/** Detects table-of-contents pages whose text starts with "Contents" or "Table of contents". */
	public static boolean isTableOfContents(String pageText) {
		if (pageText == null || pageText.isBlank()) {
			return false;
		}
		String trimmed = pageText.trim().toLowerCase(Locale.ROOT);
		return startsWithHeading(trimmed, "table of contents")
				|| startsWithHeading(trimmed, "contents");
	}

	/** Samples pixels on a stride grid and returns the fraction of near-white pixels [0.0, 1.0]. */
	public static double sampleWhitePixelRatio(BufferedImage image) {
		if (image == null || image.getWidth() <= 0 || image.getHeight() <= 0) {
			return 1.0;
		}
		int w = image.getWidth();
		int h = image.getHeight();
		int stepX = Math.max(1, w / 128);
		int stepY = Math.max(1, h / 160);
		int sampled = 0;
		int white = 0;
		for (int y = 0; y < h; y += stepY) {
			for (int x = 0; x < w; x += stepX) {
				int rgb = image.getRGB(x, y);
				int r = (rgb >> 16) & 0xFF;
				int g = (rgb >> 8) & 0xFF;
				int b = rgb & 0xFF;
				if (r >= 245 && g >= 245 && b >= 245) {
					white++;
				}
				sampled++;
			}
		}
		return sampled == 0 ? 1.0 : (double) white / sampled;
	}

	public static boolean isNearEmptyImage(BufferedImage image) {
		return sampleWhitePixelRatio(image) > NEAR_EMPTY_WHITE_THRESHOLD;
	}

	static String normalizeForMatch(String raw) {
		if (raw == null || raw.isBlank()) {
			return "";
		}
		return raw.toLowerCase(Locale.ROOT)
				.replaceAll("[^\\p{L}\\p{N}]+", " ")
				.trim();
	}

	private static boolean startsWithHeading(String lowerTrimmed, String heading) {
		if (!lowerTrimmed.startsWith(heading)) {
			return false;
		}
		if (lowerTrimmed.length() == heading.length()) {
			return true;
		}
		char next = lowerTrimmed.charAt(heading.length());
		return Character.isWhitespace(next) || next == ':' || next == '-' || next == '—';
	}

	private record NormalizedSection(String displayTitle, String needle) {
	}
}
