package com.expnai.relay.features.market;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Aggregated, dated market research evidence collected from Etsy marketplace (Etsy Open API v3 / Apify)
 * and Google Search + Google Trends (via Apify actors) for Build step 1 (Profitable pockets).
 */
public record MarketResearchPack(
		String queriedAt,
		List<String> keywords,
		List<EtsyKeywordResult> etsyResults,
		List<GoogleSearchResult> googleResults,
		List<GoogleTrendsResult> trendsResults,
		List<String> missingProviders
) {
	public record EtsyKeywordResult(
			String keyword,
			Integer activeListingsCount,
			BigDecimal medianPrice,
			BigDecimal minPrice,
			BigDecimal maxPrice,
			String currency,
			List<String> sampleTitles,
			String queriedAt,
			String source,
			boolean sampled,
			int sampledCount
	) {
		public EtsyKeywordResult(
				String keyword,
				int activeListingsCount,
				BigDecimal medianPrice,
				BigDecimal minPrice,
				BigDecimal maxPrice,
				String currency,
				List<String> sampleTitles,
				String queriedAt,
				String source) {
			this(keyword, activeListingsCount, medianPrice, minPrice, maxPrice, currency, sampleTitles, queriedAt, source,
					false, 0);
		}

		public boolean hasRealCount() {
			return !sampled && activeListingsCount != null && activeListingsCount >= 0;
		}

		public int effectiveSampledCount() {
			if (sampledCount > 0) {
				return sampledCount;
			}
			return sampleTitles != null && !sampleTitles.isEmpty() ? sampleTitles.size() : 0;
		}

		public String sourceLabel() {
			return "Etsy";
		}
	}

	public record GoogleSearchResult(
			String keyword,
			long totalResults,
			List<String> topTitles,
			List<String> relatedQueries,
			String queriedAt,
			int organicCount
	) {
		public GoogleSearchResult(
				String keyword,
				long totalResults,
				List<String> topTitles,
				List<String> relatedQueries,
				String queriedAt) {
			this(keyword, totalResults, topTitles, relatedQueries, queriedAt,
					topTitles != null ? topTitles.size() : 0);
		}

		public int effectiveOrganicCount() {
			return organicCount > 0 ? organicCount : (topTitles != null ? topTitles.size() : 0);
		}
	}

	public record GoogleTrendsResult(
			String keyword,
			int avgInterest,
			int latestInterest,
			int peakInterest,
			String trendDirection,
			String dateRange,
			String queriedAt,
			boolean insufficientData
	) {
		public GoogleTrendsResult(
				String keyword,
				int avgInterest,
				int latestInterest,
				int peakInterest,
				String trendDirection,
				String dateRange,
				String queriedAt) {
			this(keyword, avgInterest, latestInterest, peakInterest, trendDirection, dateRange, queriedAt, false);
		}
	}

	public boolean hasEtsy() {
		return etsyResults != null && !etsyResults.isEmpty();
	}

	public boolean hasGoogle() {
		return googleResults != null && !googleResults.isEmpty();
	}

	public boolean hasTrends() {
		return trendsResults != null && !trendsResults.isEmpty();
	}

	public boolean isEmpty() {
		return !hasEtsy() && !hasGoogle() && !hasTrends();
	}

	public List<String> userFacingUnavailable() {
		return userFacingUnavailable(hasEtsy(), hasGoogle(), hasTrends(), missingProviders);
	}

	public static List<String> userFacingUnavailable(
			boolean hasEtsy,
			boolean hasGoogle,
			boolean hasTrends,
			List<String> rawMissing) {
		List<String> lines = new ArrayList<>();
		if (!hasEtsy) {
			lines.add(formatProviderUnavailable("Etsy marketplace data", rawMissing, null, "etsy"));
		}
		if (!hasGoogle) {
			lines.add(formatProviderUnavailable("Google Search", rawMissing, "trends", "google search", "serpapi"));
		}
		if (!hasTrends) {
			lines.add(formatProviderUnavailable("Google Trends", rawMissing, null, "trends"));
		}
		return List.copyOf(lines);
	}

	private static String formatProviderUnavailable(
			String label,
			List<String> rawMissing,
			String excludeNeedle,
			String... needles) {
		if (rawMissing != null) {
			for (String raw : rawMissing) {
				if (raw == null || raw.isBlank()) {
					continue;
				}
				String lower = raw.toLowerCase(Locale.ROOT);
				if (excludeNeedle != null && lower.contains(excludeNeedle)) {
					continue;
				}
				boolean matched = false;
				for (String n : needles) {
					if (lower.contains(n)) {
						matched = true;
						break;
					}
				}
				if (!matched) {
					continue;
				}
				if (lower.contains("not configured") || lower.contains("missing")) {
					return label + " — not configured for this environment.";
				}
				if (lower.contains("billing") || lower.contains("credit") || lower.contains("authentication")
						|| lower.contains("actor access") || lower.contains("rate limit")) {
					return label + " — temporarily unavailable for this run.";
				}
				if (lower.contains("no timeline") || lower.contains("no data") || lower.contains("empty")) {
					return label + " — not available for this run (no timeline data returned).";
				}
				if (lower.contains("timeout") || lower.contains("timed out") || lower.contains("blocked") || lower.contains("failed")) {
					return label + " — temporarily unavailable for this run.";
				}
			}
		}
		if ("Google Trends".equals(label)) {
			return "Google Trends — not available for this run (no timeline data returned).";
		}
		return label + " — not available for this run.";
	}

	public String toPromptText() {
		StringBuilder sb = new StringBuilder();
		sb.append("Market Research Pack (queried_at: ").append(queriedAt).append(")\n");
		sb.append("Keywords researched: ").append(String.join(", ", keywords)).append("\n\n");

		if (!etsyResults.isEmpty()) {
			sb.append("=== ETSY MARKETPLACE (Active Listings & Prices) ===\n");
			for (EtsyKeywordResult r : etsyResults) {
				sb.append("- ").append(r.sourceLabel()).append(" (").append(r.queriedAt()).append(") keyword \"")
						.append(r.keyword()).append("\": ");
				if (r.hasRealCount()) {
					sb.append(r.activeListingsCount()).append(" active listings");
				}
				else {
					sb.append("sample of ").append(r.effectiveSampledCount()).append(" listings (total unavailable)");
				}
				if (r.medianPrice() != null) {
					sb.append(", median price ").append(formatPrice(r.medianPrice(), r.currency()));
					if (r.minPrice() != null && r.maxPrice() != null) {
						sb.append(" (range ").append(formatPrice(r.minPrice(), r.currency()))
								.append("–").append(formatPrice(r.maxPrice(), r.currency())).append(")");
					}
				}
				if (!r.sampleTitles().isEmpty()) {
					sb.append("; top listings: ").append(String.join(" | ", r.sampleTitles()));
				}
				sb.append("\n");
			}
			sb.append("\n");
		}

		if (!googleResults.isEmpty()) {
			sb.append("=== GOOGLE SEARCH (Web Demand & Related Queries) ===\n");
			for (GoogleSearchResult r : googleResults) {
				sb.append("- Google Search (").append(r.queriedAt()).append(") keyword \"").append(r.keyword()).append("\": ");
				if (r.totalResults() > 0) {
					sb.append("~").append(String.format("%,d", r.totalResults())).append(" results");
				}
				else if (r.effectiveOrganicCount() > 0) {
					sb.append(r.effectiveOrganicCount()).append(" organic results on page 1");
				}
				else {
					sb.append("related searches found");
				}
				if (!r.relatedQueries().isEmpty()) {
					sb.append("; related searches: ").append(String.join(", ", r.relatedQueries()));
				}
				if (!r.topTitles().isEmpty()) {
					sb.append("; top pages: ").append(String.join(" | ", r.topTitles()));
				}
				sb.append("\n");
			}
			sb.append("\n");
		}

		if (!trendsResults.isEmpty()) {
			sb.append("=== GOOGLE TRENDS (Relative Search Interest 0-100, NOT monthly search volume) ===\n");
			for (GoogleTrendsResult r : trendsResults) {
				sb.append("- Google Trends (").append(r.queriedAt())
						.append(r.dateRange() != null && !r.dateRange().isBlank() ? ", " + r.dateRange() : "")
						.append(") keyword \"").append(r.keyword()).append("\": ");
				if (r.insufficientData()) {
					sb.append("not enough search volume\n");
				}
				else {
					sb.append("relative interest avg ")
							.append(r.avgInterest()).append("/100, latest ").append(r.latestInterest())
							.append("/100");
						if (r.avgInterest() > 0 && r.peakInterest() > r.avgInterest()) {
							double ratio = Math.round((double) r.peakInterest() / r.avgInterest() * 10.0) / 10.0;
							sb.append(", peak ").append(String.format("%.1f", ratio)).append("\u00d7 avg");
						} else {
							sb.append(", peak ").append(r.peakInterest()).append("/100");
						}
							sb.append(" (").append(r.trendDirection()).append(")\n");
				}
			}
			sb.append("\n");
		}

		if (!missingProviders.isEmpty()) {
			sb.append("=== UNAVAILABLE / SKIPPED PROVIDERS (do NOT invent data for these) ===\n");
			for (String missing : missingProviders) {
				sb.append("- ").append(missing).append("\n");
			}
		}

		return sb.toString().trim();
	}

	public static String formatPrice(BigDecimal price, String currency) {
		String sym = "USD".equalsIgnoreCase(currency) || currency == null || currency.isBlank()
				? "$"
				: currency + " ";
		return sym + price.setScale(2, RoundingMode.HALF_UP);
	}
}

