package com.expnai.relay.features.market;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.expnai.relay.common.logging.RelayTrace;
import com.expnai.relay.features.market.MarketResearchPack.GoogleSearchResult;
import com.expnai.relay.features.market.MarketResearchPack.GoogleTrendsResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Apify client for Google Search ({@code apify/google-search-scraper}) and
 * Google Trends ({@code apify/google-trends-scraper}) using the shared {@code APIFY_TOKEN}
 * and Apify's synchronous dataset endpoint.
 * <p>
 * Actor runs are billed on the configured Apify account (including actor-start and add-on charges).
 * No automatic retries are performed, optional paid add-ons are disabled, and credentials are sent
 * via {@code Authorization: Bearer} so they never appear in URLs, logs, or user-visible errors.
 */
@Service
public class ApifyGoogleMarketClient {

	static final String DEFAULT_APIFY_BASE_URL = "https://api.apify.com/v2/acts/";
	static final String DEFAULT_SEARCH_ACTOR_ID = "apify~google-search-scraper";
	static final String DEFAULT_TRENDS_ACTOR_ID = "apify~google-trends-scraper";
	private static final int MAX_SYNC_TIMEOUT_SECONDS = 300;
	private static final int MAX_TITLES = 4;
	private static final int MAX_TITLE_CHARS = 75;
	private static final int MAX_RELATED_QUERIES = 5;

	// Direction reconciliation thresholds (computeDirection)
	static final int DIRECTION_ABSOLUTE_THRESHOLD = 10;
	static final double DIRECTION_RATIO_LOW = 0.5;
	static final double DIRECTION_RATIO_HIGH = 1.5;

	private final ObjectMapper objectMapper;
	private final String apifyBaseUrl;
	private final String apifyToken;
	private final String searchActorId;
	private final String trendsActorId;
	private final int timeoutSeconds;
	private final HttpClient httpClient;

	@Autowired
	public ApifyGoogleMarketClient(
			ObjectMapper objectMapper,
			@Value("${apify.token:}") String apifyToken,
			@Value("${apify.google-search-actor-id:apify~google-search-scraper}") String searchActorId,
			@Value("${apify.google-trends-actor-id:apify~google-trends-scraper}") String trendsActorId,
			@Value("${relay.market.apify-timeout-seconds:120}") int timeoutSeconds) {
		this(
				objectMapper,
				DEFAULT_APIFY_BASE_URL,
				apifyToken,
				searchActorId,
				trendsActorId,
				timeoutSeconds,
				HttpClient.newBuilder()
						.connectTimeout(Duration.ofSeconds(15))
						.build());
	}

	ApifyGoogleMarketClient(
			ObjectMapper objectMapper,
			String apifyBaseUrl,
			String apifyToken,
			String searchActorId,
			String trendsActorId,
			int timeoutSeconds,
			HttpClient httpClient) {
		this.objectMapper = objectMapper;
		String base = (apifyBaseUrl != null && !apifyBaseUrl.isBlank())
				? apifyBaseUrl.trim()
				: DEFAULT_APIFY_BASE_URL;
		this.apifyBaseUrl = base.endsWith("/") ? base : base + "/";
		this.apifyToken = apifyToken != null ? apifyToken.trim() : "";
		this.searchActorId = normalizeActorId(searchActorId, DEFAULT_SEARCH_ACTOR_ID);
		this.trendsActorId = normalizeActorId(trendsActorId, DEFAULT_TRENDS_ACTOR_ID);
		this.timeoutSeconds = clampTimeoutSeconds(timeoutSeconds);
		this.httpClient = httpClient;
	}

	public boolean isConfigured() {
		return !apifyToken.isBlank();
	}

