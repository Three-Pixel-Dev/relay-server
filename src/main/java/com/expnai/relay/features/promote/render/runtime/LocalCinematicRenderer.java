package com.expnai.relay.features.promote.render.runtime;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import javax.imageio.ImageIO;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.promote.render.CinematicRenderer;
import com.expnai.relay.features.promote.render.CinematicScenePlanner.PromoScene;
import com.expnai.relay.features.promote.render.CinematicScenePlanner.StoryboardPlan;
import com.expnai.relay.features.promote.render.PromoteRenderProperties;
import com.expnai.relay.features.promote.render.runtime.LocalRenderProcessExecutor.ProcessResult;
import com.expnai.relay.features.promote.service.PromoteMediaTokenService;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.annotation.PostConstruct;

/**
 * In-process cinematic promo renderer running directly inside {@code relay-server}.
 * Stages scene frames + optional ElevenLabs audio under a controlled temp work directory,
 * invokes local FFmpeg with bounded concurrency/timeout/retries, stores the final MP4 via
 * {@link FileStorageService}, and always cleans up temporary work directories.
 */
@Component
public class LocalCinematicRenderer implements CinematicRenderer {

	private static final Logger log = LoggerFactory.getLogger(LocalCinematicRenderer.class);
	private static final int WIDTH = 1080;
	private static final int HEIGHT = 1920;
	private static final long STALE_WORKDIR_HOURS = 2L;
	private static final long CONCURRENCY_WAIT_SECONDS = 30L;

	private final ObjectMapper objectMapper;
	private final PromoteRenderProperties properties;
	private final LocalRenderProcessExecutor processExecutor;
	private final FileStorageService fileStorageService;
	private final PromoteMediaTokenService mediaTokenService;
	private final Semaphore concurrencyGate;

	@Value("${relay.public-api-url:}")
	private String publicApiUrl = "";

	public LocalCinematicRenderer(
			ObjectMapper objectMapper,
			PromoteRenderProperties properties,
			LocalRenderProcessExecutor processExecutor,
			FileStorageService fileStorageService,
			PromoteMediaTokenService mediaTokenService) {
		this.objectMapper = objectMapper;
		this.properties = properties;
		this.processExecutor = processExecutor;
		this.fileStorageService = fileStorageService;
		this.mediaTokenService = mediaTokenService;
		this.concurrencyGate = new Semaphore(properties.getCinematicMaxConcurrency(), true);
	}

	@PostConstruct
	void checkPrerequisitesOnStartup() {
		if (properties.mode() == PromoteRenderProperties.EngineMode.HIGGSFIELD) {
			return;
		}
		try {
			Files.createDirectories(resolveWorkRoot());
			ProcessResult version = processExecutor.execute(
					List.of(properties.getFfmpegBin(), "-version"), null, Duration.ofSeconds(10));
			if (!version.succeeded()) {
				log.warn("Local cinematic renderer prerequisite check failed: {} exited {}",
						properties.getFfmpegBin(), version.exitCode());
			}
			else {
				log.info("Local cinematic renderer ready (ffmpeg={}, workDir={}, maxConcurrency={})",
						properties.getFfmpegBin(), resolveWorkRoot(), properties.getCinematicMaxConcurrency());
			}
		}
		catch (Exception ex) {
			log.warn("Local cinematic renderer prerequisite check warning: {}", ex.getMessage());
		}
	}

