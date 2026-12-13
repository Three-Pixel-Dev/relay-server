package com.expnai.relay.features.promote.render.runtime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.promote.render.PromoteRenderProperties;
import com.expnai.relay.features.promote.render.runtime.LocalRenderProcessExecutor.ProcessResult;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.PageMedia;
import com.expnai.relay.features.promote.service.PromoteMediaTokenService;

/**
 * Local FFmpeg-based flip-through renderer for promo Shorts.
 * Renders cover + page images into a 1080x1920 H.264 MP4 with blurred backgrounds,
 * gentle zoom, and slide transitions — no AI, no external API, zero cost.
 */
@Component
public class LocalFlipThroughRenderer {

	private static final Logger log = LoggerFactory.getLogger(LocalFlipThroughRenderer.class);
	private static final int WIDTH = 1080;
	private static final int HEIGHT = 1920;
	private static final int FPS = 30;
	private static final double COVER_DURATION_SEC = 2.5;
	private static final double PAGE_DURATION_SEC = 2.0;
	private static final double TRANSITION_DURATION_SEC = 0.4;
	private static final int MAX_IMAGES = 12;
	private static final long CONCURRENCY_WAIT_SECONDS = 30L;

	private final PromoteRenderProperties properties;
	private final LocalRenderProcessExecutor processExecutor;
	private final FileStorageService fileStorageService;
	private final PromoteMediaTokenService mediaTokenService;
	private final Semaphore concurrencyGate;

	@Value("${relay.public-api-url:}")
	private String publicApiUrl = "";

	public LocalFlipThroughRenderer(
			PromoteRenderProperties properties,
			LocalRenderProcessExecutor processExecutor,
			FileStorageService fileStorageService,
			PromoteMediaTokenService mediaTokenService) {
		this.properties = properties;
		this.processExecutor = processExecutor;
		this.fileStorageService = fileStorageService;
		this.mediaTokenService = mediaTokenService;
		this.concurrencyGate = new Semaphore(properties.getCinematicMaxConcurrency(), true);
	}

	public record FlipRenderOutput(String jobId, String videoUrl, int durationSeconds) {
	}

	public FlipRenderOutput render(Long productId, Long assetId, GroundedMedia media) {
		String baseHttpsUrl = requireHttpsPublicApiUrl();
		List<Path> imagePaths = collectImagePaths(media);
		if (imagePaths.size() < 2) {
			throw new BusinessRuleException(
					"Flip-through requires at least 2 readable product images (cover + pages). Found " + imagePaths.size());
		}

		boolean acquired;
		try {
			acquired = concurrencyGate.tryAcquire(CONCURRENCY_WAIT_SECONDS, TimeUnit.SECONDS);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new BusinessRuleException("Flip-through render was interrupted while waiting for a render slot.");
		}
		if (!acquired) {
			throw new BusinessRuleException("Flip-through renderer is busy (max concurrency reached). Try again shortly.");
		}

		String jobId = "flip-" + productId + "-" + assetId + "-" + UUID.randomUUID().toString().substring(0, 8);
		Path jobDir = resolveWorkRoot().resolve(jobId).normalize();
		try {
			Files.createDirectories(jobDir);
			int durationSeconds = computeDurationSeconds(imagePaths.size());
			Path outputMp4 = jobDir.resolve("output.mp4");

			runFfmpegWithRetries(jobId, jobDir, imagePaths, outputMp4);

			if (!Files.exists(outputMp4) || Files.size(outputMp4) == 0L) {
				throw new BusinessRuleException("Flip-through render produced an empty MP4 output.");
			}
			byte[] mp4Bytes = Files.readAllBytes(outputMp4);
			fileStorageService.storeBytes(productId, "promo-" + assetId + ".mp4", mp4Bytes);

			String sig = mediaTokenService.signVideoAccessSig(productId, assetId);
			String videoUrl = baseHttpsUrl + "/api/public/promote/videos/" + productId + "/" + assetId + "/" + sig;
			return new FlipRenderOutput(jobId, videoUrl, durationSeconds);
		}
		catch (BusinessRuleException ex) {
			throw ex;
		}
		catch (Exception ex) {
			throw new BusinessRuleException("Flip-through render failed: " + ex.getMessage());
		}
		finally {
			deleteDirectoryQuietly(jobDir);
			concurrencyGate.release();
		}
	}

	public List<String> buildFfmpegCommand(Path jobDir, List<Path> imagePaths, Path outputMp4) {
		return buildFfmpegCommandInternal(jobDir, imagePaths, outputMp4, true);
	}

