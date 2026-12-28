package com.expnai.relay.features.trending;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.domain.entity.RelayTrendingIdea;
import com.expnai.relay.domain.repository.RelayTrendingIdeaRepository;
import com.expnai.relay.features.market.ApifyGoogleMarketClient;
import com.expnai.relay.features.market.MarketResearchPack.EtsyKeywordResult;
import com.expnai.relay.features.market.MarketResearchPack.GoogleTrendsResult;
import com.expnai.relay.features.market.MarketResearchService;
import com.expnai.relay.features.trending.TrendingIdeaLlmService.IdeaCandidate;
import com.expnai.relay.features.trending.TrendingYouTubeClient.VideoSignal;

/**
 * Refreshes and serves the shared weekly "Trending ideas" list backed by real YouTube, Etsy, and Google Trends data.
 */
@Service
public class TrendingIdeaService {

	private static final Logger log = LoggerFactory.getLogger(TrendingIdeaService.class);

	static final int ETSY_BATCH_SIZE = 3;
	static final int MIN_LISTINGS = 20;
	static final int MAX_TRENDS_LOOKUPS = 9;
	static final int TARGET_IDEAS = 6;
	static final int MIN_FIRST_LIST_IDEAS = 3;
	static final Duration REFRESH_INTERVAL = Duration.ofDays(6).plusHours(12);

	public record TrendingIdeaItem(String title, String stats) {
	}

	public record TrendingIdeasResponse(List<TrendingIdeaItem> ideas, Instant updatedAt) {
	}

	private record VerifiedIdea(
			String title,
			String keyword,
			long views,
			Integer listings,
			BigDecimal medianPrice,
			String currency,
			String trendDirection) {
	}

	private final RelayTrendingIdeaRepository repository;
	private final TrendingYouTubeClient youTubeClient;
	private final TrendingIdeaLlmService llmService;
	private final MarketResearchService marketResearchService;
	private final ApifyGoogleMarketClient apifyGoogleClient;
	private final TransactionTemplate transactionTemplate;
	private final Clock clock;
	private final AtomicBoolean running = new AtomicBoolean(false);

	@Autowired
	public TrendingIdeaService(
			RelayTrendingIdeaRepository repository,
			TrendingYouTubeClient youTubeClient,
			TrendingIdeaLlmService llmService,
			MarketResearchService marketResearchService,
			ApifyGoogleMarketClient apifyGoogleClient,
			TransactionTemplate transactionTemplate) {
		this(
				repository,
				youTubeClient,
				llmService,
				marketResearchService,
				apifyGoogleClient,
				transactionTemplate,
				Clock.systemUTC());
	}

	TrendingIdeaService(
			RelayTrendingIdeaRepository repository,
			TrendingYouTubeClient youTubeClient,
			TrendingIdeaLlmService llmService,
			MarketResearchService marketResearchService,
			ApifyGoogleMarketClient apifyGoogleClient,
			TransactionTemplate transactionTemplate,
			Clock clock) {
		this.repository = repository;
		this.youTubeClient = youTubeClient;
		this.llmService = llmService;
		this.marketResearchService = marketResearchService;
		this.apifyGoogleClient = apifyGoogleClient;
		this.transactionTemplate = transactionTemplate;
		this.clock = clock != null ? clock : Clock.systemUTC();
	}

	/** Reads the stored Trending ideas from the database only; never calls outside services. */
	public TrendingIdeasResponse getTrendingIdeas() {
		List<RelayTrendingIdea> rows = repository.findAllByOrderByRankAsc();
		if (rows.isEmpty()) {
			return new TrendingIdeasResponse(List.of(), null);
		}
		List<TrendingIdeaItem> items = rows.stream()
				.map(row -> new TrendingIdeaItem(
						row.getTitle(),
						formatStats(
								row.getViews(),
								row.getListings(),
								row.getMedianPrice(),
								row.getCurrency(),
								row.getTrendDirection())))
				.toList();
		Instant updatedAt = rows.stream()
				.map(RelayTrendingIdea::getBatchAt)
				.filter(Objects::nonNull)
				.max(Instant::compareTo)
				.orElse(null);
		return new TrendingIdeasResponse(items, updatedAt);
	}

	@EventListener(ApplicationReadyEvent.class)
	public void onApplicationReady() {
		try {
			if (repository.findTopByOrderByBatchAtDesc().isPresent()) {
				return;
			}
			Thread thread = new Thread(() -> {
				try {
					refreshIfDue();
				}
				catch (Throwable ex) {
					log.warn("Startup trending ideas refresh failed: {}", ex.getMessage());
				}
			}, "trending-ideas-startup");
			thread.setDaemon(true);
			thread.start();
		}
		catch (Throwable ex) {
			log.warn("Could not start startup trending ideas refresh: {}", ex.getMessage());
		}
	}

