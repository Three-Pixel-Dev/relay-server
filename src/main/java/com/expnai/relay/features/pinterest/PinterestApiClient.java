package com.expnai.relay.features.pinterest;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.features.pinterest.config.PinterestProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class PinterestApiClient {

	private static final Logger log = LoggerFactory.getLogger(PinterestApiClient.class);

	private final PinterestProperties properties;
	private final ObjectMapper objectMapper;

	private final HttpClient http = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(15))
			.build();

	public record UserAccount(String username, String accountType) {
	}

	public record Board(String id, String name) {
	}

	public record PinResult(String id) {
	}

	public record AdAccount(String id, String name, String currency, List<String> permissions) {
	}

	public record AdReview(String reviewStatus, List<String> rejectedReasons, List<String> rejectionLabels) {
	}

	public record CampaignInfo(String id, String name, String status) {
	}

	public UserAccount getUserAccount(String accessToken) {
		JsonNode root = get(accessToken, "/user_account");
		return new UserAccount(
				text(root, "username"),
				text(root, "account_type"));
	}

	public List<Board> listBoards(String accessToken) {
		JsonNode root = get(accessToken, "/boards?page_size=25");
		List<Board> out = new ArrayList<>();
		JsonNode items = root.get("items");
		if (items != null && items.isArray()) {
			for (JsonNode item : items) {
				out.add(new Board(text(item, "id"), text(item, "name")));
			}
		}
		return out;
	}

	public Board createBoard(String accessToken, String name, String description) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("name", name);
		if (description != null && !description.isBlank()) {
			body.put("description", description);
		}
		JsonNode root = post(accessToken, "/boards", body);
		return new Board(text(root, "id"), text(root, "name"));
	}

	public PinResult createPin(
			String accessToken,
			String boardId,
			String title,
			String description,
			String link,
			String imageUrl) {
		Map<String, Object> media = new LinkedHashMap<>();
		media.put("source_type", "image_url");
		media.put("url", imageUrl);
		media.put("is_standard", true);

		Map<String, Object> body = new LinkedHashMap<>();
		body.put("board_id", boardId);
		body.put("title", truncate(title, 100));
		if (description != null && !description.isBlank()) {
			body.put("description", truncate(description, 500));
		}
		if (link != null && !link.isBlank()) {
			body.put("link", link);
		}
		body.put("media_source", media);

		JsonNode root = post(accessToken, "/pins", body);
		return new PinResult(text(root, "id"));
	}

	public List<AdAccount> listAdAccounts(String accessToken) {
		JsonNode root = get(accessToken, "/ad_accounts?page_size=25");
		List<AdAccount> out = new ArrayList<>();
		JsonNode items = root.get("items");
		if (items != null && items.isArray()) {
			for (JsonNode item : items) {
				out.add(new AdAccount(text(item, "id"), text(item, "name"), text(item, "currency"),
						stringList(item.get("permissions"))));
			}
		}
		return out;
	}

	public List<CampaignInfo> listCampaigns(String accessToken, String adAccountId) {
		List<CampaignInfo> out = new ArrayList<>();
		Set<String> seenBookmarks = new HashSet<>();
		String bookmark = null;
		do {
			String path = "/ad_accounts/" + adAccountId + "/campaigns?page_size=100"
					+ (bookmark != null ? "&bookmark=" + URLEncoder.encode(bookmark, StandardCharsets.UTF_8) : "");
			JsonNode root = get(accessToken, path);
			JsonNode items = root.get("items");
			if (items != null && items.isArray()) {
				for (JsonNode item : items) {
					out.add(new CampaignInfo(text(item, "id"), text(item, "name"), text(item, "status")));
				}
			}
			String next = text(root, "bookmark");
			bookmark = next != null && seenBookmarks.add(next) ? next : null;
		}
		while (bookmark != null);
		return out;
	}

	public List<Map<String, Object>> billingProfiles(String accessToken, String adAccountId) {
		JsonNode root = get(accessToken, "/ad_accounts/" + adAccountId + "/billing_profiles?is_active=true");
		List<Map<String, Object>> out = new ArrayList<>();
		JsonNode items = root.get("items");
		if (items != null && items.isArray()) {
			for (JsonNode item : items) {
				Map<String, Object> row = new LinkedHashMap<>();
				row.put("id", text(item, "id"));
				row.put("status", text(item, "status"));
				out.add(row);
			}
		}
		return out;
	}

	public AdReview getAdReview(String accessToken, String adAccountId, String adId) {
		JsonNode root = get(accessToken, "/ad_accounts/" + adAccountId + "/ads?ad_ids=" + adId);
		JsonNode item = root.path("items").path(0);
		if (item.isMissingNode() || item.isNull()) {
			throw new BusinessRuleException("Pinterest did not return the ad.");
		}
		return new AdReview(text(item, "review_status"), stringList(item.get("rejected_reasons")),
				stringList(item.get("rejection_labels")));
	}

	/** Creates a non-CBO campaign: only the lifetime cap, so the ad group keeps its own daily budget. */
	public String createCappedCampaign(String accessToken, String adAccountId, String name, long lifetimeBudgetMicros) {
		Map<String, Object> campaign = new LinkedHashMap<>();
		campaign.put("ad_account_id", adAccountId);
		campaign.put("name", truncate(name, 120));
		campaign.put("objective_type", "CONSIDERATION");
		campaign.put("status", "PAUSED");
		campaign.put("is_campaign_budget_optimization", false);
		campaign.put("is_flexible_daily_budgets", false);
		campaign.put("lifetime_spend_cap", lifetimeBudgetMicros);
		return createdId(post(accessToken, "/ad_accounts/" + adAccountId + "/campaigns", List.of(campaign)),
				"campaign");
	}

	public void pauseCampaign(String accessToken, String adAccountId, String campaignId) {
		setCampaignStatus(accessToken, adAccountId, campaignId, "PAUSED");
	}

	/** Activates a previously created campaign so spend can start under the configured caps. */
	public void enableCampaign(String accessToken, String adAccountId, String campaignId) {
		setCampaignStatus(accessToken, adAccountId, campaignId, "ACTIVE");
	}

	public void setCampaignStatus(
			String accessToken,
			String adAccountId,
			String campaignId,
			String status) {
		JsonNode root = send(accessToken, "PATCH", "/ad_accounts/" + adAccountId + "/campaigns",
				List.of(Map.of("id", campaignId, "status", status)));
		String action = "PAUSED".equalsIgnoreCase(status) ? "pause the campaign"
				: "ACTIVE".equalsIgnoreCase(status) ? "enable the campaign" : "update the campaign";
		checkExceptions(root, action);
	}

	/** A pin uploaded as image bytes, so no public image address is needed. */
	public PinResult createImagePin(
			String accessToken,
			String boardId,
			String title,
			String description,
			String link,
			byte[] image,
			String contentType) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("board_id", boardId);
		body.put("title", truncate(title, 100));
		body.put("description", truncate(description, 500));
		body.put("link", link);
		body.put("media_source", Map.of(
				"source_type", "image_base64",
				"content_type", contentType,
				"data", Base64.getEncoder().encodeToString(image)));
		JsonNode root = post(accessToken, "/pins", body);
		String id = text(root, "id");
		if (id == null) {
			throw new BusinessRuleException("Pinterest did not return a pin id.");
		}
		return new PinResult(id);
	}

	public record PinStats(long impressions, long clicks, long saves) {
	}

	/** Totals for one pin since {@code from} (Pinterest keeps 90 days). */
	public PinStats getPinStats(String accessToken, String pinId, LocalDate from, LocalDate to) {
		JsonNode root = get(accessToken, "/pins/" + pinId + "/analytics?start_date=" + from
				+ "&end_date=" + to + "&metric_types=IMPRESSION,OUTBOUND_CLICK,SAVE");
		JsonNode summary = root.path("all").path("summary_metrics");
		return new PinStats(
				summary.path("IMPRESSION").asLong(0),
				summary.path("OUTBOUND_CLICK").asLong(0),
				summary.path("SAVE").asLong(0));
	}

	/** An ad group with automatic bidding under an existing campaign. */
	public String createAdGroup(String accessToken, String adAccountId, String campaignId, String name,
			long dailyBudgetMicros) {
		Map<String, Object> group = new LinkedHashMap<>();
		group.put("campaign_id", campaignId);
		group.put("name", truncate(name, 120));
		group.put("status", "ACTIVE");
		group.put("billable_event", "CLICKTHROUGH");
		group.put("bid_strategy_type", "AUTOMATIC_BID");
		group.put("budget_type", "DAILY");
		group.put("budget_in_micro_currency", dailyBudgetMicros);
		group.put("pacing_delivery_type", "STANDARD");
		group.put("auto_targeting_enabled", true);
		Map<String, Object> targeting = new LinkedHashMap<>();
		targeting.put("LOCATION", List.of("US"));
		targeting.put("MINIMUM_AGE", "18");
		targeting.put("MAXIMUM_AGE", "65+");
		group.put("targeting_spec", targeting);
		return createdId(post(accessToken, "/ad_accounts/" + adAccountId + "/ad_groups", List.of(group)),
				"ad group");
	}

	/** Promotes an existing pin, sending clicks to {@code destinationUrl}. */
	public String createAd(String accessToken, String adAccountId, String adGroupId, String pinId,
			String destinationUrl) {
		Map<String, Object> ad = new LinkedHashMap<>();
		ad.put("ad_group_id", adGroupId);
		ad.put("pin_id", pinId);
		ad.put("creative_type", "REGULAR");
		ad.put("status", "ACTIVE");
		ad.put("destination_url", destinationUrl);
		return createdId(post(accessToken, "/ad_accounts/" + adAccountId + "/ads", List.of(ad)), "ad");
	}

	private String createdId(JsonNode root, String what) {
		checkExceptions(root, "create the " + what);
		JsonNode first = root.path("items").path(0);
		String id = text(first.path("data"), "id");
		if (id == null) {
			throw new BusinessRuleException("Pinterest did not create the " + what + ".");
		}
		return id;
	}

	/** A 200 batch response can still carry per-item exceptions; the first one is the reason. */
	static void checkExceptions(JsonNode root, String action) {
		JsonNode items = root.path("items");
		if (!items.isArray()) {
			return;
		}
		for (JsonNode item : items) {
			JsonNode exceptions = item.get("exceptions");
			if (exceptions == null || exceptions.isNull()) {
				continue;
			}
			JsonNode data = item.get("data");
			boolean hasData = data != null && !data.isNull() && !data.isMissingNode()
					&& (!data.isObject() || !data.isEmpty());
			if (exceptions.isArray()) {
				if (exceptions.isEmpty()) {
					if (!hasData) {
						throw new BusinessRuleException("Pinterest could not " + action + ".");
					}
					continue;
				}
				JsonNode first = exceptions.get(0);
				String message = text(first, "message");
				if (message != null && !message.isBlank()) {
					throw new BusinessRuleException("Pinterest could not " + action + ": "
							+ truncate(message.trim(), 200));
				}
				throw new BusinessRuleException("Pinterest could not " + action + ".");
			}
			String message = text(exceptions, "message");
			if (message != null && !message.isBlank()) {
				throw new BusinessRuleException("Pinterest could not " + action + ": "
						+ truncate(message.trim(), 200));
			}
			throw new BusinessRuleException("Pinterest could not " + action + ".");
		}
	}

	static List<String> stringList(JsonNode node) {
		List<String> out = new ArrayList<>();
		if (node != null && node.isArray()) {
			for (JsonNode item : node) {
				String value = item.asText(null);
				if (value != null && !value.isBlank()) {
					out.add(value);
				}
			}
		}
		return out;
	}

	/** Spend in micros since {@code from}. Throws when Pinterest cannot say. */
	public long getCampaignSpendMicros(String accessToken, String adAccountId, String campaignId,
			LocalDate from, LocalDate to) {
		JsonNode root = get(accessToken, "/ad_accounts/" + adAccountId + "/campaigns/analytics?campaign_ids="
				+ campaignId + "&start_date=" + from + "&end_date=" + to
				+ "&columns=SPEND_IN_MICRO_DOLLAR&granularity=TOTAL");
		long spend = 0;
		for (JsonNode row : root) {
			spend += row.path("SPEND_IN_MICRO_DOLLAR").asLong(0);
		}
		return spend;
	}

	private JsonNode get(String accessToken, String path) {
		try {
			HttpRequest req = HttpRequest.newBuilder()
					.uri(URI.create(properties.getApiBaseUrl() + path))
					.timeout(Duration.ofSeconds(30))
					.header("Authorization", "Bearer " + accessToken)
					.header("Accept", "application/json")
					.GET()
					.build();
			HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
			return parse(resp, path);
		}
		catch (BusinessRuleException ex) {
			throw ex;
		}
		catch (Exception ex) {
			log.warn("Pinterest GET {} failed: {}", path, ex.getMessage());
			throw new BusinessRuleException("Pinterest API request failed.");
		}
	}

	private JsonNode post(String accessToken, String path, Object body) {
		return send(accessToken, "POST", path, body);
	}

	private JsonNode send(String accessToken, String method, String path, Object body) {
		try {
			String json = objectMapper.writeValueAsString(body);
			HttpRequest req = HttpRequest.newBuilder()
					.uri(URI.create(properties.getApiBaseUrl() + path))
					.timeout(Duration.ofSeconds(45))
					.header("Authorization", "Bearer " + accessToken)
					.header("Content-Type", "application/json")
					.header("Accept", "application/json")
					.method(method, HttpRequest.BodyPublishers.ofString(json))
					.build();
			HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
			return parse(resp, path);
		}
		catch (BusinessRuleException ex) {
			throw ex;
		}
		catch (Exception ex) {
			log.warn("Pinterest {} {} failed: {}", method, path, ex.getMessage());
			throw new BusinessRuleException("Pinterest API request failed.");
		}
	}

	private JsonNode parse(HttpResponse<String> resp, String path) throws Exception {
		if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
			log.warn("Pinterest {} HTTP {}: {}", path, resp.statusCode(), truncate(resp.body()));
			throw new BusinessRuleException(mapError(resp.statusCode(), resp.body(), path));
		}
		if (resp.body() == null || resp.body().isBlank()) {
			return objectMapper.createObjectNode();
		}
		return objectMapper.readTree(resp.body());
	}

	private static String mapError(int status, String body, String path) {
		String message = errorMessage(body);
		String lower = body == null ? "" : body.toLowerCase();
		// App-level restriction (HTTP 403 code 6410) — reconnect alone will not fix this.
		if (status == 403 && (lower.contains("6410")
				|| lower.contains("pinner data")
				|| lower.contains("pinner_data_access"))) {
			return "Pinterest blocked board/pin access for this app (pinner data). "
					+ "Connect a Pinterest Business account, request pinner-data access in the developer console, "
					+ "then disconnect and reconnect in Connections.";
		}
		if (status == 401) {
			return "Pinterest rejected the token. Reconnect in Connections.";
		}
		if (status == 403) {
			if (path != null && path.startsWith("/ad_accounts")) {
				return "Pinterest denied this action. The Pinterest app or the ad account lacks permission for ads. "
						+ (message != null ? message : "Check the app scopes, then reconnect in Connections.");
			}
			return "Pinterest denied this action (missing scope or app access). "
					+ "Check boards:write / pins:write in the developer console, then reconnect in Connections.";
		}
		if (status == 429) {
			return "Pinterest rate limit hit. Try again shortly.";
		}
		if (message != null) {
			return "Pinterest: " + message;
		}
		return "Pinterest API error (HTTP " + status + ").";
	}

	private static String errorMessage(String body) {
		if (body == null || body.isBlank()) {
			return null;
		}
		try {
			JsonNode root = new ObjectMapper().readTree(body);
			String message = text(root, "message");
			if (message != null) {
				return truncate(message.trim(), 200);
			}
			JsonNode error = root.get("error");
			if (error != null && error.isObject()) {
				String nested = text(error, "message");
				if (nested != null) {
					return truncate(nested.trim(), 200);
				}
			}
		}
		catch (Exception ignored) {
			// Not JSON: keep the generic message.
		}
		return null;
	}

	private static String text(JsonNode node, String field) {
		if (node == null) {
			return null;
		}
		JsonNode child = node.get(field);
		if (child == null || child.isNull()) {
			return null;
		}
		String v = child.asText(null);
		return v != null && !v.isBlank() ? v : null;
	}

	private static String truncate(String value, int max) {
		if (value == null) {
			return "";
		}
		return value.length() <= max ? value : value.substring(0, max - 1) + "…";
	}

	private static String truncate(String body) {
		if (body == null) {
			return "";
		}
		return body.length() > 400 ? body.substring(0, 400) + "…" : body;
	}
}
