package com.expnai.relay.features.promote.higgsfield;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Higgsfield REST client: submit grounded Wan 3.0 video generation and poll until terminal.
 * Auth: {@code Authorization: Key KEY_ID:KEY_SECRET}.
 */
@Component
public class HiggsfieldClient {

	private static final Logger log = LoggerFactory.getLogger(HiggsfieldClient.class);

	public static final String TEXT_TO_VIDEO_URL = "https://api.higgsfield.ai/alibaba/wan-3.0/text-to-video";
	public static final String STATUS_URL_PREFIX = "https://api.higgsfield.ai/requests/";

	/** Wan 3.0 list floor (~480p) USD per output second — used for spend estimates. */
	public static final java.math.BigDecimal USD_PER_SECOND_480P = new java.math.BigDecimal("0.038");
	public static final int DEFAULT_DURATION_SECONDS = 20;
	public static final String DEFAULT_RESOLUTION = "480p";
	public static final String DEFAULT_ASPECT_RATIO = "9:16";

	private final ObjectMapper objectMapper;
	private final String submitUrl;
	private final String statusUrlPrefix;
	private final HttpClient http;
	private final long initialPollSleepMs;

	@Autowired
	public HiggsfieldClient(ObjectMapper objectMapper) {
		this(
				objectMapper,
				TEXT_TO_VIDEO_URL,
				STATUS_URL_PREFIX,
				HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build(),
				2000L);
	}

	HiggsfieldClient(
			ObjectMapper objectMapper,
			String submitUrl,
			String statusUrlPrefix,
			HttpClient http,
			long initialPollSleepMs) {
		this.objectMapper = objectMapper;
		this.submitUrl = submitUrl;
		this.statusUrlPrefix = statusUrlPrefix;
		this.http = http;
		this.initialPollSleepMs = Math.max(1L, initialPollSleepMs);
	}

	public record Credentials(String keyId, String keySecret) {
		public String authorizationHeader() {
			return "Key " + keyId + ":" + keySecret;
		}
	}

	public record SubmitResult(String requestId, String statusUrl) {
	}

	public record StatusResult(String status, String videoUrl, String error) {
		public String normalizedStatus() {
			if (status == null || status.isBlank()) {
				return "unknown";
			}
			return status.trim().toLowerCase(Locale.ROOT);
		}

		public boolean terminal() {
			String s = normalizedStatus();
			return "completed".equals(s)
					|| "failed".equals(s)
					|| "nsfw".equals(s)
					|| "canceled".equals(s)
					|| "cancelled".equals(s)
					|| "timeout".equals(s);
		}

		public boolean completed() {
			return "completed".equals(normalizedStatus()) && isPlayableHttpsUrl(videoUrl);
		}
	}

	public static boolean isPlayableHttpsUrl(String url) {
		if (url == null || url.isBlank()) {
			return false;
		}
		String trimmed = url.trim();
		if (!trimmed.startsWith("https://")) {
			return false;
		}
		try {
			URI uri = URI.create(trimmed);
			return uri.getHost() != null && !uri.getHost().isBlank();
		}
		catch (IllegalArgumentException ex) {
			return false;
		}
	}

	/** Parse stored credential: {@code keyId:keySecret} (or legacy {@code KEY_ID/KEY_SECRET}). */
	public static Credentials parseCredentials(String raw) {
		String trimmed = raw != null ? raw.trim() : "";
		if (trimmed.isBlank()) {
			throw new BusinessRuleException("Higgsfield key is empty.");
		}
		String separator = trimmed.contains(":") ? ":" : (trimmed.contains("/") ? "/" : null);
		if (separator == null) {
			throw new BusinessRuleException(
					"Higgsfield credential must be KEY_ID:KEY_SECRET from the Higgsfield Console.");
		}
		int idx = trimmed.indexOf(separator);
		String keyId = trimmed.substring(0, idx).trim();
		String keySecret = trimmed.substring(idx + 1).trim();
		if (keyId.isBlank() || keySecret.isBlank()) {
			throw new BusinessRuleException(
					"Higgsfield credential must be KEY_ID:KEY_SECRET from the Higgsfield Console.");
		}
		return new Credentials(keyId, keySecret);
	}

