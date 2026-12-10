package com.expnai.relay.features.market;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.expnai.relay.domain.entity.RelaySourceProfile;
import com.expnai.relay.features.ai.PocketLlmService.GeneratedPocket;
import com.expnai.relay.features.market.MarketResearchPack.EtsyKeywordResult;
import com.expnai.relay.features.market.MarketResearchPack.GoogleSearchResult;
import com.expnai.relay.features.market.MarketResearchPack.GoogleTrendsResult;

/**
 * Owns the server-side "Why these scores" evidence list for each pocket:
 * 1. Strips hallucinated Google / Trends / Etsy lines when those providers did not run.
 * 2. Injects deterministic bullets from the real MarketResearchPack for the pocket's closest keyword.
 * 3. Appends explicit unavailable lines for any missing provider.
 */
@Component
public class PocketEvidenceAssembler {

	private static final int MAX_EVIDENCE_LINES = 7;

	private static final Pattern GOOGLE_TRENDS_PREFIX = Pattern.compile(
			"^(?:google\\s*trends|trends)\\b.*", Pattern.CASE_INSENSITIVE);
	private static final Pattern GOOGLE_SEARCH_PREFIX = Pattern.compile(
			"^(?:google|serpapi)\\b.*", Pattern.CASE_INSENSITIVE);
	private static final Pattern ETSY_PREFIX = Pattern.compile(
			"^etsy\\b.*", Pattern.CASE_INSENSITIVE);
	private static final Pattern YOUR_SOURCES_PREFIX = Pattern.compile(
			"^your\\s+sources\\b.*", Pattern.CASE_INSENSITIVE);

	public List<String> assemble(
			GeneratedPocket pocket,
			MarketResearchPack pack,
			RelaySourceProfile profile) {
		MarketResearchPack safePack = pack != null
				? pack
				: new MarketResearchPack("", List.of(), List.of(), List.of(), List.of(), List.of());

		String pocketText = ((pocket.niche() != null ? pocket.niche() : "") + " "
				+ (pocket.h() != null ? pocket.h() : "") + " "
				+ (pocket.prob() != null ? pocket.prob() : "")).toLowerCase(Locale.ROOT);

		List<String> unavailable = safePack.userFacingUnavailable();
		int maxFactLines = Math.max(1, MAX_EVIDENCE_LINES - unavailable.size());
		Set<String> facts = new LinkedHashSet<>();

		// 1. Deterministic Etsy bullet
		if (safePack.hasEtsy()) {
			EtsyKeywordResult etsy = matchBestEtsy(safePack.etsyResults(), pocketText);
			if (etsy != null) {
				facts.add(formatEtsyBullet(etsy, safePack.queriedAt()));
			}
		}

		// 2. Deterministic Google Search bullet
		if (safePack.hasGoogle()) {
			GoogleSearchResult google = matchBestGoogle(safePack.googleResults(), pocketText);
			if (google != null) {
				facts.add(formatGoogleBullet(google, safePack.queriedAt()));
			}
		}

		// 3. Deterministic Google Trends bullet
		if (safePack.hasTrends()) {
			GoogleTrendsResult trends = matchBestTrends(safePack.trendsResults(), pocketText);
			if (trends != null) {
				facts.add(formatTrendsBullet(trends, safePack.queriedAt()));
			}
		}

		// 4. "Your sources" bullet when grounded
		String llmSourceLine = findValidLlmSourceLine(pocket.src(), pocket.grounded());
		if (llmSourceLine != null) {
			facts.add(llmSourceLine);
		}
		else if (pocket.grounded() && profile != null) {
			String profileLine = buildProfileSourceBullet(profile);
			if (profileLine != null) {
				facts.add(profileLine);
			}
		}

		// 5. Keep non-hallucinated extra LLM bullets if room remains
		if (pocket.src() != null) {
			for (String raw : pocket.src()) {
				if (facts.size() >= maxFactLines) {
					break;
				}
				if (raw == null || raw.isBlank()) {
					continue;
				}
				String trimmed = raw.trim();
				if (shouldStripLine(trimmed, safePack, pocket.grounded())) {
					continue;
				}
				// Avoid duplicating Etsy/Google/Trends prefix lines we already injected deterministically
				if (ETSY_PREFIX.matcher(trimmed).matches() && safePack.hasEtsy()) {
					continue;
				}
				if (GOOGLE_TRENDS_PREFIX.matcher(trimmed).matches() && safePack.hasTrends()) {
					continue;
				}
				if (GOOGLE_SEARCH_PREFIX.matcher(trimmed).matches() && safePack.hasGoogle()) {
					continue;
				}
				if (YOUR_SOURCES_PREFIX.matcher(trimmed).matches()) {
					continue;
				}
				facts.add(trimmed);
			}
		}

		List<String> result = new ArrayList<>();
		for (String fact : facts) {
			if (result.size() >= maxFactLines) {
				break;
			}
			result.add(fact);
		}
		result.addAll(unavailable);
		return List.copyOf(result);
	}