	public GoogleSearchResult searchGoogle(String keyword) {
		if (!isConfigured()) {
			throw new IllegalStateException("APIFY_TOKEN is not configured");
		}
		String cleanKeyword = normalizeKeyword(keyword);
		if (cleanKeyword.isEmpty()) {
			throw new IllegalStateException("Keyword is blank");
		}

		RelayTrace.scrape("apify googleSearch start actor={} keyword='{}'", searchActorId, cleanKeyword);

		Map<String, Object> input = new LinkedHashMap<>();
		input.put("queries", cleanKeyword);
		input.put("maxPagesPerQuery", 1);
		input.put("resultsPerPage", 10);
		input.put("countryCode", "us");
		input.put("languageCode", "en");
		input.put("includeUnfilteredResults", false);
		input.put("saveHtml", false);
		input.put("saveHtmlToKeyValueStore", false);
		input.put("includeIcons", false);
		input.put("aiMode", "aiModeOff");

		JsonNode dataset = runSyncDatasetItems(searchActorId, input, "Google Search");
		GoogleSearchResult result = parseSearchDataset(cleanKeyword, dataset);

		RelayTrace.scrape("apify googleSearch done keyword='{}' totalResults={} titles={} related={}",
				cleanKeyword, result.totalResults(), result.topTitles().size(), result.relatedQueries().size());
		return result;
	}

	public GoogleTrendsResult fetchGoogleTrends(String keyword) {
		if (!isConfigured()) {
			throw new IllegalStateException("APIFY_TOKEN is not configured");
		}
		String cleanKeyword = normalizeKeyword(keyword);
		if (cleanKeyword.isEmpty()) {
			throw new IllegalStateException("Keyword is blank");
		}

		RelayTrace.scrape("apify googleTrends start actor={} keyword='{}'", trendsActorId, cleanKeyword);

		Map<String, Object> input = new LinkedHashMap<>();
		input.put("searchTerms", List.of(cleanKeyword));
		input.put("timeRange", "");
		input.put("geo", "");
		input.put("isMultiple", false);
		input.put("skipDebugScreen", true);
		input.put("viewedFrom", "us");
		input.put("maxItems", 1);

		JsonNode dataset = runSyncDatasetItems(trendsActorId, input, "Google Trends");
		GoogleTrendsResult result = parseTrendsDataset(cleanKeyword, dataset);

		RelayTrace.scrape("apify googleTrends done keyword='{}' avg={} latest={} peak={} dir={} range='{}'",
				cleanKeyword, result.avgInterest(), result.latestInterest(),
				result.peakInterest(), result.trendDirection(), result.dateRange());
		return result;
	}

	private JsonNode runSyncDatasetItems(String actorId, Map<String, Object> input, String label) {
		try {
			String encodedActorId = URLEncoder.encode(actorId, StandardCharsets.UTF_8).replace("%7E", "~");
			String url = apifyBaseUrl
					+ encodedActorId
					+ "/run-sync-get-dataset-items?timeout=" + timeoutSeconds;

			HttpRequest req = HttpRequest.newBuilder()
					.uri(URI.create(url))
					.timeout(Duration.ofSeconds(timeoutSeconds + 10L))
					.header("Authorization", "Bearer " + apifyToken)
					.header("Content-Type", "application/json")
					.header("Accept", "application/json")
					.POST(HttpRequest.BodyPublishers.ofString(
							objectMapper.writeValueAsString(input), StandardCharsets.UTF_8))
					.build();

			HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			int status = resp.statusCode();
			if (status < 200 || status >= 300) {
				throw new IllegalStateException(formatHttpFailure(label, status));
			}

			String body = resp.body();
			if (body == null || body.isBlank()) {
				throw new IllegalStateException("Apify " + label + " returned an empty response");
			}
			JsonNode root = objectMapper.readTree(body);
			if (!root.isArray()) {
				throw new IllegalStateException("Apify " + label + " returned unexpected non-array dataset payload");
			}
			return root;
		}
		catch (IllegalStateException ex) {
			throw ex;
		}
		catch (HttpTimeoutException ex) {
			throw new IllegalStateException("Apify " + label + " request timed out after " + timeoutSeconds + "s", ex);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("Apify " + label + " request was interrupted", ex);
		}
		catch (Exception ex) {
			throw new IllegalStateException("Apify " + label + " request failed: " + sanitizeErrorMessage(ex.getMessage()), ex);
		}
	}

