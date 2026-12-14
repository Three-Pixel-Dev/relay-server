package com.expnai.relay.features.distribute.seo;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.features.market.ApifyGoogleMarketClient;
import com.expnai.relay.features.market.MarketResearchPack.GoogleTrendsResult;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Caches Google Trends interest (0–100) for the Marketplace search channel.
 * Apify runs outside the database transaction so a slow lookup does not hold a connection.
 */
@Service
public class SeoSearchInterestWorker {

	private static final Logger log = LoggerFactory.getLogger(SeoSearchInterestWorker.class);

	static final Duration FRESH_FOR = Duration.ofHours(24);
	static final Duration ATTEMPT_LOCK = Duration.ofMinutes(3);
	private static final int MAX_ERROR_CHARS = 180;

	private final RelayChannelRepository channelRepository;
	private final RelayBrandRepository brandRepository;
	private final ApifyGoogleMarketClient apifyGoogleMarketClient;
	private final ObjectMapper objectMapper;
	private final TransactionTemplate transactionTemplate;
	private final ConcurrentHashMap<Long, Boolean> inFlight = new ConcurrentHashMap<>();

	public SeoSearchInterestWorker(
			RelayChannelRepository channelRepository,
			RelayBrandRepository brandRepository,
			ApifyGoogleMarketClient apifyGoogleMarketClient,
			ObjectMapper objectMapper,
			TransactionTemplate transactionTemplate) {
		this.channelRepository = channelRepository;
		this.brandRepository = brandRepository;
		this.apifyGoogleMarketClient = apifyGoogleMarketClient;
		this.objectMapper = objectMapper;
		this.transactionTemplate = transactionTemplate;
	}

	@Async("relayIngestionTaskExecutor")
	public void refreshIfStale(Long productId) {
		if (productId == null) {
			return;
		}
		if (inFlight.putIfAbsent(productId, Boolean.TRUE) != null) {
			return;
		}
		try {
			Long channelId = transactionTemplate.execute(status -> claimIfStale(productId));
			if (channelId == null) {
				return;
			}
			try {
				String keyword = transactionTemplate.execute(status -> keywordFor(channelId));
				if (keyword == null || keyword.isBlank()) {
					throw new IllegalStateException("No title to look up on Google Trends");
				}
				GoogleTrendsResult result = null;
				String usedKeyword = null;
				Exception noTimeline = null;
				for (String query : trendQueries(keyword)) {
					try {
						GoogleTrendsResult got = apifyGoogleMarketClient.fetchGoogleTrends(query);
						if (got != null && !got.insufficientData()) {
							result = got;
							usedKeyword = query;
							break;
						}
						if (result == null) {
							result = got;
							usedKeyword = query;
						}
					}
					catch (RuntimeException ex) {
						if (!isEmptyTimeline(ex)) {
							throw ex;
						}
						noTimeline = ex;
					}
				}
				if (result == null) {
					String fallback = trendQueries(keyword).get(0);
					result = new GoogleTrendsResult(fallback, 0, 0, 0, "steady", "", "", false);
					usedKeyword = fallback;
					log.info("Google Trends has no history for productId={} keyword='{}': {}",
							productId, fallback, noTimeline != null ? noTimeline.getMessage() : "empty");
				}
				final GoogleTrendsResult storedResult = result;
				final String storedKeyword = usedKeyword;
				transactionTemplate.executeWithoutResult(status -> storeSuccess(channelId, storedKeyword, storedResult));
			}
			catch (Exception ex) {
				log.warn("Marketplace search Trends refresh failed productId={}: {}", productId, ex.getMessage());
				transactionTemplate.executeWithoutResult(status -> storeFailure(channelId, ex));
			}
		}
		finally {
			inFlight.remove(productId);
		}
	}

