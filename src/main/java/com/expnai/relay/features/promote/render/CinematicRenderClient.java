package com.expnai.relay.features.promote.render;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.features.promote.higgsfield.HiggsfieldClient;
import com.expnai.relay.features.promote.render.CinematicScenePlanner.StoryboardPlan;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * HTTP client for the Remotion cinematic promo renderer sidecar ({@code relay-promo-renderer}).
 * Enforces strict timeouts, bounded retries, and HTTPS playable output URL validation.
 */
@Component
public class CinematicRenderClient {

	private static final Logger log = LoggerFactory.getLogger(CinematicRenderClient.class);

	private final ObjectMapper objectMapper;
	private final PromoteRenderProperties properties;
	private final HttpClient http;

	@Autowired
	public CinematicRenderClient(ObjectMapper objectMapper, PromoteRenderProperties properties) {
		this(objectMapper, properties, HttpClient.newBuilder()
				.version(HttpClient.Version.HTTP_1_1)
				.connectTimeout(Duration.ofSeconds(10))
				.build());
	}

	CinematicRenderClient(ObjectMapper objectMapper, PromoteRenderProperties properties, HttpClient http) {
		this.objectMapper = objectMapper;
		this.properties = properties;
		this.http = http;
	}

	public record WorkerRenderResponse(String jobId, String videoUrl) {
	}

	public WorkerRenderResponse renderComposition(
			Long productId,
			Long assetId,
			String productTitle,
			String clipTitle,
			StoryboardPlan storyboard,
			String voiceStatus) {
		if (!properties.isCinematicWorkerConfigured()) {
			throw new BusinessRuleException(
					"Cinematic promo renderer is not configured (RELAY_PROMOTE_CINEMATIC_WORKER_URL is missing).");
		}

		String jobId = "remotion-" + productId + "-" + assetId + "-" + UUID.randomUUID().toString().substring(0, 8);
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("jobId", jobId);
		payload.put("productId", productId);
		payload.put("assetId", assetId);
		payload.put("composition", "PromoShort");
		payload.put("aspectRatio", "9:16");
		payload.put("fps", 30);
		payload.put("width", 1080);
		payload.put("height", 1920);
		payload.put("productTitle", productTitle);
		payload.put("clipTitle", clipTitle);
		payload.put("voiceStatus", voiceStatus);
		payload.put("totalDurationSec", storyboard.totalDurationSec());
		payload.put("scenes", storyboard.scenes());
		payload.put("captions", storyboard.captions());

		int maxAttempts = properties.getCinematicMaxAttempts();
		RuntimeException lastFailure = null;
		for (int attempt = 1; attempt <= maxAttempts; attempt++) {
			try {
				return sendRenderRequest(jobId, payload);
			}
			catch (BusinessRuleException ex) {
				lastFailure = ex;
				// Don't retry client/auth/config errors (4xx)
				if (ex.getMessage() != null && (ex.getMessage().contains("401") || ex.getMessage().contains("403")
						|| ex.getMessage().contains("400") || ex.getMessage().contains("not configured"))) {
					throw ex;
				}
				log.warn("Cinematic render attempt {}/{} failed for job {}: {}", attempt, maxAttempts, jobId, ex.getMessage());
			}
		}
		throw lastFailure != null ? lastFailure : new BusinessRuleException("Cinematic promo render failed.");
	}

	private WorkerRenderResponse sendRenderRequest(String jobId, Map<String, Object> payload) {
		try {
			String json = objectMapper.writeValueAsString(payload);
			HttpRequest.Builder builder = HttpRequest.newBuilder()
					.uri(URI.create(properties.getCinematicWorkerUrl()))
					.timeout(Duration.ofSeconds(properties.getCinematicTimeoutSeconds()))
					.header("Content-Type", "application/json")
					.header("Accept", "application/json")
					.POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
			if (!properties.getCinematicWorkerSecret().isEmpty()) {
				builder.header("Authorization", "Bearer " + properties.getCinematicWorkerSecret());
			}
			HttpResponse<String> resp = http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			int status = resp.statusCode();
			if (status < 200 || status >= 300) {
				throw new BusinessRuleException("Cinematic render worker failed (HTTP " + status + ").");
			}
			JsonNode root = objectMapper.readTree(resp.body() == null ? "{}" : resp.body());
			String returnedJobId = root.path("jobId").asText(jobId);
			String videoUrl = root.path("videoUrl").asText("").trim();
			if (!HiggsfieldClient.isPlayableHttpsUrl(videoUrl)) {
				throw new BusinessRuleException("Cinematic render worker did not return a playable HTTPS video URL.");
			}
			return new WorkerRenderResponse(returnedJobId, videoUrl);
		}
		catch (BusinessRuleException ex) {
			throw ex;
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new BusinessRuleException("Cinematic promo render was interrupted.");
		}
		catch (Exception ex) {
			throw new BusinessRuleException("Cinematic render worker request failed: " + ex.getClass().getSimpleName());
		}
	}
}