	@Override
	public RenderOutput renderComposition(
			Long productId,
			Long assetId,
			String productTitle,
			String clipTitle,
			StoryboardPlan storyboard,
			String voiceStatus) {
		String baseHttpsUrl = requireHttpsPublicApiUrl();
		if (storyboard == null || storyboard.scenes() == null || storyboard.scenes().isEmpty()) {
			throw new BusinessRuleException("Cinematic storyboard has no scenes to render.");
		}

		boolean acquired;
		try {
			acquired = concurrencyGate.tryAcquire(CONCURRENCY_WAIT_SECONDS, TimeUnit.SECONDS);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new BusinessRuleException("Local cinematic render was interrupted while waiting for a render slot.");
		}
		if (!acquired) {
			throw new BusinessRuleException(
					"Local cinematic renderer is busy (max concurrency reached). Try again shortly.");
		}

		String jobId = "local-" + productId + "-" + assetId + "-" + UUID.randomUUID().toString().substring(0, 8);
		Path jobDir = resolveWorkRoot().resolve(jobId).normalize();
		try {
			Files.createDirectories(jobDir);
			stageStoryboardMetadata(jobDir, jobId, productId, assetId, productTitle, clipTitle, storyboard, voiceStatus);

			List<Path> framePaths = renderSceneFrames(jobDir, productTitle, storyboard.scenes());
			List<Path> audioPaths = writeSceneAudios(jobDir, storyboard.scenes());
			Path concatList = writeConcatManifest(jobDir, framePaths, storyboard.scenes());
			Path outputMp4 = jobDir.resolve("output.mp4");

			runFfmpegWithRetries(jobId, jobDir, concatList, audioPaths, outputMp4);

			if (!Files.exists(outputMp4) || Files.size(outputMp4) == 0L) {
				throw new BusinessRuleException("Local cinematic render produced an empty MP4 output.");
			}
			byte[] mp4Bytes = Files.readAllBytes(outputMp4);
			fileStorageService.storeBytes(productId, "promo-" + assetId + ".mp4", mp4Bytes);

			String sig = mediaTokenService.signVideoAccessSig(productId, assetId);
			String videoUrl = baseHttpsUrl + "/api/public/promote/videos/" + productId + "/" + assetId + "/" + sig;
			return new RenderOutput(jobId, videoUrl);
		}
		catch (BusinessRuleException ex) {
			throw ex;
		}
		catch (Exception ex) {
			throw new BusinessRuleException("Local cinematic render failed: " + ex.getMessage());
		}
		finally {
			deleteDirectoryQuietly(jobDir);
			concurrencyGate.release();
		}
	}

	/** Periodic sweeper removing any orphaned render work directories older than 2 hours. */
	@Scheduled(fixedDelay = 3_600_000L)
	public void cleanupStaleWorkDirs() {
		Path root = resolveWorkRoot();
		if (!Files.exists(root) || !Files.isDirectory(root)) {
			return;
		}
		Instant cutoff = Instant.now().minus(Duration.ofHours(STALE_WORKDIR_HOURS));
		try (Stream<Path> children = Files.list(root)) {
			children.filter(Files::isDirectory).forEach(dir -> {
				try {
					if (Files.getLastModifiedTime(dir).toInstant().isBefore(cutoff)) {
						deleteDirectoryQuietly(dir);
					}
				}
				catch (IOException ignored) {
				}
			});
		}
		catch (IOException ignored) {
		}
	}

	private void runFfmpegWithRetries(
			String jobId,
			Path jobDir,
			Path concatList,
			List<Path> audioPaths,
			Path outputMp4) {
		int maxAttempts = properties.getCinematicMaxAttempts();
		Duration timeout = Duration.ofSeconds(properties.getCinematicTimeoutSeconds());
		BusinessRuleException lastFailure = null;

		for (int attempt = 1; attempt <= maxAttempts; attempt++) {
			List<String> cmd = buildFfmpegCommand(concatList, audioPaths, jobDir, outputMp4);
			try {
				ProcessResult result = processExecutor.execute(cmd, jobDir, timeout);
				if (result.succeeded()) {
					return;
				}
				lastFailure = new BusinessRuleException(
						"Local cinematic render failed (ffmpeg exit " + result.exitCode() + "): "
								+ (result.stderr() == null || result.stderr().isBlank() ? "no details" : result.stderr()));
				log.warn("Local cinematic render attempt {}/{} failed for job {}: exit={}",
						attempt, maxAttempts, jobId, result.exitCode());
			}
			catch (BusinessRuleException ex) {
				lastFailure = ex;
				log.warn("Local cinematic render attempt {}/{} failed for job {}: {}",
						attempt, maxAttempts, jobId, ex.getMessage());
			}
		}
		throw lastFailure != null ? lastFailure : new BusinessRuleException("Local cinematic render failed.");
	}