	/**
	 * Marks an in-flight attempt and returns the SEO channel id when a lookup should run.
	 * Returns null when the channel is off, a lookup is already in flight, or the cache is fresh.
	 */
	Long claimIfStale(Long productId) {
		RelayChannel channel = channelRepository
				.findByProductIdAndChannelTypeIgnoreCase(productId, "seo")
				.orElse(null);
		if (channel == null || !channel.isEnabled() || channel.getId() == null) {
			return null;
		}
		Map<String, Object> settings = readSettings(channel.getSettingsJson());
		Instant now = Instant.now();
		Instant attempt = parseInstant(settings.get("searchInterestAttemptAt"));
		if (attempt != null && attempt.isAfter(now.minus(ATTEMPT_LOCK))) {
			return null;
		}
		if (interestScore(settings.get("searchInterest")) != null) {
			Instant fetched = parseInstant(settings.get("searchInterestAt"));
			if (fetched != null && fetched.isAfter(now.minus(FRESH_FOR))) {
				return null;
			}
		}
		settings.put("searchInterestAttemptAt", now.toString());
		channel.setSettingsJson(writeSettings(settings));
		channelRepository.save(channel);
		return channel.getId();
	}

	String keywordFor(Long channelId) {
		RelayChannel channel = channelRepository.findById(channelId).orElse(null);
		if (channel == null) {
			return null;
		}
		return resolveKeyword(channel);
	}

	void storeSuccess(Long channelId, String keyword, GoogleTrendsResult result) {
		RelayChannel channel = channelRepository.findById(channelId).orElse(null);
		if (channel == null || result == null) {
			return;
		}
		int latest = result.latestInterest();
		Map<String, Object> settings = readSettings(channel.getSettingsJson());
		if (latest < 0 || latest > 100) {
			settings.put("searchInterestError", "Google Trends interest was outside 0–100");
			channel.setSettingsJson(writeSettings(settings));
			channelRepository.save(channel);
			return;
		}
		settings.put("searchInterest", latest);
		settings.put("searchInterestDirection", directionOrSteady(result.trendDirection()));
		settings.put("searchInterestKeyword", keyword);
		settings.put("searchInterestAt", Instant.now().toString());
		settings.remove("searchInterestError");
		channel.setSettingsJson(writeSettings(settings));
		channelRepository.save(channel);
	}

	void storeFailure(Long channelId, Exception ex) {
		RelayChannel channel = channelRepository.findById(channelId).orElse(null);
		if (channel == null) {
			return;
		}
		Map<String, Object> settings = readSettings(channel.getSettingsJson());
		settings.put("searchInterestError", shortError(ex));
		channel.setSettingsJson(writeSettings(settings));
		channelRepository.save(channel);
	}

	String resolveKeyword(RelayChannel channel) {
		Map<String, Object> settings = readSettings(channel.getSettingsJson());
		String fromVariants = activeTitle(settings.get("titleVariants"));
		if (fromVariants != null) {
			return fromVariants;
		}
		RelayProduct product = channel.getProduct();
		Long productId = product != null ? product.getId() : null;
		if (productId != null) {
			String brandTitle = brandRepository.findByProductId(productId)
					.map(RelayBrand::getTitle)
					.map(String::trim)
					.filter(title -> !title.isEmpty())
					.orElse(null);
			if (brandTitle != null) {
				return brandTitle;
			}
		}
		if (product != null && product.getName() != null && !product.getName().isBlank()) {
			return product.getName().trim();
		}
		return "Product";
	}

	static List<String> trendQueries(String title) {
		String cleaned = title == null ? "" : title.trim().replaceAll("\\s+", " ");
		if (cleaned.length() > 80) {
			cleaned = cleaned.substring(0, 80).trim();
		}
		List<String> queries = new ArrayList<>();
		if (!cleaned.isBlank()) {
			queries.add(cleaned);
		}
		if (cleaned.split(" ").length > 4) {
			String topical = topicalPhrase(cleaned);
			if (!topical.isBlank() && !topical.equalsIgnoreCase(cleaned)) {
				queries.add(topical);
			}
		}
		if (queries.isEmpty()) {
			queries.add("product");
		}
		return queries;
	}