	static boolean shouldStripLine(String line, MarketResearchPack pack, boolean grounded) {
		if (!pack.hasTrends() && GOOGLE_TRENDS_PREFIX.matcher(line).matches()) {
			return true;
		}
		if (!pack.hasGoogle() && GOOGLE_SEARCH_PREFIX.matcher(line).matches()) {
			return true;
		}
		if (!pack.hasEtsy() && ETSY_PREFIX.matcher(line).matches()) {
			return true;
		}
		if (!grounded && YOUR_SOURCES_PREFIX.matcher(line).matches()) {
			return true;
		}
		String lower = line.toLowerCase(Locale.ROOT);
		if (!pack.hasTrends() && lower.contains("google trends")) {
			return true;
		}
		if (!pack.hasGoogle() && (lower.contains("serpapi") || lower.contains("google search"))) {
			return true;
		}
		return false;
	}

	private static String findValidLlmSourceLine(List<String> src, boolean grounded) {
		if (!grounded || src == null) {
			return null;
		}
		for (String line : src) {
			if (line != null && YOUR_SOURCES_PREFIX.matcher(line.trim()).matches()) {
				return line.trim();
			}
		}
		return null;
	}

	private static String buildProfileSourceBullet(RelaySourceProfile profile) {
		if (profile.getNiche() != null && !profile.getNiche().isBlank()) {
			String audience = profile.getAudience() != null && !profile.getAudience().isBlank()
					? " for " + profile.getAudience().trim()
					: "";
			return "Your sources: grounded in " + profile.getNiche().trim() + audience;
		}
		return null;
	}

	private static String formatEtsyBullet(EtsyKeywordResult r, String fallbackDate) {
		String date = r.queriedAt() != null && !r.queriedAt().isBlank() ? r.queriedAt() : fallbackDate;
		StringBuilder sb = new StringBuilder();
		sb.append(r.sourceLabel());
		if (date != null && !date.isBlank()) {
			sb.append(" (").append(date).append(")");
		}
		sb.append(": \"").append(r.keyword()).append("\" — ");
		if (r.hasRealCount()) {
			sb.append(String.format(Locale.US, "%,d", r.activeListingsCount()))
					.append(" active listings");
		}
		else {
			sb.append("sample of ").append(r.effectiveSampledCount()).append(" listings (total unavailable)");
		}
		if (r.medianPrice() != null) {
			sb.append(", median ").append(MarketResearchPack.formatPrice(r.medianPrice(), r.currency()));
			if (r.minPrice() != null && r.maxPrice() != null) {
				sb.append(" (range ")
						.append(MarketResearchPack.formatPrice(r.minPrice(), r.currency()))
						.append("–")
						.append(MarketResearchPack.formatPrice(r.maxPrice(), r.currency()))
						.append(")");
			}
		}
		return sb.toString();
	}

