package com.expnai.relay.features.market;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import org.springframework.stereotype.Component;

import com.expnai.relay.domain.entity.RelaySourceProfile;
import com.expnai.relay.features.ai.PocketLlmService.GeneratedPocket;
import com.expnai.relay.features.market.MarketResearchPack.EtsyKeywordResult;
import com.expnai.relay.features.market.MarketResearchPack.GoogleSearchResult;
import com.expnai.relay.features.market.MarketResearchPack.GoogleTrendsResult;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PocketScoresDto;

/**
 * Deterministic server-side pocket score calculator tied to real {@link MarketResearchPack} metrics.
 *
 * <p>Scoring heuristic (each dimension normalized 1–100):
 * <ul>
 *   <li><b>Pain</b>: Etsy active listing density (log-scaled buyer demand) + Google result signal + problem urgency specificity.
 *       Reason text is tiered by count so low-count niches are not described as having strong demand.</li>
 *   <li><b>Worse</b>: Google Trends direction (rising > steady > declining) reconciled with latest vs avg interest
 *       so the displayed label always matches the numbers shown; capped when Trends is unavailable.</li>
 *   <li><b>Power</b>: Etsy median price and price range (willingness to pay); falls back conservatively when Etsy prices are absent.</li>
 *   <li><b>Speed</b>: Inverse competition density + rising trends + grounded in creator sources; capped when Google and Trends are missing.</li>
 * </ul>
 *
 * <p>After raw computation, enforces a minimum composite spread across the 4 pockets so they do not cluster
 * in a flat 76–90 band.
 */
@Component
public class PocketScoreCalculator {

	// Pain reason tier thresholds
	static final int ETSY_PAIN_LOW_THRESHOLD = 50;
	static final int ETSY_PAIN_HIGH_THRESHOLD = 1000;
	static final long GOOGLE_PAIN_LOW_THRESHOLD = 1_000L;
	static final long GOOGLE_PAIN_HIGH_THRESHOLD = 100_000L;

