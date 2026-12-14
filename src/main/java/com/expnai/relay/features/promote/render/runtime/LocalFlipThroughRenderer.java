package com.expnai.relay.features.promote.render.runtime;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.promote.music.MusicLibrary;
import com.expnai.relay.features.promote.music.MusicMoodMatcher;
import com.expnai.relay.features.promote.music.MusicProperties;
import com.expnai.relay.features.promote.render.PromoteRenderProperties;
import com.expnai.relay.features.promote.render.runtime.FlipThroughTimeline.Segment;
import com.expnai.relay.features.promote.render.runtime.FlipThroughTimeline.Timeline;
import com.expnai.relay.features.promote.render.runtime.LocalRenderProcessExecutor.ProcessResult;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.CoverMedia;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.PageMedia;
import com.expnai.relay.features.promote.service.PromoteMediaTokenService;

/**
 * Local Java2D + FFmpeg flip-through renderer for promo Shorts.
 * Generates frames in-process using sub-pixel transforms (no jitter),
 * then encodes with FFmpeg. No AI, no external API, zero cost.
 */
@Component
public class LocalFlipThroughRenderer {

	private static final Logger log = LoggerFactory.getLogger(LocalFlipThroughRenderer.class);
	private static final int WIDTH = 1080;
	private static final int HEIGHT = 1920;
	private static final int FPS = FlipThroughTimeline.FPS;
	/** Safety-net slot wait: with renders serialized on promoRenderTaskExecutor this never triggers in practice. */
	private static final long CONCURRENCY_WAIT_MINUTES = 20L;
	private static final float JPEG_QUALITY = 0.92f;

	private final PromoteRenderProperties properties;
	private final LocalRenderProcessExecutor processExecutor;
	private final FileStorageService fileStorageService;
	private final PromoteMediaTokenService mediaTokenService;
	private final MusicProperties musicProperties;
	private final MusicLibrary musicLibrary;
	private final MusicMoodMatcher musicMoodMatcher;
	private final Semaphore concurrencyGate;

	@Value("${relay.public-api-url:}")
	private String publicApiUrl = "";

	public LocalFlipThroughRenderer(
			PromoteRenderProperties properties,
			LocalRenderProcessExecutor processExecutor,
			FileStorageService fileStorageService,
			PromoteMediaTokenService mediaTokenService,
			MusicProperties musicProperties,
			MusicLibrary musicLibrary,
			MusicMoodMatcher musicMoodMatcher) {
		this.properties = properties;
		this.processExecutor = processExecutor;
		this.fileStorageService = fileStorageService;
		this.mediaTokenService = mediaTokenService;
		this.musicProperties = musicProperties;
		this.musicLibrary = musicLibrary;
		this.musicMoodMatcher = musicMoodMatcher;
		this.concurrencyGate = new Semaphore(properties.getCinematicMaxConcurrency(), true);
	}

	public record FlipRenderOutput(String jobId, String videoUrl, int durationSeconds, Integer coverVariant) {
		public FlipRenderOutput(String jobId, String videoUrl, int durationSeconds) {
			this(jobId, videoUrl, durationSeconds, null);
		}
	}

	public FlipRenderOutput render(Long productId, Long assetId, GroundedMedia media) {
		return render(productId, assetId, media, null, 0);
	}

	public FlipRenderOutput render(Long productId, Long assetId, GroundedMedia media, String clipTitle) {
		return render(productId, assetId, media, clipTitle, 0);
	}