	public GoogleSearchResult parseSearchDataset(String keyword, JsonNode dataset) {
		long totalResults = 0L;
		int organicCount = 0;
		Set<String> seenTitles = new LinkedHashSet<>();
		List<String> topTitles = new ArrayList<>();
		Set<String> seenRelated = new LinkedHashSet<>();
		List<String> relatedQueries = new ArrayList<>();

		for (JsonNode page : dataset) {
			if (page == null || !page.isObject()) {
				continue;
			}
			long pageTotal = extractPositiveLong(page, "resultsTotal", "totalResults", "searchResultsTotal");
			if (pageTotal > totalResults) {
				totalResults = pageTotal;
			}

			JsonNode organic = page.path("organicResults");
			if (organic.isArray()) {
				for (JsonNode item : organic) {
					String title = item != null ? item.path("title").asText("").trim() : "";
					if (!title.isEmpty()) {
						organicCount++;
						if (topTitles.size() < MAX_TITLES) {
							String truncated = title.length() > MAX_TITLE_CHARS
									? title.substring(0, MAX_TITLE_CHARS) + "…"
									: title;
							if (seenTitles.add(truncated.toLowerCase(Locale.ROOT))) {
								topTitles.add(truncated);
							}
						}
					}
				}
			}

			JsonNode related = page.path("relatedQueries");
			if (related.isArray()) {
				for (JsonNode item : related) {
					if (relatedQueries.size() >= MAX_RELATED_QUERIES) {
						break;
					}
					String query = "";
					if (item != null && item.isTextual()) {
						query = item.asText("").trim();
					}
					else if (item != null && item.isObject()) {
						query = item.path("title").asText("").trim();
						if (query.isEmpty()) {
							query = item.path("query").asText("").trim();
						}
					}
					if (!query.isEmpty() && seenRelated.add(query.toLowerCase(Locale.ROOT))) {
						relatedQueries.add(query);
					}
				}
			}
		}

		if (topTitles.isEmpty() && totalResults <= 0L) {
			throw new IllegalStateException("Apify Google Search returned no usable results for \"" + keyword + "\"");
		}

		String queriedAt = LocalDate.now(ZoneOffset.UTC).toString();
		return new GoogleSearchResult(
				keyword,
				totalResults,
				List.copyOf(topTitles),
				List.copyOf(relatedQueries),
				queriedAt,
				organicCount);
	}

	public GoogleTrendsResult parseTrendsDataset(String keyword, JsonNode dataset) {
		JsonNode timeline = null;
		for (JsonNode item : dataset) {
			if (item == null || !item.isObject()) {
				continue;
			}
			JsonNode direct = item.path("interestOverTime_timelineData");
			if (direct.isArray() && !direct.isEmpty()) {
				timeline = direct;
				break;
			}
			JsonNode nested = item.path("interestOverTime").path("timelineData");
			if (nested.isArray() && !nested.isEmpty()) {
				timeline = nested;
				break;
			}
		}

		if (timeline == null || !timeline.isArray() || timeline.isEmpty()) {
			throw new IllegalStateException("Apify Google Trends returned no timeline data for \"" + keyword + "\"");
		}

		List<Integer> allValues = new ArrayList<>();
		List<Integer> completeValues = new ArrayList<>();
		String firstDate = "";
		String lastDate = "";
		String firstCompleteDate = "";
		String lastCompleteDate = "";

		for (JsonNode point : timeline) {
			if (point == null || !point.isObject()) {
				continue;
			}
			// Distinguish missing data (hasData: [false]) from a valid zero (value: [0], hasData: [true]).
			JsonNode hasDataArr = point.path("hasData");
			if (hasDataArr.isArray() && !hasDataArr.isEmpty() && !hasDataArr.get(0).asBoolean(true)) {
				continue;
			}

			Integer extracted = extractTrendValue(point);
			if (extracted == null) {
				continue;
			}
			allValues.add(extracted);

			boolean partial = isPartialPoint(point);
			if (!partial) {
				completeValues.add(extracted);
			}

			String dateStr = firstNonBlank(
					point.path("formattedTime").asText(""),
					point.path("formattedAxisTime").asText(""),
					point.path("date").asText(""));
			if (firstDate.isEmpty() && !dateStr.isEmpty()) {
				firstDate = dateStr;
			}
			if (!dateStr.isEmpty()) {
				lastDate = dateStr;
			}
			if (!partial) {
				if (firstCompleteDate.isEmpty() && !dateStr.isEmpty()) {
					firstCompleteDate = dateStr;
				}
				if (!dateStr.isEmpty()) {
					lastCompleteDate = dateStr;
				}
			}
		}

		// Prefer complete (non-partial) points; fall back to all if skipping partials would leave nothing.
		List<Integer> values = !completeValues.isEmpty() ? completeValues : allValues;
		if (!completeValues.isEmpty()) {
			firstDate = firstCompleteDate;
			lastDate = lastCompleteDate;
		}

		if (values.isEmpty()) {
			throw new IllegalStateException("Apify Google Trends returned no numeric timeline points for \"" + keyword + "\"");
		}

		String dateRange = (!firstDate.isEmpty() && !lastDate.isEmpty())
				? firstDate + " – " + lastDate
				: "past 12 months";
		String queriedAt = LocalDate.now(ZoneOffset.UTC).toString();

		if (values.size() < 6) {
			return new GoogleTrendsResult(
					keyword,
					0,
					0,
					0,
					"insufficient",
					dateRange,
					queriedAt,
					true);
		}

		int sum = 0;
		int peak = 0;
		for (int v : values) {
			sum += v;
			if (v > peak) {
				peak = v;
			}
		}
		int avg = Math.round((float) sum / values.size());
		int latest = values.get(values.size() - 1);
		String direction = computeDirection(values);

		return new GoogleTrendsResult(
				keyword,
				avg,
				latest,
				peak,
				direction,
				dateRange,
				queriedAt,
				false);
	}