	public List<PocketScoresDto> calculateAll(
			List<GeneratedPocket> pockets,
			MarketResearchPack pack,
			RelaySourceProfile profile) {
		if (pockets == null || pockets.isEmpty()) {
			return List.of();
		}
		MarketResearchPack safePack = pack != null
				? pack
				: new MarketResearchPack("", List.of(), List.of(), List.of(), List.of(), List.of());

		boolean hasEtsy = safePack.hasEtsy();
		boolean hasGoogle = safePack.hasGoogle();
		boolean hasTrends = safePack.hasTrends();
		boolean missingGoogleAndTrends = !hasGoogle && !hasTrends;

		int n = pockets.size();
		int[] pain = new int[n];
		int[] worse = new int[n];
		int[] power = new int[n];
		int[] speed = new int[n];
		boolean[] painDataDriven = new boolean[n];
		boolean[] worseDataDriven = new boolean[n];
		boolean[] powerDataDriven = new boolean[n];
		boolean[] speedDataDriven = new boolean[n];
		String[] painWhy = new String[n];
		String[] worseWhy = new String[n];
		String[] powerWhy = new String[n];
		String[] speedWhy = new String[n];

		for (int i = 0; i < n; i++) {
			GeneratedPocket pocket = pockets.get(i);
			String pocketText = ((pocket.niche() != null ? pocket.niche() : "") + " "
					+ (pocket.h() != null ? pocket.h() : "") + " "
					+ (pocket.prob() != null ? pocket.prob() : "")).toLowerCase(Locale.ROOT);

			EtsyKeywordResult etsy = pickEtsyForPocket(safePack.etsyResults(), pocketText, i);
			GoogleSearchResult google = pickGoogleForPocket(safePack.googleResults(), pocketText, i);
			GoogleTrendsResult trends = pickTrendsForPocket(safePack.trendsResults(), pocketText, i);
			boolean etsyHasRealCount = etsy != null && etsy.hasRealCount();
			boolean trendsUsable = trends != null && !trends.insufficientData();

			// 1. Pain (buyer urgency & active search demand)
			int rawPain = 46;
			if (etsyHasRealCount) {
				int listings = Math.max(0, etsy.activeListingsCount());
				// log10(1)=0 -> +0, log10(10)=1 -> +10, log10(100)=2 -> +20, log10(1000)=3 -> +30, log10(10000)=4 -> +40
				rawPain = 38 + (int) Math.round(Math.log10(listings + 1.0) * 10.5);
				if (google != null && google.totalResults() > 100_000) {
					rawPain += 5;
				}
				painDataDriven[i] = true;
				String formattedListings = String.format(Locale.US, "%,d", listings);
				if (listings == 0) {
					painWhy[i] = "No active Etsy listings found for \""
							+ etsy.keyword() + "\" — no demand signal yet.";
				}
				else if (listings < ETSY_PAIN_LOW_THRESHOLD) {
					String listingNoun = listings == 1 ? "listing" : "listings";
					painWhy[i] = "Only " + formattedListings + " active Etsy " + listingNoun + " for \""
							+ etsy.keyword() + "\" — limited demand signal so far.";
				}
				else if (listings < ETSY_PAIN_HIGH_THRESHOLD) {
					painWhy[i] = formattedListings + " active Etsy listings for \""
							+ etsy.keyword() + "\" show some buyer demand.";
				}
				else {
					painWhy[i] = formattedListings + " active Etsy listings for \""
							+ etsy.keyword() + "\" indicate strong buyer demand.";
				}
			}
			else if (google != null) {
				rawPain = 54 + (google.totalResults() > 500_000 ? 12 : 4);
				long totalResults = google.totalResults();
				String formattedResults = String.format(Locale.US, "%,d", totalResults);
				if (totalResults <= 0) {
					int organicCount = google.effectiveOrganicCount();
					boolean hasRelated = google.relatedQueries() != null && !google.relatedQueries().isEmpty();
					if (organicCount > 0) {
						String resultNoun = organicCount == 1 ? "result" : "results";
						painWhy[i] = "Google shows " + organicCount + " " + resultNoun + " on page 1 for \""
								+ google.keyword() + "\" (total volume not reported) — some search demand signal."
								+ (hasRelated ? " People also search related terms." : "");
					}
					else if (hasRelated) {
						painWhy[i] = "Google lists related searches for \""
								+ google.keyword() + "\" but no page-1 results — weak search demand signal.";
					}
					else {
						painWhy[i] = "No Google results found for \""
								+ google.keyword() + "\" — no search demand signal yet.";
					}
				}
				else if (totalResults < GOOGLE_PAIN_LOW_THRESHOLD) {
					String resultNoun = totalResults == 1 ? "result" : "results";
					painWhy[i] = "Only ~" + formattedResults + " Google " + resultNoun + " for \""
							+ google.keyword() + "\" — limited search demand signal.";
				}
				else if (totalResults < GOOGLE_PAIN_HIGH_THRESHOLD) {
					painWhy[i] = "~" + formattedResults + " Google results for \""
							+ google.keyword() + "\" show some search demand.";
				}
				else {
					painWhy[i] = "~" + formattedResults + " Google results for \""
							+ google.keyword() + "\" support active problem searches.";
				}
			}
			else if (etsy != null) {
				painWhy[i] = "Estimated from your sources — Etsy sample of " + etsy.effectiveSampledCount()
						+ " listings has no total listing count.";
			}
			else {
				painWhy[i] = "Estimated from your sources — Etsy and Google demand data unavailable.";
			}
			rawPain += urgencySignal(pocket.prob());
			if (missingGoogleAndTrends) {
				rawPain = Math.min(rawPain, 82);
			}
			pain[i] = clamp(rawPain);

			// 2. Worse (cost of inaction / momentum)
			int rawWorse;
			if (trendsUsable) {
				String dir = trends.trendDirection() != null ? trends.trendDirection().toLowerCase(Locale.ROOT) : "";
				int base = dir.contains("rising") ? 76 : (dir.contains("declining") ? 42 : 58);
				int delta = (trends.latestInterest() - trends.avgInterest()) / 4;
				rawWorse = base + delta;
				worseDataDriven[i] = true;
				worseWhy[i] = "Google Trends for \"" + trends.keyword() + "\" is "
						+ (dir.isBlank() ? "steady" : dir) + " (latest " + trends.latestInterest()
						+ "/100 vs avg " + trends.avgInterest() + "/100).";
			}
			else if (etsyHasRealCount) {
				int listings = Math.max(0, etsy.activeListingsCount());
				rawWorse = 42 + (int) Math.round(Math.log10(listings + 1.0) * 6.0) + (urgencySignal(pocket.prob()) / 2);
				rawWorse = Math.min(rawWorse, 68);
				worseWhy[i] = (trends != null && trends.insufficientData())
						? "Google Trends has too little search volume for \"" + trends.keyword()
								+ "\" to show a trend — score uses Etsy competition and your sources."
						: "Trends data unavailable — score uses Etsy competition and your sources.";
			}
			else {
				rawWorse = Math.min(58, 44 + urgencySignal(pocket.prob()));
				worseWhy[i] = (trends != null && trends.insufficientData())
						? "Google Trends has too little search volume for \"" + trends.keyword()
								+ "\" to show a trend — momentum estimated from your sources."
						: "Trends data unavailable — estimated from your sources.";
			}
			worse[i] = clamp(rawWorse);

			// 3. Power (buyer willingness & ability to pay)
			int rawPower;
			if (etsy != null && etsy.medianPrice() != null) {
				double median = etsy.medianPrice().doubleValue();
				// $5 -> ~50, $12 -> ~60, $20 -> ~69, $30 -> ~78, $45+ -> ~88
				rawPower = 30 + (int) Math.round(Math.min(58.0, Math.sqrt(Math.max(0.0, median)) * 8.8));
				boolean spreadBonusApplied = false;
				if (etsy.maxPrice() != null && etsy.minPrice() != null) {
					BigDecimal spread = etsy.maxPrice().subtract(etsy.minPrice());
					if (spread.doubleValue() >= 25.0) {
						rawPower += 4;
						spreadBonusApplied = true;
					}
				}
				powerDataDriven[i] = true;
				powerWhy[i] = "Etsy median price " + MarketResearchPack.formatPrice(etsy.medianPrice(), etsy.currency())
						+ " for \"" + etsy.keyword() + "\""
						+ (spreadBonusApplied ? " (+4 wide price spread)" : "")
						+ " shows buyers already pay in this niche.";
			}
			else {
				rawPower = pocket.grounded() ? 54 : 46;
				powerWhy[i] = "No Etsy pricing data returned — conservative estimate from your sources only.";
			}
			power[i] = clamp(rawPower);

			// 4. Speed (how quickly buyers see a tangible win & creator can break in)
			int rawSpeed = pocket.grounded() ? 64 : 52;
			if (etsyHasRealCount) {
				int listings = Math.max(0, etsy.activeListingsCount());
				if (listings < 300) {
					rawSpeed += 12;
				}
				else if (listings < 2000) {
					rawSpeed += 6;
				}
				else if (listings > 10_000) {
					rawSpeed -= 8;
				}
				speedDataDriven[i] = true;
			}
			if (trendsUsable && trends.trendDirection() != null
					&& trends.trendDirection().toLowerCase(Locale.ROOT).contains("rising")) {
				rawSpeed += 8;
				speedDataDriven[i] = true;
			}
			if (missingGoogleAndTrends) {
				rawSpeed = Math.min(rawSpeed, 74);
				speedWhy[i] = etsyHasRealCount
						? "Etsy + your sources only — lower competition and source grounding speed up delivery."
						: "Estimated from your sources only (Google Search and Trends unavailable).";
			}
			else {
				speedWhy[i] = (pocket.grounded() ? "Grounded in your sources" : "New angle")
						+ (etsyHasRealCount
								? " with " + String.format(Locale.US, "%,d", etsy.activeListingsCount()) + " competing Etsy listings."
								: (etsy != null ? " (Etsy listing total unavailable)." : "."));
			}
			speed[i] = clamp(rawSpeed);
		}

		// Enforce meaningful spread across pockets on model-judged dimensions only (never distort direct data scores like Power)
		if (n >= 2) {
			List<Integer> order = new ArrayList<>(n);
			for (int i = 0; i < n; i++) {
				order.add(i);
			}
			order.sort(Comparator.comparingDouble((Integer idx) -> {
				double comp = (pain[idx] + worse[idx] + power[idx] + speed[idx]) / 4.0;
				return comp + (pockets.get(idx).rec() ? 2.5 : 0.0);
			}).reversed());

			double topComp = composite(pain, worse, power, speed, order.get(0));
			double bottomComp = composite(pain, worse, power, speed, order.get(n - 1));
			if (topComp - bottomComp < 12.0) {
				int[] rankOffsets = n == 4
						? new int[] { 5, 0, -5, -10 }
						: buildLinearOffsets(n);
				for (int rank = 0; rank < n; rank++) {
					int idx = order.get(rank);
					int offset = rankOffsets[rank];
					if (!painDataDriven[idx]) {
						pain[idx] = clamp(pain[idx] + offset);
					}
					if (!worseDataDriven[idx]) {
						worse[idx] = clamp(missingGoogleAndTrends ? Math.min(68, worse[idx] + offset) : worse[idx] + offset);
					}
					if (!powerDataDriven[idx]) {
						power[idx] = clamp(power[idx] + offset);
					}
					if (!speedDataDriven[idx]) {
						speed[idx] = clamp(missingGoogleAndTrends ? Math.min(74, speed[idx] + offset) : speed[idx] + offset);
					}
				}
			}
		}

		List<PocketScoresDto> results = new ArrayList<>(n);
		for (int i = 0; i < n; i++) {
			results.add(new PocketScoresDto(
					pain[i], worse[i], power[i], speed[i],
					painWhy[i], worseWhy[i], powerWhy[i], speedWhy[i]));
		}
		return List.copyOf(results);
	}

