package com.expnai.relay.features.product.ingest;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

@Service
public class VideoLinkExtractClient {

	private static final Logger log = LoggerFactory.getLogger(VideoLinkExtractClient.class);

	private final ObjectMapper objectMapper;
	private final String baseUrl;
	private final String workerSecret;
	private final long timeoutSeconds;
	private final HttpClient httpClient;

	public record ExtractedAudio(String title, double durationSeconds, Path audioFile) {
	}

	@Autowired
	public VideoLinkExtractClient(
			ObjectMapper objectMapper,
			@Value("${relay.video-link.base-url:}") String baseUrl,
			@Value("${relay.video-link.worker-secret:}") String workerSecret,
			@Value("${relay.video-link.timeout-seconds:600}") long timeoutSeconds) {
		this(objectMapper, baseUrl, workerSecret, timeoutSeconds, HttpClient.newBuilder()
				.connectTimeout(Duration.ofSeconds(20))
				.followRedirects(HttpClient.Redirect.NORMAL)
				.build());
	}

	VideoLinkExtractClient(
			ObjectMapper objectMapper,
			String baseUrl,
			String workerSecret,
			long timeoutSeconds,
			HttpClient httpClient) {
		this.objectMapper = objectMapper;
		this.baseUrl = baseUrl != null ? baseUrl.trim().replaceAll("/+$", "") : "";
		this.workerSecret = workerSecret != null ? workerSecret.trim() : "";
		this.timeoutSeconds = timeoutSeconds > 0 ? timeoutSeconds : 600L;
		this.httpClient = httpClient;
	}

	public boolean isConfigured() {
		return !baseUrl.isBlank() && !workerSecret.isBlank();
	}

	public ExtractedAudio extractAudio(String url) {
		if (!isConfigured()) {
			throw new IllegalStateException("Video link extract sidecar is not configured.");
		}
		if (url == null || url.isBlank()) {
			throw new IllegalArgumentException("Missing video URL for audio extraction.");
		}

		Path tempFile;
		try {
			tempFile = Files.createTempFile("relay_video_link_", ".mp3");
		}
		catch (IOException ex) {
			throw new IllegalArgumentException("Failed to create temp file for video audio.", ex);
		}

		boolean keepTempFile = false;
		try {
			String payload = objectMapper.writeValueAsString(Map.of("url", url.trim()));
			HttpRequest request = HttpRequest.newBuilder()
					.uri(URI.create(baseUrl + "/video-link/extract-audio"))
					.timeout(Duration.ofSeconds(timeoutSeconds))
					.header("X-Worker", workerSecret)
					.header("Content-Type", "application/json")
					.POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
					.build();

			log.info("Video link extract request | url={}", url);
			HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());

			int status = response.statusCode();
			try (InputStream body = response.body()) {
				if (status >= 400) {
					String errBody = body != null
							? new String(body.readAllBytes(), StandardCharsets.UTF_8)
							: "";
					log.warn("Video link extract error | status={} | body={}", status, errBody);
					throw new IllegalArgumentException(sanitizeExtractErrorBody(errBody));
				}
				if (body == null) {
					throw new IllegalArgumentException("Video link extract returned an empty response.");
				}
				Files.copy(body, tempFile, StandardCopyOption.REPLACE_EXISTING);
			}

			long size = Files.size(tempFile);
			if (size <= 0) {
				throw new IllegalArgumentException("Video link extract returned empty audio.");
			}

			String title = parseTitle(response.headers().firstValue("X-Video-Title").orElse(null));
			double durationSeconds = parseDuration(response.headers().firstValue("X-Duration-Seconds").orElse(null));
			log.info("Video link extract OK | title={} | duration={}s | bytes={}", title, durationSeconds, size);
			keepTempFile = true;
			return new ExtractedAudio(title, durationSeconds, tempFile);
		}
		catch (IllegalArgumentException ex) {
			throw ex;
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalArgumentException("Video audio extraction was interrupted.", ex);
		}
		catch (Exception ex) {
			log.warn("Video link extract failed for {}: {}", url, ex.getMessage());
			throw new IllegalArgumentException("Could not download audio from this YouTube link.", ex);
		}
		finally {
			if (!keepTempFile) {
				try {
					Files.deleteIfExists(tempFile);
				}
				catch (IOException ignored) {
				}
			}
		}
	}

	private static String parseTitle(String titleHeader) {
		if (titleHeader == null || titleHeader.isBlank()) {
			return "Untitled";
		}
		try {
			return URLDecoder.decode(titleHeader, StandardCharsets.UTF_8);
		}
		catch (Exception ex) {
			return titleHeader;
		}
	}

	private static double parseDuration(String durationHeader) {
		if (durationHeader == null || durationHeader.isBlank()) {
			return 0.0;
		}
		try {
			double val = Double.parseDouble(durationHeader.trim());
			return (val > 0 && !Double.isNaN(val)) ? val : 0.0;
		}
		catch (NumberFormatException ex) {
			return 0.0;
		}
	}

	/**
	 * Extracts short `detail` from FastAPI JSON and maps yt-dlp traces / bot checks
	 * to a concise user-facing message so raw stack traces never hit the UI.
	 */
	static String sanitizeExtractErrorBody(String body) {
		if (body == null || body.isBlank()) {
			return "Could not download audio from this YouTube link.";
		}
		String extracted = body.trim();
		if (extracted.startsWith("{")) {
			try {
				JsonNode node = new ObjectMapper().readTree(extracted);
				String detail = node.path("detail").asText("").trim();
				if (!detail.isEmpty()) {
					extracted = detail;
				}
			}
			catch (Exception ignored) {
				// Fall through to raw-text sanitization.
			}
		}

		String lower = extracted.toLowerCase(Locale.ROOT);
		if (lower.contains("not a bot")
				|| lower.contains("sign in to confirm")
				|| lower.contains("youtube blocked")
				|| lower.contains("cookies")
				|| lower.contains("http error 403")) {
			return "YouTube blocked automated audio download for this video. Try adding captions or uploading the audio file.";
		}
		if (lower.contains("exceeds maximum length")) {
			return extracted.length() > 200 ? extracted.substring(0, 200) + "…" : extracted;
		}
		if (lower.contains("private video") || lower.contains("video unavailable")) {
			return "This YouTube video is private or unavailable.";
		}
		if (lower.contains("traceback")
				|| lower.contains("yt-dlp")
				|| lower.contains("error: [youtube]")
				|| extracted.contains("\n")) {
			return "Could not download audio from this YouTube link.";
		}
		return extracted.length() > 220 ? extracted.substring(0, 220) + "…" : extracted;
	}
}