	/** Runs refresh only when there is no list or the newest batchAt is older than 6 days 12 hours. */
	public void refreshIfDue() {
		Optional<RelayTrendingIdea> newest = repository.findTopByOrderByBatchAtDesc();
		if (newest.isPresent() && newest.get().getBatchAt() != null) {
			Instant cutoff = clock.instant().minus(REFRESH_INTERVAL);
			if (!newest.get().getBatchAt().isBefore(cutoff)) {
				return;
			}
		}
		refresh();
	}

	public void refresh() {
		if (!running.compareAndSet(false, true)) {
			log.info("Trending ideas refresh already in progress; skipping overlapping run.");
			return;
		}
		try {
			List<String> missingSettings = new ArrayList<>();
			if (!youTubeClient.isConfigured()) {
				missingSettings.add("youtube.api.key (YOUTUBE_API_KEY)");
			}
			if (!llmService.isConfigured()) {
				missingSettings.add("GEMINI_API_KEY");
			}
			if (!missingSettings.isEmpty()) {
				log.warn("Skipping trending ideas refresh: missing required setting(s): {}",
						String.join(", ", missingSettings));
				return;
			}

			List<VideoSignal> videos = youTubeClient.fetchRecentVideos();
			if (videos.isEmpty()) {
				log.info("Trending ideas refresh: videos=0 candidates=0 etsyValid=0 trendsChecked=0 saved=0");
				return;
			}

			List<IdeaCandidate> candidates;
			try {
				candidates = llmService.generateCandidates(videos);
			}
			catch (Exception ex) {
				log.warn("Trending ideas refresh failed during Gemini generation: {}", ex.getMessage());
				return;
			}
			if (candidates.isEmpty()) {
				log.info("Trending ideas refresh: videos={} candidates=0 etsyValid=0 trendsChecked=0 saved=0",
						videos.size());
				return;
			}

			Map<String, EtsyKeywordResult> etsyByKeyword = fetchEtsyInBatches(candidates);

			List<VerifiedIdea> etsyValid = new ArrayList<>();
			for (IdeaCandidate candidate : candidates) {
				if (candidate.views() <= 0) {
					continue;
				}
				EtsyKeywordResult etsy = etsyByKeyword.get(normalizeKey(candidate.keyword()));
				if (etsy == null) {
					continue;
				}
				BigDecimal medianPrice = etsy.medianPrice();
				if (medianPrice == null || medianPrice.compareTo(BigDecimal.ZERO) <= 0) {
					continue;
				}
				Integer listings = null;
				if (etsy.hasRealCount()) {
					Integer count = etsy.activeListingsCount();
					if (count == null || count < MIN_LISTINGS) {
						continue;
					}
					listings = count;
				}
				etsyValid.add(new VerifiedIdea(
						candidate.title(),
						candidate.keyword(),
						candidate.views(),
						listings,
						medianPrice,
						etsy.currency(),
						null));
			}

			etsyValid.sort(Comparator.comparingLong(VerifiedIdea::views).reversed());

			List<VerifiedIdea> bestForTrends = etsyValid.stream()
					.limit(MAX_TRENDS_LOOKUPS)
					.toList();

			int trendsChecked = 0;
			int trendFailures = 0;
			List<VerifiedIdea> withTrends = new ArrayList<>(bestForTrends.size());
			boolean trendsEnabled = apifyGoogleClient.isConfigured();
			for (VerifiedIdea idea : bestForTrends) {
				String direction = null;
				if (trendsEnabled) {
					trendsChecked++;
					try {
						GoogleTrendsResult result = apifyGoogleClient.fetchGoogleTrends(idea.keyword());
						if (result != null && !result.insufficientData()) {
							direction = normalizeTrendDirection(result.trendDirection());
						}
					}
					catch (Exception ex) {
						trendFailures++;
					}
				}
				withTrends.add(new VerifiedIdea(
						idea.title(),
						idea.keyword(),
						idea.views(),
						idea.listings(),
						idea.medianPrice(),
						idea.currency(),
						direction));
			}
			if (trendFailures > 0) {
				log.warn("Trending ideas refresh: {} of {} Google Trends lookups failed; continuing without trend direction.",
						trendFailures, trendsChecked);
			}

			withTrends.sort(Comparator
					.comparingInt((VerifiedIdea v) -> directionRank(v.trendDirection()))
					.thenComparing(Comparator.comparingLong(VerifiedIdea::views).reversed()));

			List<VerifiedIdea> selected = withTrends.stream()
					.limit(TARGET_IDEAS)
					.toList();

			Instant batchAt = clock.instant();
			int saved = saveBatchInTransaction(selected, batchAt);

			log.info("Trending ideas refresh: videos={} candidates={} etsyValid={} trendsChecked={} selected={} saved={}",
					videos.size(), candidates.size(), etsyValid.size(), trendsChecked, selected.size(), saved);
		}
		finally {
			running.set(false);
		}
	}