	public int computeDurationSeconds(int imageCount) {
		if (imageCount <= 0) {
			return 0;
		}
		double total = COVER_DURATION_SEC + (imageCount - 1) * PAGE_DURATION_SEC;
		total -= (imageCount - 1) * TRANSITION_DURATION_SEC;
		return Math.max(1, (int) Math.round(total));
	}

	List<String> buildFfmpegCommandInternal(Path jobDir, List<Path> imagePaths, Path outputMp4, boolean useXfade) {
		List<String> cmd = new ArrayList<>();
		cmd.add(properties.getFfmpegBin());
		cmd.add("-y");

		int n = imagePaths.size();
		for (int i = 0; i < n; i++) {
			double dur = (i == 0) ? COVER_DURATION_SEC : PAGE_DURATION_SEC;
			cmd.add("-loop");
			cmd.add("1");
			cmd.add("-framerate");
			cmd.add(String.valueOf(FPS));
			cmd.add("-t");
			cmd.add(String.format(Locale.US, "%.2f", dur));
			cmd.add("-i");
			cmd.add(imagePaths.get(i).toAbsolutePath().toString());
		}

		StringBuilder filter = new StringBuilder();
		for (int i = 0; i < n; i++) {
			double dur = (i == 0) ? COVER_DURATION_SEC : PAGE_DURATION_SEC;
			int frames = (int) Math.round(dur * FPS);
			filter.append(String.format(Locale.US,
					"[%d:v]split=2[a%d][b%d];",
					i, i, i));
			filter.append(String.format(Locale.US,
					"[a%d]scale=%d:%d:force_original_aspect_ratio=increase,crop=%d:%d,boxblur=20:5,eq=brightness=-0.12[bg%d];",
					i, WIDTH, HEIGHT, WIDTH, HEIGHT, i));
			filter.append(String.format(Locale.US,
					"[b%d]scale=%d:%d:force_original_aspect_ratio=decrease,setsar=1[fg%d];",
					i, WIDTH - 80, HEIGHT - 80, i));
			filter.append(String.format(Locale.US,
					"[bg%d][fg%d]overlay=(W-w)/2:(H-h)/2,zoompan=z='1+0.06*on/%d':x='iw/2-(iw/zoom/2)':y='ih/2-(ih/zoom/2)':d=1:s=%dx%d:fps=%d,setsar=1,format=yuv420p[v%d];",
					i, i, frames, WIDTH, HEIGHT, FPS, i));
		}

		if (useXfade && n > 1) {
			double offset = COVER_DURATION_SEC - TRANSITION_DURATION_SEC;
			if (n == 2) {
				filter.append(String.format(Locale.US,
						"[v0][v1]xfade=transition=slideleft:duration=%.2f:offset=%.2f,format=yuv420p[out]",
						TRANSITION_DURATION_SEC, offset));
			}
			else {
				filter.append(String.format(Locale.US,
						"[v0][v1]xfade=transition=slideleft:duration=%.2f:offset=%.2f[x01];",
						TRANSITION_DURATION_SEC, offset));
				double runningDur = COVER_DURATION_SEC + PAGE_DURATION_SEC - TRANSITION_DURATION_SEC;
				for (int i = 2; i < n; i++) {
					String prev = "x" + (i - 2) + (i - 1);
					String label = (i == n - 1) ? "out" : "x" + (i - 1) + i;
					double off = runningDur - TRANSITION_DURATION_SEC;
					if (i == n - 1) {
						filter.append(String.format(Locale.US,
								"[%s][v%d]xfade=transition=slideleft:duration=%.2f:offset=%.2f,format=yuv420p[%s]",
								prev, i, TRANSITION_DURATION_SEC, off, label));
					}
					else {
						filter.append(String.format(Locale.US,
								"[%s][v%d]xfade=transition=slideleft:duration=%.2f:offset=%.2f[%s];",
								prev, i, TRANSITION_DURATION_SEC, off, label));
					}
					runningDur += PAGE_DURATION_SEC - TRANSITION_DURATION_SEC;
				}
			}
		}
		else {
			for (int i = 0; i < n; i++) {
				filter.append("[v").append(i).append("]");
			}
			filter.append("concat=n=").append(n).append(":v=1:a=0,format=yuv420p[out]");
		}

		cmd.add("-filter_complex");
		cmd.add(filter.toString());
		cmd.add("-map");
		cmd.add("[out]");
		cmd.add("-c:v");
		cmd.add("libx264");
		cmd.add("-pix_fmt");
		cmd.add("yuv420p");
		cmd.add("-preset");
		cmd.add("veryfast");
		cmd.add("-crf");
		cmd.add("23");
		cmd.add("-movflags");
		cmd.add("+faststart");
		cmd.add("-an");
		cmd.add(outputMp4.toAbsolutePath().toString());
		return cmd;
	}