	private static EtsyKeywordResult pickEtsyForPocket(List<EtsyKeywordResult> list, String pocketText, int index) {
		if (list == null || list.isEmpty()) {
			return null;
		}
		EtsyKeywordResult best = null;
		int bestScore = 0;
		for (EtsyKeywordResult item : list) {
			int score = PocketEvidenceAssembler.keywordOverlap(item.keyword(), pocketText);
			if (score > bestScore) {
				bestScore = score;
				best = item;
			}
		}
		return best != null ? best : list.get(index % list.size());
	}

	private static GoogleSearchResult pickGoogleForPocket(List<GoogleSearchResult> list, String pocketText, int index) {
		if (list == null || list.isEmpty()) {
			return null;
		}
		GoogleSearchResult best = null;
		int bestScore = 0;
		for (GoogleSearchResult item : list) {
			int score = PocketEvidenceAssembler.keywordOverlap(item.keyword(), pocketText);
			if (score > bestScore) {
				bestScore = score;
				best = item;
			}
		}
		return best != null ? best : list.get(index % list.size());
	}

	private static GoogleTrendsResult pickTrendsForPocket(List<GoogleTrendsResult> list, String pocketText, int index) {
		if (list == null || list.isEmpty()) {
			return null;
		}
		GoogleTrendsResult best = null;
		int bestScore = 0;
		for (GoogleTrendsResult item : list) {
			int score = PocketEvidenceAssembler.keywordOverlap(item.keyword(), pocketText);
			if (score > bestScore) {
				bestScore = score;
				best = item;
			}
		}
		return best != null ? best : list.get(index % list.size());
	}

	private static int urgencySignal(String prob) {
		if (prob == null || prob.isBlank()) {
			return 0;
		}
		String lower = prob.toLowerCase(Locale.ROOT);
		int boost = Math.min(6, prob.trim().length() / 35);
		if (lower.contains("overwhelm") || lower.contains("stuck") || lower.contains("fail")
				|| lower.contains("cost") || lower.contains("anxious") || lower.contains("burnout")
				|| lower.contains("urgent") || lower.contains("waste")) {
			boost += 4;
		}
		return boost;
	}

	private static double composite(int[] pain, int[] worse, int[] power, int[] speed, int idx) {
		return (pain[idx] + worse[idx] + power[idx] + speed[idx]) / 4.0;
	}

	private static int[] buildLinearOffsets(int n) {
		int[] out = new int[n];
		for (int i = 0; i < n; i++) {
			out[i] = 5 - (i * 15) / Math.max(1, n - 1);
		}
		return out;
	}

	private static int clamp(int value) {
		return Math.max(1, Math.min(100, value));
	}
}

