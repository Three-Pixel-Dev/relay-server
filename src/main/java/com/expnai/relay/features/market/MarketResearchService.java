package com.expnai.relay.features.market;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.logging.RelayTrace;
import com.expnai.relay.features.market.MarketResearchPack.EtsyKeywordResult;
import com.expnai.relay.features.market.MarketResearchPack.GoogleSearchResult;
import com.expnai.relay.features.market.MarketResearchPack.GoogleTrendsResult;

import lombok.RequiredArgsConstructor;

/**
 * Orchestrates bounded-concurrency market research across Etsy marketplace (Etsy Open API v3 / Apify)
 * and Google Search + Google Trends via Apify's official actors ({@code apify/google-search-scraper}
 * and {@code apify/google-trends-scraper}).
 * <p>
 * On single-provider failure, records the missing provider and continues with remaining providers.
 * If all providers fail or are unconfigured, throws {@link BusinessRuleException}.
 */
@Service
@RequiredArgsConstructor
public class MarketResearchService {

	private static final Logger log = LoggerFactory.getLogger(MarketResearchService.class);
	private static final int MAX_CONCURRENCY = 3;

	private final EtsyListingSearchClient etsyClient;
	private final ApifyEtsySearchClient apifyClient;
	private final ApifyGoogleMarketClient apifyGoogleClient;
	private final MarketplaceKeywordCache keywordCache;

	@Value("${relay.market.marketplace-provider:auto}")
	private String marketplaceProvider;

	void setMarketplaceProvider(String marketplaceProvider) {
		this.marketplaceProvider = marketplaceProvider;
	}

	public MarketResearchPack research(List<String> keywords, Consumer<String> progressCallback) {
		List<String> cleanKeywords = keywords == null
				? List.of()
				: keywords.stream()
						.filter(k -> k != null)
						.map(k -> k.replaceAll("[\\r\\n\\u0085\\u2028\\u2029]+", " ").replaceAll("\\s+", " ").trim())
						.filter(k -> !k.isEmpty())
						.distinct()
						.limit(3)
						.toList();

		if (cleanKeywords.isEmpty()) {
			throw new BusinessRuleException("No keywords available for market research.");
		}

		RelayTrace.scrape("market research start keywords={} marketplaceProvider={} googleProvider=apify",
				cleanKeywords, normalizeMarketplaceMode(marketplaceProvider));

		String queriedAt = LocalDate.now(ZoneOffset.UTC).toString();
		List<EtsyKeywordResult> etsyResults = new CopyOnWriteArrayList<>();
		List<GoogleSearchResult> googleResults = new CopyOnWriteArrayList<>();
		List<GoogleTrendsResult> trendsResults = new CopyOnWriteArrayList<>();
		List<String> missingProviders = new CopyOnWriteArrayList<>();

		ExecutorService pool = Executors.newFixedThreadPool(MAX_CONCURRENCY);
		try {
			// 1. Etsy Marketplace (env-switched: auto | etsy | apify)
			if (progressCallback != null) {
				progressCallback.accept("Reading marketplace listings");
			}
			runMarketplacePhase(pool, cleanKeywords, etsyResults, missingProviders);

			// 2 & 3. Google Search + Google Trends via Apify actors (no SerpAPI/Playwright fallback)
			runGoogleAndTrendsPhase(pool, cleanKeywords, googleResults, trendsResults, missingProviders, progressCallback);
		}
		finally {
			pool.shutdownNow();
		}

		MarketResearchPack pack = new MarketResearchPack(
				queriedAt,
				cleanKeywords,
				List.copyOf(etsyResults),
				List.copyOf(googleResults),
				List.copyOf(trendsResults),
				List.copyOf(missingProviders));

		RelayTrace.scrape("market research done etsy={} google={} trends={} missing={}",
				etsyResults.size(), googleResults.size(), trendsResults.size(), missingProviders.size());

		if (pack.isEmpty()) {
			throw new BusinessRuleException(
					"Market research could not reach any live data provider ("
							+ String.join("; ", missingProviders)
							+ "). Check ETSY_API_KEY or APIFY_TOKEN on relay-server and press Proceed again.");
		}
		return pack;
	}