	private Map<String, EtsyKeywordResult> fetchEtsyInBatches(List<IdeaCandidate> candidates) {
		Map<String, EtsyKeywordResult> results = new LinkedHashMap<>();
		for (int i = 0; i < candidates.size(); i += ETSY_BATCH_SIZE) {
			List<String> batchKeywords = candidates
					.subList(i, Math.min(i + ETSY_BATCH_SIZE, candidates.size()))
					.stream()
					.map(IdeaCandidate::keyword)
					.toList();
			Map<String, EtsyKeywordResult> batchMap = marketResearchService.searchMarketplaceKeywords(batchKeywords);
			if (batchMap != null) {
				for (Map.Entry<String, EtsyKeywordResult> entry : batchMap.entrySet()) {
					if (entry.getKey() != null && entry.getValue() != null) {
						results.put(normalizeKey(entry.getKey()), entry.getValue());
					}
				}
			}
		}
		return results;
	}

	private int saveBatchInTransaction(List<VerifiedIdea> selected, Instant batchAt) {
		Integer saved = transactionTemplate.execute(status -> {
			boolean hasPrevious = repository.count() > 0;
			if (selected.size() < TARGET_IDEAS) {
				if (hasPrevious || selected.size() < MIN_FIRST_LIST_IDEAS) {
					return 0;
				}
			}
			if (hasPrevious) {
				repository.deleteAllInBatch();
			}
			List<RelayTrendingIdea> rows = new ArrayList<>(selected.size());
			for (int i = 0; i < selected.size(); i++) {
				VerifiedIdea idea = selected.get(i);
				RelayTrendingIdea entity = new RelayTrendingIdea();
				entity.setRank(i + 1);
				entity.setTitle(idea.title());
				entity.setKeyword(idea.keyword());
				entity.setViews(idea.views());
				entity.setListings(idea.listings());
				entity.setMedianPrice(idea.medianPrice());
				entity.setCurrency(idea.currency());
				entity.setTrendDirection(idea.trendDirection());
				entity.setBatchAt(batchAt);
				rows.add(entity);
			}
			repository.saveAll(rows);
			return rows.size();
		});
		return saved != null ? saved : 0;
	}

	static String formatStats(
			long views,
			Integer listings,
			BigDecimal medianPrice,
			String currency,
			String trendDirection) {
		List<String> parts = new ArrayList<>(4);

		String dir = trendDirection != null ? trendDirection.trim().toLowerCase(Locale.ROOT) : "";
		if ("rising".equals(dir)) {
			parts.add("Searches rising");
		}
		else if ("steady".equals(dir)) {
			parts.add("Steady searches");
		}

		if (views > 0) {
			parts.add(formatViews(views));
		}

		if (listings != null) {
			parts.add(String.format(Locale.US, "%,d listings", listings));
		}

		if (medianPrice != null && currency != null && !currency.isBlank()) {
			long rounded = Math.max(1L, medianPrice.setScale(0, RoundingMode.HALF_UP).longValue());
			String normalizedCurrency = currency.trim().toUpperCase(Locale.ROOT);
			if ("USD".equals(normalizedCurrency)) {
				parts.add("usually around $" + rounded);
			}
			else {
				parts.add("usually around " + rounded + " " + normalizedCurrency);
			}
		}

		return String.join(" \u00b7 ", parts);
	}

	static String formatViews(long views) {
		if (views >= 1_000_000L) {
			long tenths = (views + 50_000L) / 100_000L;
			if (tenths % 10 == 0) {
				return (tenths / 10) + "M YouTube views";
			}
			return (tenths / 10) + "." + (tenths % 10) + "M YouTube views";
		}
		if (views >= 10_000L) {
			long thousands = (views + 500L) / 1_000L;
			if (thousands >= 1_000L) {
				return "1M YouTube views";
			}
			return thousands + "K YouTube views";
		}
		return String.format(Locale.US, "%,d YouTube views", views);
	}

	private static int directionRank(String direction) {
		if (direction == null) {
			return 1;
		}
		return switch (direction.trim().toLowerCase(Locale.ROOT)) {
			case "rising" -> 0;
			case "declining", "falling" -> 2;
			default -> 1;
		};
	}

	private static String normalizeTrendDirection(String raw) {
		if (raw == null || raw.isBlank()) {
			return null;
		}
		return switch (raw.trim().toLowerCase(Locale.ROOT)) {
			case "rising" -> "rising";
			case "steady" -> "steady";
			case "declining", "falling" -> "declining";
			default -> null;
		};
	}

	private static String normalizeKey(String raw) {
		if (raw == null) {
			return "";
		}
		return raw.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
	}
}