	/** Lightweight auth probe before saving a connection. */
	public void probeAuth(Credentials credentials) {
		try {
			HttpRequest req = HttpRequest.newBuilder()
					.uri(URI.create(statusUrlPrefix + "00000000-0000-0000-0000-000000000000/status"))
					.timeout(Duration.ofSeconds(12))
					.header("Authorization", credentials.authorizationHeader())
					.header("Accept", "application/json")
					.GET()
					.build();
			HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
			// 401/403 = bad credentials; 404 = auth OK but request missing (expected for probe UUID).
			if (resp.statusCode() == 401 || resp.statusCode() == 403) {
				throw new BusinessRuleException("This key is not valid");
			}
			if (resp.statusCode() >= 500) {
				log.warn("Higgsfield probe returned HTTP {}", resp.statusCode());
				throw new BusinessRuleException("This key is not valid");
			}
		}
		catch (BusinessRuleException ex) {
			throw ex;
		}
		catch (Exception ex) {
			log.warn("Higgsfield auth probe failed: {}", ex.getMessage());
			throw new BusinessRuleException("This key is not valid");
		}
	}

	public SubmitResult submitTextToVideo(Credentials credentials, String prompt, int durationSeconds) {
		return submitGroundedVideo(credentials, prompt, durationSeconds, null, List.of());
	}

