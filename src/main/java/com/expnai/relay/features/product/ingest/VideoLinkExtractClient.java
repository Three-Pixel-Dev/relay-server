package com.expnai.relay.features.product.ingest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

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
				.version(HttpClient.Version.HTTP_1_1)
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
		return extractAudio(url, null, null);
	}

	public ExtractedAudio extractAudio(String url, BooleanSupplier cancelledCheck) {
		return extractAudio(url, null, cancelledCheck);
	}

	public ExtractedAudio extractAudio(
			String url,
			Integer maxDurationSeconds,
			BooleanSupplier cancelledCheck) {
		if (!isConfigured()) {
			throw new IllegalStateException("Video link extract sidecar is not configured.");
		}
		if (url == null || url.isBlank()) {
			throw new IllegalArgumentException("Missing video URL for audio extraction.");
		}
		if (maxDurationSeconds != null
				&& (maxDurationSeconds <= 0 || maxDurationSeconds > FfmpegAudioService.HARD_MAX_DURATION_SECONDS)) {
			throw new IllegalArgumentException(
					"Requested video duration limit must be between 1 and "
							+ FfmpegAudioService.HARD_MAX_DURATION_SECONDS + " seconds.");
		}
		if (cancelledCheck != null && cancelledCheck.getAsBoolean()) {
			throw new IngestionCancelledException();
		}

		Path tempFile;
		try {
			tempFile = Files.createTempFile("relay_video_link_", ".mp3");
		}
		catch (IOException ex) {
			throw new IllegalArgumentException("Failed to create temp file for video audio.", ex);
		}

		boolean keepTempFile = false;
		CompletableFuture<HttpResponse<InputStream>> responseFuture = null;
		try {
			Map<String, Object> bodyMap = maxDurationSeconds != null
					? Map.of("url", url.trim(), "max_duration_seconds", maxDurationSeconds)
					: Map.of("url", url.trim());
			String payload = objectMapper.writeValueAsString(bodyMap);
			HttpRequest request = HttpRequest.newBuilder()
					.uri(URI.create(baseUrl + "/video-link/extract-audio"))
					.timeout(Duration.ofSeconds(timeoutSeconds))
					.header("X-Worker", workerSecret)
					.header("Content-Type", "application/json")
					.POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
					.build();

			log.info("Video link extract request | url={}", url);
			responseFuture = httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream());
			HttpResponse<InputStream> response = awaitResponseCancellable(responseFuture, cancelledCheck);

			int status = response.statusCode();
			try (InputStream body = response.body()) {
				if (status >= 400) {
					String errBody = body != null
							? readBoundedErrorBodyCancellable(body, cancelledCheck)
							: "";
					log.warn("Video link extract error | status={} | body={}", status, errBody);
					throw new IllegalArgumentException(sanitizeExtractErrorBody(errBody));
				}
				if (body == null) {
					throw new IllegalArgumentException("Video link extract returned an empty response.");
				}
				copyStreamCancellable(body, tempFile, cancelledCheck);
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
		catch (IngestionCancelledException ex) {
			if (responseFuture != null) {
				responseFuture.cancel(true);
			}
			throw ex;
		}
		catch (IllegalArgumentException ex) {
			throw ex;
		}
		catch (InterruptedException ex) {
			if (responseFuture != null) {
				responseFuture.cancel(true);
			}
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

	private HttpResponse<InputStream> awaitResponseCancellable(
			CompletableFuture<HttpResponse<InputStream>> future,
			BooleanSupplier cancelledCheck) throws InterruptedException, ExecutionException, TimeoutException {
		long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
		while (true) {
			if (cancelledCheck != null && cancelledCheck.getAsBoolean()) {
				future.cancel(true);
				throw new IngestionCancelledException();
			}
			long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
			if (remainingMs <= 0) {
				future.cancel(true);
				throw new TimeoutException("Timed out waiting for video link extract sidecar.");
			}
			long waitMs = cancelledCheck != null ? Math.min(250L, remainingMs) : remainingMs;
			try {
				return future.get(waitMs, TimeUnit.MILLISECONDS);
			}
			catch (TimeoutException ex) {
				if (cancelledCheck == null) {
					future.cancel(true);
					throw ex;
				}
				// Re-check cancellation and overall deadline on next tick.
			}
		}
	}

	private static final int MAX_ERROR_BODY_BYTES = 64 * 1024;

	private static String readBoundedErrorBodyCancellable(
			InputStream in,
			BooleanSupplier cancelledCheck) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		copyToOutputCancellable(in, out, MAX_ERROR_BODY_BYTES, cancelledCheck);
		return out.toString(StandardCharsets.UTF_8);
	}

	private static void copyStreamCancellable(
			InputStream in,
			Path targetFile,
			BooleanSupplier cancelledCheck) throws IOException {
		try (OutputStream out = Files.newOutputStream(targetFile)) {
			copyToOutputCancellable(in, out, -1L, cancelledCheck);
		}
	}

	private static void copyToOutputCancellable(
			InputStream in,
			OutputStream out,
			long maxBytes,
			BooleanSupplier cancelledCheck) throws IOException {
		AtomicBoolean done = new AtomicBoolean(false);
		AtomicBoolean cancelledByWatcher = new AtomicBoolean(false);
		Object watcherLock = new Object();
		Thread copyThread = Thread.currentThread();
		Thread watcher = null;
		if (cancelledCheck != null) {
			watcher = Thread.ofVirtual().start(() -> {
				while (!done.get()) {
					if (cancelledCheck.getAsBoolean()) {
						synchronized (watcherLock) {
							if (!done.get()) {
								cancelledByWatcher.set(true);
								copyThread.interrupt();
								try {
									in.close();
								}
								catch (IOException ignored) {
								}
							}
						}
						return;
					}
					LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(250L));
				}
			});
		}

		byte[] buffer = new byte[16 * 1024];
		long written = 0;
		try {
			while (true) {
				if (cancelledByWatcher.get()) {
					Thread.interrupted();
					throw new IngestionCancelledException();
				}
				int toRead = buffer.length;
				if (maxBytes >= 0) {
					long remaining = maxBytes - written;
					if (remaining <= 0) {
						break;
					}
					toRead = (int) Math.min(toRead, remaining);
				}
				int read;
				try {
					read = in.read(buffer, 0, toRead);
				}
				catch (IOException ex) {
					if (cancelledByWatcher.get()) {
						Thread.interrupted();
						throw new IngestionCancelledException();
					}
					throw ex;
				}
				if (read == -1) {
					break;
				}
				if (cancelledByWatcher.get()) {
					Thread.interrupted();
					throw new IngestionCancelledException();
				}
				out.write(buffer, 0, read);
				written += read;
			}
		}
		finally {
			synchronized (watcherLock) {
				done.set(true);
				if (cancelledByWatcher.get()) {
					Thread.interrupted();
				}
			}
			if (watcher != null) {
				LockSupport.unpark(watcher);
			}
		}
		if (cancelledByWatcher.get()) {
			throw new IngestionCancelledException();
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