	private static Integer extractTrendValue(JsonNode point) {
		JsonNode valueNode = point.path("value");
		JsonNode candidate = null;
		if (valueNode.isArray() && !valueNode.isEmpty()) {
			candidate = valueNode.get(0);
		}
		else if (valueNode.isNumber() || valueNode.isTextual()) {
			candidate = valueNode;
		}
		if (candidate == null || candidate.isNull() || candidate.isMissingNode()) {
			return null;
		}
		int parsed;
		if (candidate.isIntegralNumber()) {
			parsed = candidate.asInt();
		}
		else if (candidate.isFloatingPointNumber()) {
			double d = candidate.asDouble();
			if (Double.isNaN(d) || Double.isInfinite(d)) {
				return null;
			}
			parsed = (int) Math.round(d);
		}
		else if (candidate.isTextual()) {
			String text = candidate.asText("").trim();
			if (text.isEmpty() || !text.matches("^\\d{1,3}$")) {
				return null;
			}
			try {
				parsed = Integer.parseInt(text);
			}
			catch (NumberFormatException ex) {
				return null;
			}
		}
		else {
			return null;
		}
		return (parsed >= 0 && parsed <= 100) ? parsed : null;
	}

	static String computeDirection(List<Integer> values) {
		if (values == null || values.size() < 6) {
			return "steady";
		}
		int window = Math.max(3, values.size() / 4);
		double earlyAvg = averageSlice(values, 0, window);
		double recentAvg = averageSlice(values, values.size() - window, values.size());
		String windowDir;
		if (recentAvg >= earlyAvg + 8.0) {
			windowDir = "rising";
		}
		else if (recentAvg <= earlyAvg - 8.0) {
			windowDir = "declining";
		}
		else {
			windowDir = "steady";
		}

		// Reconcile window direction with latest point vs overall average so labels match displayed numbers.
		int latest = values.get(values.size() - 1);
		double avg = (double) sumValues(values) / values.size();
		return reconcileDirection(windowDir, latest, avg);
	}

	private static String reconcileDirection(String windowDir, int latest, double avg) {
		boolean latestMuchBelowAvg = avg > 0 && latest <= avg * DIRECTION_RATIO_LOW;
		boolean latestMuchAboveAvg = avg > 0 && latest >= avg * DIRECTION_RATIO_HIGH;
		boolean latestBelowThreshold = latest < avg - DIRECTION_ABSOLUTE_THRESHOLD;
		boolean latestAboveThreshold = latest > avg + DIRECTION_ABSOLUTE_THRESHOLD;

		if ("rising".equals(windowDir)) {
			if (latestMuchBelowAvg) {
				return "declining";
			}
			if (latestBelowThreshold) {
				return "steady";
			}
			return "rising";
		}
		if ("declining".equals(windowDir)) {
			if (latestMuchAboveAvg) {
				return "rising";
			}
			if (latestAboveThreshold) {
				return "steady";
			}
			return "declining";
		}
		// steady
		if (avg >= DIRECTION_ABSOLUTE_THRESHOLD) {
			if (latestMuchBelowAvg) {
				return "declining";
			}
			if (latestMuchAboveAvg) {
				return "rising";
			}
		}
		return "steady";
	}