	public SubmitResult submitGroundedVideo(
			Credentials credentials,
			String prompt,
			int durationSeconds,
			String coverImageUrl,
			List<String> pageImageUrls) {
		try {
			Map<String, Object> body = new LinkedHashMap<>();
			body.put("prompt", prompt);
			body.put("duration", durationSeconds);
			body.put("resolution", DEFAULT_RESOLUTION);
			body.put("aspect_ratio", DEFAULT_ASPECT_RATIO);
			body.put("generate_audio", true);
			if (isPlayableHttpsUrl(coverImageUrl)) {
				body.put("image_url", coverImageUrl.trim());
			}
			if (pageImageUrls != null && !pageImageUrls.isEmpty()) {
				List<String> validPages = pageImageUrls.stream()
						.filter(HiggsfieldClient::isPlayableHttpsUrl)
						.map(String::trim)
						.limit(3)
						.toList();
				if (!validPages.isEmpty()) {
					body.put("reference_images", validPages);
				}
			}

			String json = objectMapper.writeValueAsString(body);
			HttpRequest req = HttpRequest.newBuilder()
					.uri(URI.create(submitUrl))
					.timeout(Duration.ofSeconds(60))
					.header("Authorization", credentials.authorizationHeader())
					.header("Content-Type", "application/json")
					.header("Accept", "application/json")
					.header("Idempotency-Key", UUID.randomUUID().toString())
					.POST(HttpRequest.BodyPublishers.ofString(json))
					.build();
			HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
			if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
				log.warn("Higgsfield submit rejected HTTP {}: {}", resp.statusCode(), truncate(resp.body()));
				throw new BusinessRuleException(mapSubmitError(resp.statusCode(), resp.body()));
			}
			JsonNode root = objectMapper.readTree(resp.body());
			String requestId = text(root, "request_id");
			String statusUrl = text(root, "status_url");
			if (requestId == null || requestId.isBlank()) {
				throw new BusinessRuleException("Higgsfield did not return a request id.");
			}
			if (statusUrl == null || statusUrl.isBlank()) {
				statusUrl = statusUrlPrefix + requestId + "/status";
			}
			return new SubmitResult(requestId, statusUrl);
		}
		catch (BusinessRuleException ex) {
			throw ex;
		}
		catch (Exception ex) {
			log.warn("Higgsfield submit failed: {}", ex.getMessage());
			throw new BusinessRuleException("Could not start Higgsfield video generation. Try again.");
		}
	}

	public StatusResult getStatus(Credentials credentials, String statusUrl) {
		try {
			HttpRequest req = HttpRequest.newBuilder()
					.uri(URI.create(statusUrl))
					.timeout(Duration.ofSeconds(30))
					.header("Authorization", credentials.authorizationHeader())
					.header("Accept", "application/json")
					.GET()
					.build();
			HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
			if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
				log.warn("Higgsfield status HTTP {}: {}", resp.statusCode(), truncate(resp.body()));
				return new StatusResult("failed", null, "Status check failed (HTTP " + resp.statusCode() + ")");
			}
			JsonNode root = objectMapper.readTree(resp.body());
			String status = text(root, "status");
			String videoUrl = null;
			JsonNode video = root.get("video");
			if (video != null && !video.isNull()) {
				videoUrl = text(video, "url");
			}
			String error = text(root, "error");
			if (error == null && root.get("detail") != null) {
				error = root.get("detail").asText(null);
			}
			return new StatusResult(status != null ? status : "unknown", videoUrl, error);
		}
		catch (Exception ex) {
			log.warn("Higgsfield status poll failed: {}", ex.getMessage());
			return new StatusResult("failed", null, ex.getMessage());
		}
	}

	public StatusResult waitForCompletion(Credentials credentials, String statusUrl, Duration timeout) {
		return waitForCompletion(credentials, statusUrl, timeout, null);
	}

	/**
	 * Poll until terminal or timeout. Returns completed result with valid HTTPS video URL or throws.
	 */
	public StatusResult waitForCompletion(
			Credentials credentials,
			String statusUrl,
			Duration timeout,
			Consumer<String> onStatusUpdate) {
		long deadline = System.nanoTime() + timeout.toNanos();
		long sleepMs = initialPollSleepMs;
		StatusResult last = null;
		String lastReportedStatus = null;
		while (System.nanoTime() < deadline) {
			last = getStatus(credentials, statusUrl);
			String normalized = last.normalizedStatus();
			if (onStatusUpdate != null && !normalized.equals(lastReportedStatus)) {
				lastReportedStatus = normalized;
				onStatusUpdate.accept(normalized);
			}
			if (last.terminal()) {
				if (last.completed()) {
					return last;
				}
				throw new BusinessRuleException(mapTerminalFailure(last));
			}
			try {
				Thread.sleep(sleepMs);
			}
			catch (InterruptedException ie) {
				Thread.currentThread().interrupt();
				throw new BusinessRuleException("Higgsfield generation interrupted.");
			}
			sleepMs = Math.min(10_000L, (long) (sleepMs * 1.4));
		}
		if (onStatusUpdate != null) {
			onStatusUpdate.accept("timeout");
		}
		throw new BusinessRuleException(
				"Higgsfield generation timed out"
						+ (last != null ? " (last status: " + last.normalizedStatus() + ")" : "")
						+ ".");
	}

	public static String mapTerminalFailure(StatusResult result) {
		String status = result.normalizedStatus();
		if ("completed".equals(status) && !isPlayableHttpsUrl(result.videoUrl())) {
			return "Higgsfield completed without returning a playable HTTPS video URL.";
		}
		return switch (status) {
			case "nsfw" -> "Higgsfield blocked this video for content safety (NSFW). Regenerate with adjusted copy.";
			case "canceled", "cancelled" -> "Higgsfield generation was canceled before completion.";
			case "timeout" -> "Higgsfield generation timed out.";
			default -> {
				String reason = result.error() != null && !result.error().isBlank() ? result.error() : status;
				yield "Higgsfield generation failed: " + reason;
			}
		};
	}

	private static String mapSubmitError(int status, String body) {
		if (status == 401 || status == 403) {
			return "Higgsfield rejected the API key. Re-save it in Connections.";
		}
		if (status == 402 || (body != null && body.toLowerCase(Locale.ROOT).contains("balance"))) {
			return "Higgsfield account has insufficient balance.";
		}
		if (status == 429) {
			return "Higgsfield rate limit reached. Wait a moment and try again.";
		}
		return "Higgsfield could not start the video (HTTP " + status + ").";
	}

	private static String text(JsonNode node, String field) {
		if (node == null || field == null) {
			return null;
		}
		JsonNode child = node.get(field);
		if (child == null || child.isNull()) {
			return null;
		}
		String value = child.asText(null);
		return value != null && !value.isBlank() ? value : null;
	}

	private static String truncate(String body) {
		if (body == null) {
			return "";
		}
		return body.length() > 400 ? body.substring(0, 400) + "…" : body;
	}
}