	private void runGoogleAndTrendsPhase(
			ExecutorService pool,
			List<String> cleanKeywords,
			List<GoogleSearchResult> googleResults,
			List<GoogleTrendsResult> trendsResults,
			List<String> missingProviders,
			Consumer<String> progressCallback) {
		if (progressCallback != null) {
			progressCallback.accept("Checking Google demand");
		}

		if (!apifyGoogleClient.isConfigured()) {
			missingProviders.add("Google Search via Apify (APIFY_TOKEN not configured)");
			missingProviders.add("Google Trends via Apify (APIFY_TOKEN not configured)");
			return;
		}

		AtomicReference<String> lastSearchError = new AtomicReference<>();
		List<Future<?>> googleFutures = new ArrayList<>();
		for (String kw : cleanKeywords) {
			googleFutures.add(pool.submit(() -> {
				try {
					googleResults.add(apifyGoogleClient.searchGoogle(kw));
				}
				catch (Exception ex) {
					log.warn("Apify Google Search lookup failed for '{}': {}", kw, ex.getMessage());
					lastSearchError.compareAndSet(null, ex.getMessage());
				}
			}));
		}
		awaitAll(googleFutures);
		if (googleResults.isEmpty()) {
			String detail = sanitizeProviderFailure(lastSearchError.get(), "request failed for all keywords");
			missingProviders.add("Google Search via Apify (" + detail + ")");
		}

		if (progressCallback != null) {
			progressCallback.accept("Reading Trends");
		}
		AtomicReference<String> lastTrendsError = new AtomicReference<>();
		List<Future<?>> trendsFutures = new ArrayList<>();
		for (String kw : cleanKeywords) {
			trendsFutures.add(pool.submit(() -> {
				try {
					trendsResults.add(apifyGoogleClient.fetchGoogleTrends(kw));
				}
				catch (Exception ex) {
					log.warn("Apify Google Trends lookup failed for '{}': {}", kw, ex.getMessage());
					lastTrendsError.compareAndSet(null, ex.getMessage());
				}
			}));
		}
		awaitAll(trendsFutures);
		if (trendsResults.isEmpty()) {
			String detail = sanitizeProviderFailure(lastTrendsError.get(), "no timeline data returned");
			missingProviders.add("Google Trends via Apify (" + detail + ")");
		}
	}

	private static String sanitizeProviderFailure(String raw, String fallback) {
		if (raw == null || raw.isBlank()) {
			return fallback;
		}
		String lower = raw.toLowerCase(Locale.ROOT);
		if (lower.contains("not configured")) {
			return "APIFY_TOKEN not configured";
		}
		if (lower.contains("billing") || lower.contains("credit") || lower.contains("402")) {
			return "billing or credit limit reached";
		}
		if (lower.contains("authentication") || lower.contains("401") || lower.contains("403") || lower.contains("access")) {
			return "authentication or actor access failed";
		}
		if (lower.contains("timed out") || lower.contains("timeout") || lower.contains("408") || lower.contains("504")) {
			return "request timed out";
		}
		if (lower.contains("rate limit") || lower.contains("429")) {
			return "rate limited";
		}
		if (lower.contains("no timeline") || lower.contains("no numeric timeline")) {
			return "no timeline data returned";
		}
		if (lower.contains("no usable results")) {
			return "no usable results returned";
		}
		return fallback;
	}

	/**
	 * Lightweight marketplace-only search (uses the same auto|etsy|apify provider switch)
	 * for per-format price research. Never throws if providers fail or are unconfigured.
	 */
	public Map<String, EtsyKeywordResult> searchMarketplaceKeywords(List<String> keywords) {
		List<String> cleanKeywords = keywords == null
				? List.of()
				: keywords.stream()
						.filter(k -> k != null)
						.map(k -> k.replaceAll("[\\r\\n\\u0085\\u2028\\u2029]+", " ").replaceAll("\\s+", " ").trim())
						.filter(k -> !k.isEmpty())
						.distinct()
						.limit(3)
						.toList();
		if (cleanKeywords.isEmpty()) {
			return Map.of();
		}
		List<EtsyKeywordResult> results = new CopyOnWriteArrayList<>();
		List<String> missing = new CopyOnWriteArrayList<>();
		ExecutorService pool = Executors.newFixedThreadPool(MAX_CONCURRENCY);
		try {
			runMarketplacePhase(pool, cleanKeywords, results, missing);
		}
		finally {
			pool.shutdownNow();
		}
		Map<String, EtsyKeywordResult> byKeyword = new LinkedHashMap<>();
		for (EtsyKeywordResult r : results) {
			if (r != null && r.keyword() != null) {
				byKeyword.put(r.keyword(), r);
			}
		}
		return byKeyword;
	}