	private List<String> buildFfmpegCommand(
			Path concatList,
			List<Path> audioPaths,
			Path jobDir,
			Path outputMp4) {
		List<String> cmd = new ArrayList<>();
		cmd.add(properties.getFfmpegBin());
		cmd.add("-y");
		cmd.add("-f");
		cmd.add("concat");
		cmd.add("-safe");
		cmd.add("0");
		cmd.add("-i");
		cmd.add(concatList.toAbsolutePath().toString());

		if (!audioPaths.isEmpty()) {
			Path audioConcat = jobDir.resolve("audio.txt");
			StringBuilder ab = new StringBuilder();
			for (Path audio : audioPaths) {
				ab.append("file '").append(audio.toAbsolutePath().toString().replace("'", "'\\''")).append("'\n");
			}
			try {
				Files.writeString(audioConcat, ab.toString(), StandardCharsets.UTF_8);
			}
			catch (IOException ex) {
				throw new BusinessRuleException("Could not write voice-over manifest: " + ex.getMessage());
			}
			cmd.add("-f");
			cmd.add("concat");
			cmd.add("-safe");
			cmd.add("0");
			cmd.add("-i");
			cmd.add(audioConcat.toAbsolutePath().toString());
		}

		cmd.add("-vf");
		cmd.add("scale=" + WIDTH + ":" + HEIGHT + ":force_original_aspect_ratio=decrease,pad="
				+ WIDTH + ":" + HEIGHT + ":(ow-iw)/2:(oh-ih)/2,fps=30,format=yuv420p");
		cmd.add("-c:v");
		cmd.add("libx264");
		cmd.add("-profile:v");
		cmd.add("main");
		cmd.add("-level");
		cmd.add("4.0");
		cmd.add("-pix_fmt");
		cmd.add("yuv420p");
		cmd.add("-preset");
		cmd.add("veryfast");
		cmd.add("-movflags");
		cmd.add("+faststart");
		if (!audioPaths.isEmpty()) {
			cmd.add("-c:a");
			cmd.add("aac");
			cmd.add("-b:a");
			cmd.add("128k");
			cmd.add("-ar");
			cmd.add("44100");
			cmd.add("-ac");
			cmd.add("2");
			cmd.add("-shortest");
		}
		else {
			cmd.add("-an");
		}
		cmd.add(outputMp4.toAbsolutePath().toString());
		return cmd;
	}

	private void stageStoryboardMetadata(
			Path jobDir,
			String jobId,
			Long productId,
			Long assetId,
			String productTitle,
			String clipTitle,
			StoryboardPlan storyboard,
			String voiceStatus) throws IOException {
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("jobId", jobId);
		meta.put("productId", productId);
		meta.put("assetId", assetId);
		meta.put("productTitle", productTitle);
		meta.put("clipTitle", clipTitle);
		meta.put("voiceStatus", voiceStatus);
		meta.put("totalDurationSec", storyboard.totalDurationSec());
		meta.put("scenes", storyboard.scenes());
		meta.put("captions", storyboard.captions());
		Files.writeString(jobDir.resolve("storyboard.json"),
				objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(meta),
				StandardCharsets.UTF_8);
	}