	public FlipRenderOutput render(Long productId, Long assetId, GroundedMedia media, String clipTitle, int variantIndex) {
		String baseHttpsUrl = requireHttpsPublicApiUrl();
		ResolvedCover resolvedCover = resolveCoverForVariant(media, variantIndex);
		Path coverPath = resolvedCover != null ? resolvedCover.path() : null;
		Integer usedCoverVariant = resolvedCover != null ? resolvedCover.variantIndex() : null;

		List<Path> usablePagePaths = collectReadablePagePaths(media);
		List<Path> selectedPagePaths = FlipThroughVariantSelector.selectPages(usablePagePaths, variantIndex);
		boolean hasCover = coverPath != null;
		boolean coverLast = hasCover && FlipThroughVariantSelector.isCoverLast(variantIndex);
		boolean zoomOut = FlipThroughVariantSelector.isZoomOut(variantIndex);
		List<Path> imagePaths = FlipThroughVariantSelector.orderSequence(coverPath, selectedPagePaths, variantIndex);
		if (imagePaths.size() < 2) {
			throw new BusinessRuleException(
					"Flip-through requires at least 2 readable product images (cover + pages). Found " + imagePaths.size());
		}

		MusicLibrary.Track selectedTrack = resolveMusicTrack(assetId, media, clipTitle);

		boolean acquired;
		try {
			acquired = concurrencyGate.tryAcquire(CONCURRENCY_WAIT_MINUTES, TimeUnit.MINUTES);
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

			Timeline timeline = FlipThroughTimeline.build(imagePaths.size(), coverLast);
			int durationSeconds = (int) Math.round(timeline.durationSeconds());

			long frameGenStart = System.currentTimeMillis();
			Path framesDir = jobDir.resolve("frames");
			Files.createDirectories(framesDir);
			generateFrames(imagePaths, timeline, framesDir, zoomOut);
			long frameGenMs = System.currentTimeMillis() - frameGenStart;
			log.info("Flip-through frame generation completed for job {} (variant={} coverVariant={} coverLast={} zoomOut={}): {} frames in {}ms",
					jobId, variantIndex, usedCoverVariant, coverLast, zoomOut, timeline.totalFrames(), frameGenMs);

			Path outputMp4 = jobDir.resolve("output.mp4");
			long ffmpegStart = System.currentTimeMillis();
			runFfmpegEncode(jobId, jobDir, framesDir, outputMp4, selectedTrack, timeline.totalFrames());
			long ffmpegMs = System.currentTimeMillis() - ffmpegStart;
			log.info("Flip-through ffmpeg encode completed for job {}: {}ms", jobId, ffmpegMs);

			if (!Files.exists(outputMp4) || Files.size(outputMp4) == 0L) {
				throw new BusinessRuleException("Flip-through render produced an empty MP4 output.");
			}
			byte[] mp4Bytes = Files.readAllBytes(outputMp4);
			fileStorageService.storeBytes(productId, "promo-" + assetId + ".mp4", mp4Bytes);

			String sig = mediaTokenService.signVideoAccessSig(productId, assetId);
			String videoUrl = baseHttpsUrl + "/api/public/promote/videos/" + productId + "/" + assetId + "/" + sig;
			return new FlipRenderOutput(jobId, videoUrl, durationSeconds, usedCoverVariant);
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

	/** Public for testing: compute duration from timeline. */
	public int computeDurationSeconds(int imageCount) {
		if (imageCount < 2) {
			return 0;
		}
		Timeline t = FlipThroughTimeline.build(imageCount);
		return (int) Math.round(t.durationSeconds());
	}

	private void generateFrames(List<Path> imagePaths, Timeline timeline, Path framesDir, boolean zoomOut) throws IOException {
		PageTurnFrameComposer composer = new PageTurnFrameComposer();
		int turnFrames = (int) Math.round(FlipThroughTimeline.TURN_SEC * FPS);

		// Load only the chosen source images for this variant (<= MAX_IMAGES)
		List<BufferedImage> sources = new ArrayList<>();
		for (Path p : imagePaths) {
			sources.add(ImageIO.read(p.toFile()));
		}

		// Prepare backgrounds and pages (cache all since MAX_IMAGES=9)
		List<BufferedImage> bgs = new ArrayList<>();
		List<BufferedImage> pages = new ArrayList<>();
		for (BufferedImage src : sources) {
			bgs.add(composer.prepareBackground(src));
			pages.add(composer.preparePage(src));
		}

		ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
		ImageWriteParam writeParam = writer.getDefaultWriteParam();
		writeParam.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
		writeParam.setCompressionQuality(JPEG_QUALITY);

		int frameIdx = 0;
		List<Segment> segments = timeline.segments();
		for (int s = 0; s < segments.size(); s++) {
			Segment seg = segments.get(s);
			BufferedImage bg = bgs.get(seg.imageIndex());
			BufferedImage page = pages.get(seg.imageIndex());

			// Hold frames
			for (int f = 0; f < seg.holdFrames(); f++) {
				double progress = seg.holdFrames() > 1 ? (double) f / (seg.holdFrames() - 1) : 1.0;
				BufferedImage frame = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
				Graphics2D g = frame.createGraphics();
				composer.renderHoldFrame(g, bg, page, progress, zoomOut);
				g.dispose();
				writeFrame(writer, writeParam, frame, framesDir, frameIdx++);
			}

			// Turn frames (except after last segment)
			if (s < segments.size() - 1) {
				Segment nextSeg = segments.get(s + 1);
				BufferedImage nextBg = bgs.get(nextSeg.imageIndex());
				BufferedImage nextPage = pages.get(nextSeg.imageIndex());
				for (int f = 0; f < turnFrames; f++) {
					double p = (double) f / (turnFrames - 1);
					BufferedImage frame = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
					Graphics2D g = frame.createGraphics();
					composer.renderTurnFrame(g, bg, nextBg, page, nextPage, p, zoomOut);
					g.dispose();
					writeFrame(writer, writeParam, frame, framesDir, frameIdx++);
				}
			}
		}
		writer.dispose();
	}

	private static void writeFrame(ImageWriter writer, ImageWriteParam param, BufferedImage frame,
			Path framesDir, int idx) throws IOException {
		Path framePath = framesDir.resolve(String.format(Locale.US, "f_%05d.jpg", idx));
		try (ImageOutputStream ios = ImageIO.createImageOutputStream(framePath.toFile())) {
			writer.setOutput(ios);
			writer.write(null, new IIOImage(frame, null, null), param);
		}
	}

	private MusicLibrary.Track resolveMusicTrack(Long assetId, GroundedMedia media, String clipTitle) {
		if (!musicProperties.isEnabled() || assetId == null) return null;
		String productTitle = media != null ? media.productTitle() : null;
		String productTopic = media != null ? media.productTopic() : null;
		MusicMoodMatcher.Mood mood = musicMoodMatcher.match(productTitle, productTopic, clipTitle);
		List<MusicLibrary.Track> candidates = new ArrayList<>(musicLibrary.enabledTracks(mood.name()));
		MusicMoodMatcher.Mood poolMood = mood;
		if (candidates.isEmpty()) {
			// Fallback for ANY mood with an empty pool (not just DEFAULT): UPBEAT -> CALM -> any enabled
			candidates = new ArrayList<>(musicLibrary.enabledTracks(MusicMoodMatcher.Mood.UPBEAT.name()));
			poolMood = MusicMoodMatcher.Mood.UPBEAT;
			if (candidates.isEmpty()) {
				candidates = new ArrayList<>(musicLibrary.enabledTracks(MusicMoodMatcher.Mood.CALM.name()));
				poolMood = MusicMoodMatcher.Mood.CALM;
			}
			if (candidates.isEmpty()) {
				candidates = new ArrayList<>(musicLibrary.enabledTracks(null));
				poolMood = null;
			}
		}
		if (candidates.isEmpty()) return null;
		log.info("Music mood matched '{}' for asset {}, using pool '{}'",
				mood, assetId, poolMood != null ? poolMood.name() : "any");
		candidates.sort(java.util.Comparator.comparing(MusicLibrary.Track::openverseId));
		int index = Math.floorMod(assetId.intValue(), candidates.size());
		return candidates.get(index);
	}

	private void runFfmpegEncode(String jobId, Path jobDir, Path framesDir, Path outputMp4,
			MusicLibrary.Track track, int totalFrames) {
		int maxAttempts = properties.getCinematicMaxAttempts();
		Duration timeout = Duration.ofSeconds(properties.getCinematicTimeoutSeconds());
		BusinessRuleException lastFailure = null;

		boolean useMusic = track != null;
		for (int attempt = 1; attempt <= maxAttempts; attempt++) {
			List<String> cmd;
			if (useMusic) {
				cmd = buildMusicCommand(framesDir, outputMp4, track, totalFrames);
			} else {
				cmd = buildSilentCommand(framesDir, outputMp4);
			}
			try {
				ProcessResult result = processExecutor.execute(cmd, jobDir, timeout);
				if (result.succeeded()) {
					return;
				}
				lastFailure = new BusinessRuleException(
						"Flip-through render failed (ffmpeg exit " + result.exitCode() + "): "
								+ (result.stderr() == null || result.stderr().isBlank() ? "no details" : result.stderr()));
				log.warn("Flip-through ffmpeg attempt {}/{} failed for job {}: exit={}",
						attempt, maxAttempts, jobId, result.exitCode());
				if (useMusic) {
					log.warn("Music encode failed for job {}, retrying without music", jobId);
					useMusic = false;
				}
			}
			catch (BusinessRuleException ex) {
				lastFailure = ex;
				log.warn("Flip-through ffmpeg attempt {}/{} failed for job {}: {}",
						attempt, maxAttempts, jobId, ex.getMessage());
				if (useMusic) {
					log.warn("Music encode failed for job {}, retrying without music", jobId);
					useMusic = false;
				}
			}
		}
		throw lastFailure != null ? lastFailure : new BusinessRuleException("Flip-through render failed.");
	}

	private List<String> buildSilentCommand(Path framesDir, Path outputMp4) {
		return List.of(
				properties.getFfmpegBin(), "-y",
				"-framerate", String.valueOf(FPS),
				"-i", framesDir.resolve("f_%05d.jpg").toAbsolutePath().toString(),
				"-c:v", "libx264",
				"-pix_fmt", "yuv420p",
				"-preset", "veryfast",
				"-crf", "20",
				"-movflags", "+faststart",
				"-an",
				outputMp4.toAbsolutePath().toString());
	}

	private List<String> buildMusicCommand(Path framesDir, Path outputMp4, MusicLibrary.Track track, int totalFrames) {
		double durationSec = (double) totalFrames / FPS;
		String durationStr = String.format(Locale.US, "%.3f", durationSec);
		double fadeIn = musicProperties.getFadeInSec();
		double fadeOut = musicProperties.getFadeOutSec();
		double fadeOutStart = Math.max(0, durationSec - fadeOut);
		String fadeOutStartStr = String.format(Locale.US, "%.3f", fadeOutStart);
		double vol = musicProperties.getVolume();
		Path trackPath = musicLibrary.getDir().resolve(track.file()).toAbsolutePath();
		String filter = String.format(Locale.US,
				"[1:a]atrim=0:%s,asetpts=PTS-STARTPTS,loudnorm=I=-16:TP=-1.5:LRA=11,volume=%.2f,afade=t=in:st=0:d=%.1f,afade=t=out:st=%s:d=%.1f[a]",
				durationStr, vol, fadeIn, fadeOutStartStr, fadeOut);
		return List.of(
				properties.getFfmpegBin(), "-y",
				"-framerate", String.valueOf(FPS),
				"-i", framesDir.resolve("f_%05d.jpg").toAbsolutePath().toString(),
				"-stream_loop", "-1",
				"-i", trackPath.toString(),
				"-filter_complex", filter,
				"-map", "0:v",
				"-map", "[a]",
				"-c:v", "libx264",
				"-pix_fmt", "yuv420p",
				"-preset", "veryfast",
				"-crf", "20",
				"-c:a", "aac",
				"-b:a", "128k",
				"-ar", "44100",
				"-ac", "2",
				"-shortest",
				"-movflags", "+faststart",
				outputMp4.toAbsolutePath().toString());
	}

	private record ResolvedCover(Integer variantIndex, Path path) {
	}

	private ResolvedCover resolveCoverForVariant(GroundedMedia media, int variantIndex) {
		if (media == null) {
			return null;
		}
		if (media.covers() != null && !media.covers().isEmpty()) {
			List<CoverMedia> readableCovers = new ArrayList<>();
			List<Path> readablePaths = new ArrayList<>();
			for (CoverMedia c : media.covers()) {
				if (c == null) {
					continue;
				}
				Path p = resolveImagePath(c.storageKey(), c.ownerPath());
				if (p != null) {
					readableCovers.add(c);
					readablePaths.add(p);
				}
			}
			if (!readableCovers.isEmpty()) {
				int chosenPos = FlipThroughVariantSelector.findChosenCoverPosition(
						readableCovers, media.coverStorageKey(), media.ownerCoverPath());
				int v = Math.max(0, variantIndex);
				int idx = Math.floorMod(chosenPos + v, readableCovers.size());
				return new ResolvedCover(readableCovers.get(idx).variantIndex(), readablePaths.get(idx));
			}
		}
		if (media.coverStorageKey() != null && !media.coverStorageKey().isBlank()) {
			Path coverPath = resolveImagePath(media.coverStorageKey(), media.ownerCoverPath());
			if (coverPath != null) {
				return new ResolvedCover(0, coverPath);
			}
		}
		return null;
	}

	private List<Path> collectReadablePagePaths(GroundedMedia media) {
		List<Path> paths = new ArrayList<>();
		if (media != null && media.pages() != null) {
			for (PageMedia page : media.pages()) {
				if (page == null) {
					continue;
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