	private static String formatGoogleBullet(GoogleSearchResult r, String fallbackDate) {
		String date = r.queriedAt() != null && !r.queriedAt().isBlank() ? r.queriedAt() : fallbackDate;
		StringBuilder sb = new StringBuilder("Google Search");
		if (date != null && !date.isBlank()) {
			sb.append(" (").append(date).append(")");
		}
		sb.append(": \"").append(r.keyword()).append("\" — ");
		if (r.totalResults() > 0) {
			sb.append("~").append(String.format(Locale.US, "%,d", r.totalResults())).append(" results");
		}
		else if (r.effectiveOrganicCount() > 0) {
			sb.append(r.effectiveOrganicCount()).append(" organic results on page 1");
		}
		else {
			sb.append("related searches found");
		}
		if (r.relatedQueries() != null && !r.relatedQueries().isEmpty()) {
			String topRelated = r.relatedQueries().stream().limit(3).collect(Collectors.joining(", "));
			sb.append("; related: ").append(topRelated);
		}
		return sb.toString();
	}

	private static String formatTrendsBullet(GoogleTrendsResult r, String fallbackDate) {
		String date = r.queriedAt() != null && !r.queriedAt().isBlank() ? r.queriedAt() : fallbackDate;
		StringBuilder sb = new StringBuilder("Google Trends");
		if (date != null && !date.isBlank()) {
			sb.append(" (").append(date).append(")");
		}
		sb.append(": \"").append(r.keyword()).append("\" — ");
		if (r.insufficientData()) {
			sb.append("not enough search volume");
			return sb.toString();
		}
		sb.append("avg ")
				.append(r.avgInterest()).append("/100, latest ")
				.append(r.latestInterest()).append("/100");
		if (r.avgInterest() > 0 && r.peakInterest() > r.avgInterest()) {
			double ratio = Math.round((double) r.peakInterest() / r.avgInterest() * 10.0) / 10.0;
			sb.append(", peak ").append(String.format("%.1f", ratio)).append("× avg");
		} else {
			sb.append(", peak ").append(r.peakInterest()).append("/100");
		}
		if (r.trendDirection() != null && !r.trendDirection().isBlank()) {
			sb.append(" (").append(r.trendDirection()).append(")");
		}
		return sb.toString();
	}

	static EtsyKeywordResult matchBestEtsy(List<EtsyKeywordResult> list, String pocketText) {
		if (list == null || list.isEmpty()) {
			return null;
		}
		EtsyKeywordResult best = list.get(0);
		int bestScore = -1;
		for (EtsyKeywordResult item : list) {
			int score = keywordOverlap(item.keyword(), pocketText);
			if (score > bestScore) {
				bestScore = score;
				best = item;
			}
		}
		return best;
	}

	static GoogleSearchResult matchBestGoogle(List<GoogleSearchResult> list, String pocketText) {
		if (list == null || list.isEmpty()) {
			return null;
		}
		GoogleSearchResult best = list.get(0);
		int bestScore = -1;
		for (GoogleSearchResult item : list) {
			int score = keywordOverlap(item.keyword(), pocketText);
			if (score > bestScore) {
				bestScore = score;
				best = item;
			}
		}
		return best;
	}

	static GoogleTrendsResult matchBestTrends(List<GoogleTrendsResult> list, String pocketText) {
		if (list == null || list.isEmpty()) {
			return null;
		}
		GoogleTrendsResult best = list.get(0);
		int bestScore = -1;
		for (GoogleTrendsResult item : list) {
			int score = keywordOverlap(item.keyword(), pocketText);
			if (score > bestScore) {
				bestScore = score;
				best = item;
			}
		}
		return best;
	}

	static int keywordOverlap(String keyword, String text) {
		if (keyword == null || keyword.isBlank() || text == null || text.isBlank()) {
			return 0;
		}
		int score = 0;
		for (String token : Arrays.asList(keyword.toLowerCase(Locale.ROOT).split("\\s+"))) {
			if (token.length() >= 3 && text.contains(token)) {
				score++;
			}
		}
		return score;
	}
}