	private static int sumValues(List<Integer> values) {
		int sum = 0;
		for (int v : values) {
			sum += v;
		}
		return sum;
	}

	/**
	 * Detects partial/incomplete timeline points returned by Google Trends for the current period.
	 * Handles boolean, array-of-boolean, and string representations of {@code isPartial}.
	 */
	private static boolean isPartialPoint(JsonNode point) {
		JsonNode node = point.path("isPartial");
		if (node.isMissingNode() || node.isNull()) {
			return false;
		}
		if (node.isArray()) {
			if (node.isEmpty()) {
				return false;
			}
			JsonNode first = node.get(0);
			if (first.isBoolean()) {
				return first.asBoolean(false);
			}
			if (first.isTextual()) {
				return "true".equalsIgnoreCase(first.asText("").trim());
			}
			return false;
		}
		if (node.isBoolean()) {
			return node.asBoolean(false);
		}
		if (node.isTextual()) {
			return "true".equalsIgnoreCase(node.asText("").trim());
		}
		return false;
	}

	private static double averageSlice(List<Integer> values, int startInclusive, int endExclusive) {
		int count = 0;
		int sum = 0;
		for (int i = startInclusive; i < endExclusive && i < values.size(); i++) {
			sum += values.get(i);
			count++;
		}
		return count == 0 ? 0.0 : (double) sum / count;
	}

	private static long extractPositiveLong(JsonNode node, String... fieldNames) {
		for (String field : fieldNames) {
			JsonNode val = node.path(field);
			if (val.isIntegralNumber()) {
				long n = val.asLong(0L);
				if (n > 0L) {
					return n;
				}
			}
			else if (val.isTextual()) {
				String digits = val.asText("").replaceAll("[^0-9]", "");
				if (!digits.isEmpty()) {
					try {
						long n = Long.parseLong(digits);
						if (n > 0L) {
							return n;
						}
					}
					catch (NumberFormatException ignored) {
					}
				}
			}
		}
		return 0L;
	}

	private static String firstNonBlank(String... candidates) {
		for (String c : candidates) {
			if (c != null && !c.isBlank()) {
				return c.trim();
			}
		}
		return "";
	}

	private static String normalizeKeyword(String raw) {
		if (raw == null) {
			return "";
		}
		// Collapse line breaks and excess whitespace so Apify's newline-delimited `queries`
		// field can never split a single keyword into multiple billed searches.
		return raw.replaceAll("[\\r\\n\\u0085\\u2028\\u2029]+", " ")
				.replaceAll("\\s+", " ")
				.trim();
	}

	private static String normalizeActorId(String raw, String fallback) {
		if (raw == null || raw.isBlank()) {
			return fallback;
		}
		return raw.trim().replace('/', '~');
	}

	private static int clampTimeoutSeconds(int raw) {
		int positive = raw > 0 ? raw : 120;
		return Math.max(15, Math.min(positive, MAX_SYNC_TIMEOUT_SECONDS));
	}

	private static String formatHttpFailure(String label, int status) {
		if (status == 401 || status == 403) {
			return "Apify " + label + " authentication or actor access failed (HTTP " + status + ")";
		}
		if (status == 402) {
			return "Apify " + label + " billing or credit limit reached (HTTP 402)";
		}
		if (status == 408 || status == 504) {
			return "Apify " + label + " request timed out (HTTP " + status + ")";
		}
		if (status == 429) {
			return "Apify " + label + " rate limited (HTTP 429)";
		}
		return "Apify " + label + " returned HTTP " + status;
	}

	private String sanitizeErrorMessage(String raw) {
		if (raw == null || raw.isBlank()) {
			return "unexpected error";
		}
		String sanitized = raw.replace("\r", " ").replace("\n", " ").trim();
		if (!apifyToken.isBlank()) {
			sanitized = sanitized.replace(apifyToken, "[REDACTED]");
		}
		return sanitized.length() > 160 ? sanitized.substring(0, 160) + "…" : sanitized;
	}
}
