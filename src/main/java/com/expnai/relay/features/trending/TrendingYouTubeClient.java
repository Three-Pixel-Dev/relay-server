package com.expnai.relay.features.trending;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.jsoup.parser.Parser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Fetches recent high-view YouTube videos across fixed seed areas using the server's YouTube Data API v3 key.
 * Sends the API key strictly in the {@code X-Goog-Api-Key} header (never in URLs or logs).
 */
@Service
public class TrendingYouTubeClient {

	private static final Logger log = LoggerFactory.getLogger(TrendingYouTubeClient.class);

	static final String DEFAULT_BASE_URL = "https://www.googleapis.com/youtube/v3";
	static final int SEARCH_MAX_RESULTS = 25;
	static final int VIDEOS_BATCH_SIZE = 50;
	static final int LOOKBACK_DAYS = 30;
	private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(10);
	private static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(20);

	static final List<SeedSearch> DEFAULT_SEEDS = List.of(
			new SeedSearch("home organisation", "home organization declutter routine"),
			new SeedSearch("budgeting", "budgeting personal finance tracker"),
			new SeedSearch("pet training", "dog cat pet training tips"),
			new SeedSearch("parenting", "parenting toddler routine tips"),
			new SeedSearch("study skills", "study skills note taking exam prep"),
			new SeedSearch("weddings", "wedding planning checklist budget"),
			new SeedSearch("small business", "small business bookkeeping workflow"),
			new SeedSearch("crafts", "crochet sewing knitting craft tutorial"),
			new SeedSearch("gardening", "vegetable gardening raised bed beginner"),
			new SeedSearch("meal planning", "weekly meal prep planning budget"),
			new SeedSearch("productivity", "notion planner productivity habits"),
			new SeedSearch("travel planning", "travel itinerary packing checklist")
	);

	public record SeedSearch(String area, String query) {
	}

	public record VideoSignal(String title, long views, String area) {
	}

	private final ObjectMapper objectMapper;
	private final String baseUrl;
	private final String apiKey;
	private final List<SeedSearch> seeds;
	private final Duration requestTimeout;
	private final HttpClient httpClient;

	@Autowired
	public TrendingYouTubeClient(
			ObjectMapper objectMapper,
			@Value("${youtube.api.key:}") String apiKey) {
		this(
				objectMapper,
				DEFAULT_BASE_URL,
				apiKey,
				DEFAULT_SEEDS,
				DEFAULT_REQUEST_TIMEOUT,
				HttpClient.newBuilder()
						.connectTimeout(DEFAULT_CONNECT_TIMEOUT)
						.build());
	}

	TrendingYouTubeClient(
			ObjectMapper objectMapper,
			String baseUrl,
			String apiKey,
			List<SeedSearch> seeds,
			Duration requestTimeout,
			HttpClient httpClient) {
		this.objectMapper = objectMapper;
		String normalizedBase = (baseUrl != null && !baseUrl.isBlank()) ? baseUrl.trim() : DEFAULT_BASE_URL;
		this.baseUrl = normalizedBase.endsWith("/")
				? normalizedBase.substring(0, normalizedBase.length() - 1)
				: normalizedBase;
		this.apiKey = apiKey != null ? apiKey.trim() : "";
		this.seeds = seeds != null && !seeds.isEmpty() ? List.copyOf(seeds) : DEFAULT_SEEDS;
		this.requestTimeout = requestTimeout != null ? requestTimeout : DEFAULT_REQUEST_TIMEOUT;
		this.httpClient = httpClient != null
				? httpClient
				: HttpClient.newBuilder().connectTimeout(DEFAULT_CONNECT_TIMEOUT).build();
	}

	public boolean isConfigured() {
		return !apiKey.isBlank();
	}