	private List<Path> renderSceneFrames(Path jobDir, String productTitle, List<PromoScene> scenes) throws IOException {
		List<Path> frames = new ArrayList<>(scenes.size());
		for (int i = 0; i < scenes.size(); i++) {
			PromoScene scene = scenes.get(i);
			Path framePath = jobDir.resolve("scene-" + i + ".png");
			BufferedImage img = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
			Graphics2D g = img.createGraphics();
			try {
				g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
				g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
				g.setColor(new Color(0x0F, 0x11, 0x17));
				g.fillRect(0, 0, WIDTH, HEIGHT);

				// Safe-zone top badge
				g.setColor(new Color(0x27, 0x2B, 0x38));
				g.fillRoundRect(64, 150, 360, 58, 28, 28);
				g.setColor(new Color(0xF8, 0xFA, 0xFC));
				g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 26));
				g.drawString(scene.beat().toUpperCase(Locale.ROOT), 92, 188);

				// Kinetic headline
				g.setColor(Color.WHITE);
				g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 56));
				drawWrapped(g, scene.headline() != null && !scene.headline().isBlank() ? scene.headline() : productTitle,
						64, 280, WIDTH - 200, 68, 3);

				// Center editorial card
				g.setColor(new Color(0x18, 0x1B, 0x24));
				g.fillRoundRect(64, 520, WIDTH - 180, 920, 32, 32);
				g.setColor(new Color(0x2E, 0x34, 0x45));
				g.drawRoundRect(64, 520, WIDTH - 180, 920, 32, 32);

				g.setColor(new Color(0xE2, 0xE8, 0xF0));
				g.setFont(new Font(Font.SERIF, Font.PLAIN, 42));
				drawWrapped(g, scene.narration(), 112, 650, WIDTH - 276, 58, 10);

				// Bottom safe-zone caption pill
				g.setColor(new Color(0x0B, 0x0D, 0x12));
				g.fillRoundRect(56, HEIGHT - 300, WIDTH - 170, 120, 22, 22);
				g.setColor(Color.WHITE);
				g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 32));
				drawWrapped(g, productTitle, 84, HEIGHT - 230, WIDTH - 226, 42, 2);
			}
			finally {
				g.dispose();
			}
			ImageIO.write(img, "png", framePath.toFile());
			frames.add(framePath);
		}
		return frames;
	}

	private List<Path> writeSceneAudios(Path jobDir, List<PromoScene> scenes) throws IOException {
		List<Path> audios = new ArrayList<>();
		for (int i = 0; i < scenes.size(); i++) {
			String b64 = scenes.get(i).audioBase64();
			if (b64 == null || b64.isBlank()) {
				continue;
			}
			Path audioPath = jobDir.resolve("voice-" + i + ".mp3");
			Files.write(audioPath, Base64.getDecoder().decode(b64));
			audios.add(audioPath);
		}
		return audios;
	}

	private Path writeConcatManifest(Path jobDir, List<Path> frames, List<PromoScene> scenes) throws IOException {
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < frames.size(); i++) {
			double dur = i < scenes.size() ? Math.max(2.0, scenes.get(i).durationSec()) : 3.5;
			sb.append("file '").append(frames.get(i).toAbsolutePath().toString().replace("'", "'\\''")).append("'\n");
			sb.append(String.format(Locale.US, "duration %.2f\n", dur));
		}
		if (!frames.isEmpty()) {
			sb.append("file '").append(frames.get(frames.size() - 1).toAbsolutePath().toString().replace("'", "'\\''"))
					.append("'\n");
		}
		Path manifest = jobDir.resolve("frames.txt");
		Files.writeString(manifest, sb.toString(), StandardCharsets.UTF_8);
		return manifest;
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

	private static void drawWrapped(
			Graphics2D g, String text, int x, int startY, int maxWidth, int lineHeight, int maxLines) {
		if (text == null || text.isBlank()) {
			return;
		}
		FontMetrics fm = g.getFontMetrics();
		String[] words = text.trim().split("\\s+");
		StringBuilder line = new StringBuilder();
		int y = startY;
		int lines = 0;
		for (String word : words) {
			String candidate = line.isEmpty() ? word : line + " " + word;
			if (fm.stringWidth(candidate) <= maxWidth) {
				line = new StringBuilder(candidate);
			}
			else {
				if (lines + 1 >= maxLines) {
					g.drawString(line + "…", x, y);
					return;
				}
				g.drawString(line.toString(), x, y);
				y += lineHeight;
				lines++;
				line = new StringBuilder(word);
			}
		}
		if (!line.isEmpty() && lines < maxLines) {
			g.drawString(line.toString(), x, y);
		}
	}
}