	private static String topicalPhrase(String cleaned) {
		List<String> content = new ArrayList<>();
		for (String word : cleaned.split(" ")) {
			String lower = word.toLowerCase(Locale.ROOT).replaceAll("^[^a-z0-9]+|[^a-z0-9]+$", "");
			if (lower.length() < 3 || STOP_WORDS.contains(lower)) {
				continue;
			}
			content.add(word.replaceAll("^[^A-Za-z0-9]+|[^A-Za-z0-9]+$", ""));
		}
		if (content.isEmpty()) {
			return "";
		}
		if (content.size() > 3) {
			content = content.subList(content.size() - 3, content.size());
		}
		return String.join(" ", content);
	}

	private static boolean isEmptyTimeline(RuntimeException ex) {
		String message = ex.getMessage() == null ? "" : ex.getMessage().toLowerCase(Locale.ROOT);
		return message.contains("no timeline") || message.contains("no numeric timeline");
	}

	private static final java.util.Set<String> STOP_WORDS = java.util.Set.of(
			"the", "a", "an", "to", "for", "of", "and", "or", "in", "on", "with", "your", "my",
			"help", "without", "under", "from", "that", "this", "into", "over");

	@SuppressWarnings("unchecked")
	private static String activeTitle(Object raw) {
		if (!(raw instanceof List<?> list)) {
			return null;
		}
		String first = null;
		for (Object item : list) {
			if (!(item instanceof Map<?, ?> map)) {
				continue;
			}
			Object titleRaw = map.get("title");
			String title = titleRaw instanceof String text ? text.trim() : "";
			if (title.isEmpty()) {
				continue;
			}
			if (first == null) {
				first = title;
			}
			if (Boolean.TRUE.equals(map.get("active")) || "true".equalsIgnoreCase(String.valueOf(map.get("active")))) {
				return title;
			}
		}
		return first;
	}

	private Map<String, Object> readSettings(String json) {
		if (json == null || json.isBlank()) {
			return new LinkedHashMap<>();
		}
		try {
			Map<String, Object> parsed = objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {
			});
			return parsed != null ? new LinkedHashMap<>(parsed) : new LinkedHashMap<>();
		}
		catch (Exception ex) {
			return new LinkedHashMap<>();
		}
	}

	private String writeSettings(Map<String, Object> settings) {
		try {
			return objectMapper.writeValueAsString(settings);
		}
		catch (Exception ex) {
			throw new IllegalStateException("Could not store Marketplace search Trends settings", ex);
		}
	}

	private static Integer interestScore(Object value) {
		if (!(value instanceof Number number)) {
			return null;
		}
		int score = number.intValue();
		return (score >= 0 && score <= 100) ? score : null;
	}

	private static Instant parseInstant(Object value) {
		if (!(value instanceof String text) || text.isBlank()) {
			return null;
		}
		try {
			return Instant.parse(text.trim());
		}
		catch (Exception ex) {
			return null;
		}
	}

	private static String directionOrSteady(String raw) {
		if (raw == null) {
			return "steady";
		}
		String trimmed = raw.trim().toLowerCase(Locale.ROOT);
		return switch (trimmed) {
			case "rising", "steady", "declining" -> trimmed;
			default -> "steady";
		};
	}

	private static String shortError(Exception ex) {
		String message = ex != null ? ex.getMessage() : null;
		if (message == null || message.isBlank()) {
			return "Google Trends unavailable";
		}
		String trimmed = message.trim().replaceAll("\\s+", " ");
		if (trimmed.length() > MAX_ERROR_CHARS) {
			return trimmed.substring(0, MAX_ERROR_CHARS);
		}
		return trimmed;
	}
}
