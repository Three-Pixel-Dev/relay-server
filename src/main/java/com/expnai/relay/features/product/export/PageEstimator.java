package com.expnai.relay.features.product.export;

import java.io.IOException;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;

import com.expnai.relay.features.product.ingest.ManuscriptBudgetService.ManuscriptBudget;

/**
 * Single source of truth for pre-export page estimates and post-export actual PDF page counts.
 */
public final class PageEstimator {

	public static final int WORDS_PER_PAGE = 250;
	public static final int MIN_ESTIMATED_PAGES = 8;

	private PageEstimator() {
	}

	public static int estimate(int totalWords, int sections) {
		int safeWords = Math.max(0, totalWords);
		int safeSections = Math.max(0, sections);
		return Math.max(MIN_ESTIMATED_PAGES, Math.round(safeWords / (float) WORDS_PER_PAGE) + safeSections + 2);
	}

	public static String estimateRangeForBudget(ManuscriptBudget budget, String unit) {
		String safeUnit = (unit != null && !unit.isBlank()) ? unit.trim() : "pages";
		if (budget == null) {
			return "Est. 12–24 " + safeUnit;
		}
		int sections = Math.max(1, budget.targetSections());
		if ("templates".equalsIgnoreCase(safeUnit)) {
			int minT = Math.max(3, sections);
			int maxT = Math.max(minT + 2, sections * 2);
			return "Est. " + minT + "–" + maxT + " templates";
		}
		int minWords = sections * Math.max(150, budget.minWordsPerSection());
		int maxWords = Math.min(budget.maxTotalWords(), sections * Math.max(200, budget.maxWordsPerSection()));
		int minPages = estimate(minWords, sections);
		int maxPages = Math.max(minPages, estimate(Math.max(minWords, maxWords), sections));
		if (minPages == maxPages) {
			return "Est. " + minPages + " " + safeUnit;
		}
		return "Est. " + minPages + "–" + maxPages + " " + safeUnit;
	}

	public static int countPdfPages(byte[] pdfBytes) {
		if (pdfBytes == null || pdfBytes.length == 0) {
			return 0;
		}
		try (PDDocument doc = Loader.loadPDF(pdfBytes)) {
			return doc.getNumberOfPages();
		}
		catch (IOException ex) {
			return 0;
		}
	}
}

