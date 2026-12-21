package com.expnai.relay.features.beehiiv;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

/**
 * beehiiv API v2 client (Bearer API key or OAuth access token).
 */
@Component
@RequiredArgsConstructor
public class BeehiivClient {

	private static final Logger log = LoggerFactory.getLogger(BeehiivClient.class);
	private static final String API_BASE = "https://api.beehiiv.com/v2";

	private final ObjectMapper objectMapper;

	private final HttpClient http = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(12))
			.build();

	public record Publication(String id, String name) {
	}

	public record PostResult(String id, String status) {
	}

	public void probeApiKey(String apiKey) {
		listPublications(apiKey);
	}

	public List<Publication> listPublications(String apiKey) {
		JsonNode root = get(apiKey, "/publications");
		List<Publication> out = new ArrayList<>();
		JsonNode data = root.get("data");
		if (data != null && data.isArray()) {
			for (JsonNode item : data) {
				out.add(new Publication(text(item, "id"), text(item, "name")));
			}
		}
		return out;
	}

	/**
	 * Creates a draft-ish record of the lead magnet plan via a custom note object in publication
	 * settings is not available — instead we verify the publication and return its public URL fields.
	 */
	public Map<String, Object> publicationSummary(String apiKey, String publicationId) {
		JsonNode root = get(apiKey, "/publications/" + publicationId);
		JsonNode data = root.has("data") ? root.get("data") : root;
		Map<String, Object> summary = new LinkedHashMap<>();
		summary.put("id", text(data, "id"));
		summary.put("name", text(data, "name"));
		if (data.has("organization_name")) {
			summary.put("organization", text(data, "organization_name"));
		}
		JsonNode web = data.get("web_theme");
		if (web != null) {
			summary.put("theme", text(web, "primary_color"));
		}
		return summary;
	}

	/**
	 * Creates a post (email) via beehiiv Send/Create Post API (Pro+).
	 * Prefer {@code confirmed} + {@code scheduledAt} for send; falls back to {@code draft} on plan limits.
	 */
	public PostResult createPost(
			String apiKey,
			String publicationId,
			String title,
			String subtitle,
			String bodyHtml,
			String status,
			Instant scheduledAt) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("title", title);
		if (subtitle != null && !subtitle.isBlank()) {
			body.put("subtitle", subtitle);
		}
		body.put("body_content", bodyHtml != null ? bodyHtml : "<p></p>");
		body.put("status", status != null && !status.isBlank() ? status : "draft");
		if (scheduledAt != null && "confirmed".equalsIgnoreCase(String.valueOf(body.get("status")))) {
			body.put("scheduled_at", scheduledAt.toString());
		}
		try {
			JsonNode root = post(apiKey, "/publications/" + publicationId + "/posts", body);
			JsonNode data = root.has("data") ? root.get("data") : root;
			String id = text(data, "id");
			String st = text(data, "status");
			if (id == null) {
				throw new BusinessRuleException("beehiiv did not return a post id.");
			}
			return new PostResult(id, st != null ? st : String.valueOf(body.get("status")));
		}
		catch (BusinessRuleException ex) {
			// Pro plan / send API unavailable — create draft without schedule if confirmed failed.
			if ("confirmed".equalsIgnoreCase(status)) {
				log.warn("beehiiv confirmed post failed, retrying as draft: {}", ex.getMessage());
				return createPost(apiKey, publicationId, title, subtitle, bodyHtml, "draft", null);
			}
			throw ex;
		}
	}

	/** Adds a reader to the publication without beehiiv sending its own welcome email. */
	public void createSubscription(String apiKey, String publicationId, String email) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("email", email);
		body.put("reactivate_existing", false);
		body.put("send_welcome_email", false);
		body.put("utm_source", "relayguy");
		post(apiKey, "/publications/" + publicationId + "/subscriptions", body);
	}

	/** Archives a confirmed (scheduled) post so it is not sent; a draft is removed. */
	public void deletePost(String apiKey, String publicationId, String postId) {
		exchange(apiKey, "DELETE", "/publications/" + publicationId + "/posts/" + postId, null);
	}

	private JsonNode get(String apiKey, String path) {
		return exchange(apiKey, "GET", path, null);
	}

	private JsonNode post(String apiKey, String path, Object body) {
		return exchange(apiKey, "POST", path, body);
	}

	private JsonNode exchange(String apiKey, String method, String path, Object body) {
		try {
			HttpRequest.Builder builder = HttpRequest.newBuilder()
					.uri(URI.create(API_BASE + path))
					.timeout(Duration.ofSeconds(30))
					.header("Authorization", "Bearer " + apiKey.trim())
					.header("Accept", "application/json");
			if ("POST".equals(method)) {
				String json = objectMapper.writeValueAsString(body != null ? body : Map.of());
				builder.header("Content-Type", "application/json");
				builder.POST(HttpRequest.BodyPublishers.ofString(json));
			}
			else if ("DELETE".equals(method)) {
				builder.DELETE();
			}
			else {
				builder.GET();
			}
			HttpResponse<String> resp = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
			if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
				log.warn("beehiiv {} {} HTTP {}", method, path, resp.statusCode());
				throw new BusinessRuleException(
						resp.statusCode() == 401 || resp.statusCode() == 403
								? "This key is not valid"
								: "beehiiv API error (HTTP " + resp.statusCode() + ").");
			}
			if (resp.body() == null || resp.body().isBlank()) {
				return objectMapper.createObjectNode();
			}
			return objectMapper.readTree(resp.body());
		}
		catch (BusinessRuleException ex) {
			throw ex;
		}
		catch (Exception ex) {
			log.warn("beehiiv request failed: {}", ex.getMessage());
			throw new BusinessRuleException("This key is not valid");
		}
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
}