	private void runFfmpegWithRetries(String jobId, Path jobDir, List<Path> imagePaths, Path outputMp4) {
		int maxAttempts = properties.getCinematicMaxAttempts();
		Duration timeout = Duration.ofSeconds(properties.getCinematicTimeoutSeconds());
		BusinessRuleException lastFailure = null;

		for (int attempt = 1; attempt <= maxAttempts; attempt++) {
			boolean useXfade = (attempt == 1);
			List<String> cmd = buildFfmpegCommandInternal(jobDir, imagePaths, outputMp4, useXfade);
			try {
				ProcessResult result = processExecutor.execute(cmd, jobDir, timeout);
				if (result.succeeded()) {
					return;
				}
				lastFailure = new BusinessRuleException(
						"Flip-through render failed (ffmpeg exit " + result.exitCode() + "): "
								+ (result.stderr() == null || result.stderr().isBlank() ? "no details" : result.stderr()));
				log.warn("Flip-through render attempt {}/{} failed for job {}: exit={}",
						attempt, maxAttempts, jobId, result.exitCode());
			}
			catch (BusinessRuleException ex) {
				lastFailure = ex;
				log.warn("Flip-through render attempt {}/{} failed for job {}: {}",
						attempt, maxAttempts, jobId, ex.getMessage());
			}
		}
		throw lastFailure != null ? lastFailure : new BusinessRuleException("Flip-through render failed.");
	}

	private List<Path> collectImagePaths(GroundedMedia media) {
		List<Path> paths = new ArrayList<>();
		if (media.coverStorageKey() != null && !media.coverStorageKey().isBlank()) {
			Path coverPath = resolveImagePath(media.coverStorageKey(), media.ownerCoverPath());
			if (coverPath != null) {
				paths.add(coverPath);
			}
		}
		if (media.pages() != null) {
			for (PageMedia page : media.pages()) {
				if (paths.size() >= MAX_IMAGES) {
					break;
				}
				String key = page.graphicStorageKey();
				String ownerPath = page.ownerPagePath();
				if (key == null || key.isBlank()) {
					continue;
				}
				Path pagePath = resolveImagePath(key, ownerPath);
				if (pagePath != null) {
					paths.add(pagePath);
				}
			}
		}
		return paths;
	}

	private Path resolveImagePath(String storageKey, String ownerPath) {
		try {
			if (storageKey != null && !storageKey.isBlank()) {
				Path resolved = fileStorageService.resolvePath(storageKey);
				if (resolved != null && Files.exists(resolved) && Files.isRegularFile(resolved) && Files.size(resolved) > 0) {
					return resolved;
				}
			}
			if (ownerPath != null && !ownerPath.isBlank()) {
				Path direct = Paths.get(ownerPath);
				if (Files.exists(direct) && Files.isRegularFile(direct) && Files.size(direct) > 0) {
					return direct;
				}
			}
		}
		catch (Exception ex) {
			log.debug("Could not resolve image path for key={} owner={}: {}", storageKey, ownerPath, ex.getMessage());
		}
		return null;
	}

	private String requireHttpsPublicApiUrl() {
		String trimmed = publicApiUrl == null ? "" : publicApiUrl.trim();
		if (!trimmed.startsWith("https://")) {
			throw new BusinessRuleException(
					"RELAY_PUBLIC_API_URL must be configured with an HTTPS base URL to serve rendered promo videos.");
		}
		return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
	}

	private Path resolveWorkRoot() {
		return Paths.get(properties.getCinematicWorkDir()).toAbsolutePath().normalize();
	}

	private static void deleteDirectoryQuietly(Path dir) {
		if (dir == null || !Files.exists(dir)) {
			return;
		}
		try (Stream<Path> walk = Files.walk(dir)) {
			walk.sorted(Comparator.reverseOrder()).forEach(path -> {
				try {
					Files.deleteIfExists(path);
				}
				catch (IOException ignored) {
				}
			});
		}
		catch (IOException ignored) {
		}
	}
}