	private void runMarketplacePhase(
			ExecutorService pool,
			List<String> keywords,
			List<EtsyKeywordResult> etsyResults,
			List<String> missingProviders) {
		List<String> uncachedKeywords = new ArrayList<>();
		for (String kw : keywords) {
			var cached = keywordCache.get(kw);
			if (cached.isPresent()) {
				etsyResults.add(cached.get());
			}
			else {
				uncachedKeywords.add(kw);
			}
		}
		if (uncachedKeywords.isEmpty()) {
			return;
		}

		String mode = normalizeMarketplaceMode(marketplaceProvider);

		if ("etsy".equals(mode)) {
			if (!etsyClient.isConfigured()) {
				if (etsyResults.isEmpty()) {
					missingProviders.add("Etsy Open API v3 (ETSY_API_KEY not configured)");
				}
				return;
			}
			List<String> failed = runEtsyQueries(pool, uncachedKeywords, etsyResults);
			if (etsyResults.isEmpty() && !failed.isEmpty()) {
				missingProviders.add("Etsy Open API v3 (request failed for all keywords)");
			}
			return;
		}

		if ("apify".equals(mode)) {
			if (!apifyClient.isConfigured()) {
				if (etsyResults.isEmpty()) {
					missingProviders.add("Etsy marketplace (not configured)");
				}
				return;
			}
			runApifyQueries(pool, uncachedKeywords, etsyResults);
			if (etsyResults.isEmpty()) {
				missingProviders.add("Etsy marketplace (request failed for all keywords)");
			}
			return;
		}

		// mode == "auto": try Etsy Open API first, fall back to Apify when unconfigured or per failed keyword
		boolean etsyReady = etsyClient.isConfigured();
		boolean apifyReady = apifyClient.isConfigured();
		if (!etsyReady && !apifyReady) {
			if (etsyResults.isEmpty()) {
				missingProviders.add("Etsy marketplace (not configured)");
			}
			return;
		}

		List<String> fallbackKeywords;
		if (etsyReady) {
			fallbackKeywords = runEtsyQueries(pool, uncachedKeywords, etsyResults);
		}
		else {
			fallbackKeywords = uncachedKeywords;
		}

		if (!fallbackKeywords.isEmpty() && apifyReady) {
			runApifyQueries(pool, fallbackKeywords, etsyResults);
		}

		if (etsyResults.isEmpty()) {
			missingProviders.add("Etsy marketplace (request failed for all keywords)");
		}
	}

	private List<String> runEtsyQueries(
			ExecutorService pool,
			List<String> keywords,
			List<EtsyKeywordResult> etsyResults) {
		List<String> failed = new CopyOnWriteArrayList<>();
		List<Future<?>> futures = new ArrayList<>();
		for (String kw : keywords) {
			futures.add(pool.submit(() -> {
				try {
					EtsyKeywordResult res = etsyClient.searchActiveListings(kw);
					keywordCache.put(kw, res);
					etsyResults.add(res);
				}
				catch (Exception ex) {
					log.warn("Etsy Open API lookup failed for '{}': {}", kw, ex.getMessage());
					failed.add(kw);
				}
			}));
		}
		awaitAll(futures);
		return List.copyOf(failed);
	}

	private void runApifyQueries(
			ExecutorService pool,
			List<String> keywords,
			List<EtsyKeywordResult> etsyResults) {
		List<Future<?>> futures = new ArrayList<>();
		for (String kw : keywords) {
			futures.add(pool.submit(() -> {
				try {
					EtsyKeywordResult res = apifyClient.searchActiveListings(kw);
					keywordCache.put(kw, res);
					etsyResults.add(res);
				}
				catch (Exception ex) {
					log.warn("Apify Etsy lookup failed for '{}': {}", kw, ex.getMessage());
				}
			}));
		}
		awaitAll(futures);
	}

	private String normalizeMarketplaceMode(String raw) {
		if (raw == null || raw.isBlank()) {
			return "auto";
		}
		String lower = raw.trim().toLowerCase(Locale.ROOT);
		if ("etsy".equals(lower) || "apify".equals(lower) || "auto".equals(lower)) {
			return lower;
		}
		return "auto";
	}

	private void awaitAll(List<Future<?>> futures) {
		for (Future<?> f : futures) {
			try {
				f.get();
			}
			catch (Exception ignored) {
			}
		}
	}
}