	public List<VideoSignal> fetchRecentVideos() {
		if (!isConfigured()) {
			return List.of();
		}

		String publishedAfter = Instant.now()
				.minus(Duration.ofDays(LOOKBACK_DAYS))
				.truncatedTo(ChronoUnit.SECONDS)
				.toString();

		Map<String, String> videoIdToArea = new LinkedHashMap<>();
		for (SeedSearch seed : seeds) {
			try {
				List<String> ids = searchVideoIds(seed.query(), publishedAfter);
				for (String id : ids) {
					videoIdToArea.putIfAbsent(id, seed.area());
				}
			}
			catch (Exception ex) {
				log.warn("Trending YouTube search failed for area '{}': {}", seed.area(), sanitizeError(ex.getMessage()));
			}
		}

		if (videoIdToArea.isEmpty()) {
			return List.of();
		}

		List<String> allIds = new ArrayList<>(videoIdToArea.keySet());
		List<VideoSignal> signals = new ArrayList<>();
		for (int i = 0; i < allIds.size(); i += VIDEOS_BATCH_SIZE) {
			List<String> batch = allIds.subList(i, Math.min(i + VIDEOS_BATCH_SIZE, allIds.size()));
			try {
				signals.addAll(fetchVideoDetails(batch, videoIdToArea));
			}
			catch (Exception ex) {
				log.warn("Trending YouTube videos.list batch failed (size={}): {}",
						batch.size(), sanitizeError(ex.getMessage()));
			}
		}

		signals.sort(Comparator.comparingLong(VideoSignal::views).reversed());
		return List.copyOf(signals);
	}

	private List<String> searchVideoIds(String query, String publishedAfter) throws Exception {
		String url = baseUrl + "/search"
				+ "?part=snippet"
				+ "&type=video"
				+ "&order=viewCount"
				+ "&publishedAfter=" + URLEncoder.encode(publishedAfter, StandardCharsets.UTF_8)
				+ "&relevanceLanguage=en"
				+ "&safeSearch=strict"
				+ "&maxResults=" + SEARCH_MAX_RESULTS
				+ "&q=" + URLEncoder.encode(query, StandardCharsets.UTF_8);

		JsonNode root = getJson(url);
		JsonNode items = root.path("items");
		if (!items.isArray()) {
			return List.of();
		}

		List<String> ids = new ArrayList<>();
		for (JsonNode item : items) {
			String videoId = item.path("id").path("videoId").asText("").trim();
			if (!videoId.isEmpty()) {
				ids.add(videoId);
			}
		}
		return ids;
	}

	private List<VideoSignal> fetchVideoDetails(List<String> videoIds, Map<String, String> videoIdToArea)
			throws Exception {
		String joinedIds = String.join(",", videoIds);
		String url = baseUrl + "/videos"
				+ "?part=snippet,statistics"
				+ "&id=" + URLEncoder.encode(joinedIds, StandardCharsets.UTF_8);

		JsonNode root = getJson(url);
		JsonNode items = root.path("items");
		if (!items.isArray()) {
			return List.of();
		}

		List<VideoSignal> batchSignals = new ArrayList<>();
		for (JsonNode item : items) {
			String id = item.path("id").asText("").trim();
			String rawTitle = item.path("snippet").path("title").asText("").trim();
			if (rawTitle.isEmpty()) {
				continue;
			}
			String title = Parser.unescapeEntities(rawTitle, false).trim();
			if (title.isEmpty()) {
				continue;
			}
			long views = parseLongSafe(item.path("statistics").path("viewCount").asText("0"));
			String area = videoIdToArea.getOrDefault(id, "");
			batchSignals.add(new VideoSignal(title, views, area));
		}
		return batchSignals;
	}

	private JsonNode getJson(String url) throws Exception {
		HttpRequest request = HttpRequest.newBuilder()
				.uri(URI.create(url))
				.timeout(requestTimeout)
				.header("X-Goog-Api-Key", apiKey)
				.header("Accept", "application/json")
				.GET()
				.build();

		HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		int status = response.statusCode();
		if (status < 200 || status >= 300) {
			throw new IllegalStateException("YouTube Data API returned HTTP " + status);
		}
		String body = response.body();
		if (body == null || body.isBlank()) {
			throw new IllegalStateException("YouTube Data API returned an empty response");
		}
		return objectMapper.readTree(body);
	}

	private static long parseLongSafe(String raw) {
		if (raw == null || raw.isBlank()) {
			return 0L;
		}
		try {
			return Math.max(0L, Long.parseLong(raw.trim()));
		}
		catch (NumberFormatException ignored) {
			return 0L;
		}
	}

	private String sanitizeError(String raw) {
		if (raw == null || raw.isBlank()) {
			return "unexpected error";
		}
		String clean = raw.replace("\r", " ").replace("\n", " ").trim();
		if (!apiKey.isBlank()) {
			clean = clean.replace(apiKey, "[REDACTED]");
		}
		return clean.length() > 160 ? clean.substring(0, 160) + "…" : clean;
	}
}
