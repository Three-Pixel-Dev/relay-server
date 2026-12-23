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
import com.expnai.relay.features.ai.BrandingLlmService.BrandPalette;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.promote.music.MusicLibrary;
import com.expnai.relay.features.promote.music.MusicMoodMatcher;
import com.expnai.relay.features.promote.music.MusicProperties;
import com.expnai.relay.features.promote.render.PromoteRenderProperties;
import com.expnai.relay.features.promote.render.runtime.FlipThroughTimeline.Segment;
import com.expnai.relay.features.promote.render.runtime.FlipThroughTimeline.TimelineWithEndCard;
import com.expnai.relay.features.promote.render.runtime.LocalRenderProcessExecutor.ProcessResult;
import com.expnai.relay.features.promote.render.runtime.ProductPdfPageExtractor.ExtractedPage;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.CoverMedia;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.PageMedia;
import com.expnai.relay.features.promote.service.PromoteMediaTokenService;

/**
 * Local Java2D + FFmpeg flip-through renderer for promo Shorts.
 * Renders brand-colour gradient backgrounds, real portrait PDF pages (with paper-card fallback),
 * opening hook, per-page section title captions, and a branded end card, then encodes with FFmpeg.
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

	public record RenderOptions(
			BrandPalette brandPalette,
			String pdfStorageKey,
			List<String> sectionTitles,
			String priceDisplay,
			String promise
	) {
		public RenderOptions(BrandPalette brandPalette, String pdfStorageKey, List<String> sectionTitles, String priceDisplay) {
			this(brandPalette, pdfStorageKey, sectionTitles, priceDisplay, null);
		}

		public static RenderOptions empty() {
			return new RenderOptions(null, null, List.of(), null, null);
		}
	}

	public FlipRenderOutput render(Long productId, Long assetId, GroundedMedia media) {
		return render(productId, assetId, media, null, 0, RenderOptions.empty());
	}

	public FlipRenderOutput render(Long productId, Long assetId, GroundedMedia media, String clipTitle) {
		return render(productId, assetId, media, clipTitle, 0, RenderOptions.empty());
	}

	public FlipRenderOutput render(Long productId, Long assetId, GroundedMedia media, String clipTitle, int variantIndex) {
		return render(productId, assetId, media, clipTitle, variantIndex, RenderOptions.empty());
	}

	public FlipRenderOutput render(
			Long productId,
			Long assetId,
			GroundedMedia media,
			String clipTitle,
			int variantIndex,
			RenderOptions options) {
		String baseHttpsUrl = requireHttpsPublicApiUrl();
		RenderOptions opts = options != null ? options : RenderOptions.empty();

		ResolvedCover resolvedCover = resolveCoverForVariant(media, variantIndex);
		Path coverPath = resolvedCover != null ? resolvedCover.path() : null;
		Integer usedCoverVariant = resolvedCover != null ? resolvedCover.variantIndex() : null;

		BrandPalette palette = opts.brandPalette() != null
				? opts.brandPalette()
				: (media != null ? media.brandPalette() : null);
		BrandVisualTheme theme = BrandVisualTheme.fromPalette(palette);

		String bookTitle = (media != null && media.productTitle() != null && !media.productTitle().isBlank())
				? media.productTitle().trim()
				: "Digital Guide";
		String hookText = FlipThroughTextLayout.resolveHookText(clipTitle, bookTitle, variantIndex, opts.promise());
		List<String> sectionTitles = resolveSectionTitles(opts, media);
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

			// Load cover image if available
			BufferedImage coverImage = loadImageQuietly(coverPath);
			SlideSource coverSlide = coverImage != null
					? new SlideSource(coverImage, null, true, false)
					: null;

			// Prefer real portrait pages from the exported US-Letter PDF; fall back to page graphics on paper cards.
			List<SlideSource> selectedInterior = loadInteriorSlidesForVariant(
					opts.pdfStorageKey(), sectionTitles, media, variantIndex);
			boolean usedPdfPages = !selectedInterior.isEmpty() && !selectedInterior.get(0).needsPaperCard();

			boolean hasCover = coverSlide != null;
			boolean coverLast = hasCover && FlipThroughVariantSelector.isCoverLast(variantIndex);
			boolean zoomOut = FlipThroughVariantSelector.isZoomOut(variantIndex);
			List<SlideSource> orderedSlides = FlipThroughVariantSelector.orderSequence(
					coverSlide, selectedInterior, variantIndex);
			if (orderedSlides.size() < 2) {
				throw new BusinessRuleException(
						"Flip-through requires at least 2 readable product images (cover + pages). Found "
								+ orderedSlides.size());
			}

			TimelineWithEndCard timeline = FlipThroughTimeline.buildWithEndCard(orderedSlides.size(), coverLast);
			int durationSeconds = (int) Math.round(timeline.durationSeconds());

			long frameGenStart = System.currentTimeMillis();
			Path framesDir = jobDir.resolve("frames");
			Files.createDirectories(framesDir);
			generateFrames(orderedSlides, coverImage, timeline, framesDir, zoomOut, theme,
					bookTitle, hookText, opts.priceDisplay());
			long frameGenMs = System.currentTimeMillis() - frameGenStart;
			log.info("Flip-through frame generation completed for job {} (variant={} coverVariant={} coverLast={} zoomOut={} pdfPages={}): {} frames in {}ms",
					jobId, variantIndex, usedCoverVariant, coverLast, zoomOut, usedPdfPages,
					timeline.totalFrames(), frameGenMs);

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
		TimelineWithEndCard t = FlipThroughTimeline.buildWithEndCard(imageCount, false);
		return (int) Math.round(t.durationSeconds());
	}

	private record SlideSource(
			BufferedImage rawImage,
			String sectionTitle,
			boolean isCover,
			boolean needsPaperCard
	) {
	}

	private record PreparedSlide(
			BufferedImage pageImage,
			String sectionTitle,
			boolean isCover
	) {
	}

	private record FallbackPageRef(Path path, String sectionTitle) {
	}

	private List<SlideSource> loadInteriorSlidesForVariant(
			String pdfStorageKey,
			List<String> sectionTitles,
			GroundedMedia media,
			int variantIndex) {
		// 1. Try real PDF pages first (capped at 24 rendered pages, nothing cached on disk)
		if (pdfStorageKey != null && !pdfStorageKey.isBlank()) {
			Path pdfPath = resolveReadableFilePath(pdfStorageKey);
			if (pdfPath != null) {
				try {
					List<ExtractedPage> pdfPool = ProductPdfPageExtractor.extractPages(
							pdfPath, sectionTitles, ProductPdfPageExtractor.DEFAULT_MAX_PAGES);
					if (!pdfPool.isEmpty()) {
						List<ExtractedPage> picked = FlipThroughVariantSelector.selectPages(pdfPool, variantIndex);
						List<SlideSource> slides = new ArrayList<>(picked.size());
						for (ExtractedPage ep : picked) {
							slides.add(new SlideSource(ep.page(), ep.sectionTitle(), false, false));
						}
						return slides;
					}
				}
				catch (Exception ex) {
					log.warn("Could not extract PDF pages from {}: {} — falling back to section graphics",
							pdfStorageKey, ex.getMessage());
				}
			}
		}

		// 2. Fallback: existing section illustrations rendered onto portrait paper cards
		List<FallbackPageRef> usableFallbacks = collectReadableFallbackPages(media);
		List<FallbackPageRef> selectedFallbacks = FlipThroughVariantSelector.selectPages(usableFallbacks, variantIndex);
		List<SlideSource> fallbackSlides = new ArrayList<>(selectedFallbacks.size());
		for (FallbackPageRef ref : selectedFallbacks) {
			BufferedImage img = loadImageQuietly(ref.path());
			if (img != null) {
				fallbackSlides.add(new SlideSource(img, ref.sectionTitle(), false, true));
			}
		}
		return fallbackSlides;
	}

	private void generateFrames(
			List<SlideSource> slideSources,
			BufferedImage coverImage,
			TimelineWithEndCard timeline,
			Path framesDir,
			boolean zoomOut,
			BrandVisualTheme theme,
			String bookTitle,
			String hookText,
			String priceDisplay) throws IOException {
		PageTurnFrameComposer composer = new PageTurnFrameComposer(WIDTH, HEIGHT);
		int turnFrames = (int) Math.round(FlipThroughTimeline.TURN_SEC * FPS);

		// Constant brand gradient background (single allocation)
		BufferedImage brandBg = composer.prepareBrandBackground(theme);

		// Prepare pages (<= MAX_IMAGES=9)
		List<PreparedSlide> slides = new ArrayList<>(slideSources.size());
		for (SlideSource src : slideSources) {
			BufferedImage prepared = src.needsPaperCard()
					? composer.prepareFallbackPageCard(src.rawImage(), theme)
					: composer.preparePage(src.rawImage());
			slides.add(new PreparedSlide(prepared, src.sectionTitle(), src.isCover()));
		}

		// Pre-render the static end card once
		BufferedImage endCard = composer.prepareEndCard(brandBg, coverImage, bookTitle, priceDisplay, theme);

		ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
		ImageWriteParam writeParam = writer.getDefaultWriteParam();
		writeParam.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
		writeParam.setCompressionQuality(JPEG_QUALITY);

		// Reuse single canvas buffer across frames to keep memory bounded
		BufferedImage frame = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
		BufferedImage lastPageFrame = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);

		int frameIdx = 0;
		List<Segment> segments = timeline.segments();
		for (int s = 0; s < segments.size(); s++) {
			Segment seg = segments.get(s);
			PreparedSlide cur = slides.get(seg.imageIndex());
			String curCaption = cur.isCover() ? null : cur.sectionTitle();

			// Hold frames
			for (int f = 0; f < seg.holdFrames(); f++) {
				double progress = seg.holdFrames() > 1 ? (double) f / (seg.holdFrames() - 1) : 1.0;
				double timeSec = (double) frameIdx / FPS;

				Graphics2D g = frame.createGraphics();
				composer.renderHoldFrame(g, brandBg, cur.pageImage(), progress, zoomOut);
				if (curCaption != null && !curCaption.isBlank()) {
					composer.renderSectionCaption(g, curCaption, 1.0f, theme);
				}
				float hookAlpha = composer.hookOpacity(timeSec);
				if (hookAlpha > 0.001f) {
					composer.renderHookOverlay(g, hookText, hookAlpha, theme);
				}
				g.dispose();

				if (s == segments.size() - 1 && f == seg.holdFrames() - 1) {
					Graphics2D gl = lastPageFrame.createGraphics();
					gl.drawImage(frame, 0, 0, null);
					gl.dispose();
				}
				writeFrame(writer, writeParam, frame, framesDir, frameIdx++);
			}

			// Turn frames (except after last segment)
			if (s < segments.size() - 1) {
				Segment nextSeg = segments.get(s + 1);
				PreparedSlide next = slides.get(nextSeg.imageIndex());
				String nextCaption = next.isCover() ? null : next.sectionTitle();

				for (int f = 0; f < turnFrames; f++) {
					double p = (double) f / (turnFrames - 1);
					double timeSec = (double) frameIdx / FPS;

					Graphics2D g = frame.createGraphics();
					composer.renderTurnFrame(g, brandBg, brandBg, cur.pageImage(), next.pageImage(), p, zoomOut);
					composer.renderSectionCaptionTransition(g, curCaption, nextCaption, p, theme);
					float hookAlpha = composer.hookOpacity(timeSec);
					if (hookAlpha > 0.001f) {
						composer.renderHookOverlay(g, hookText, hookAlpha, theme);
					}
					g.dispose();
					writeFrame(writer, writeParam, frame, framesDir, frameIdx++);
				}
			}
		}

		// End card frames (smooth cross-fade from final page into end card, then steady hold)
		int endCardFrames = timeline.endCardFrames();
		int fadeFrames = Math.min(endCardFrames, Math.max(1, (int) Math.round(FlipThroughTimeline.END_CARD_FADE_SEC * FPS)));
		for (int f = 0; f < endCardFrames; f++) {
			if (f < fadeFrames) {
				double p = fadeFrames > 1 ? (double) (f + 1) / fadeFrames : 1.0;
				Graphics2D g = frame.createGraphics();
				composer.renderEndCardTransition(g, lastPageFrame, endCard, p);
				g.dispose();
				writeFrame(writer, writeParam, frame, framesDir, frameIdx++);
			}
			else {
				writeFrame(writer, writeParam, endCard, framesDir, frameIdx++);
			}
		}

		writer.dispose();
	}

	private static List<String> resolveSectionTitles(RenderOptions opts, GroundedMedia media) {
		if (opts != null && opts.sectionTitles() != null && !opts.sectionTitles().isEmpty()) {
			return opts.sectionTitles();
		}
		if (media != null && media.sectionTitles() != null && !media.sectionTitles().isEmpty()) {
			return media.sectionTitles();
		}
		if (media != null && media.pages() != null && !media.pages().isEmpty()) {
			List<String> titles = new ArrayList<>();
			for (PageMedia p : media.pages()) {
				if (p != null && p.title() != null && !p.title().isBlank()) {
					titles.add(p.title().trim());
				}
			}
			return titles;
		}
		return List.of();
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
			}
			else {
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

	private List<FallbackPageRef> collectReadableFallbackPages(GroundedMedia media) {
		List<FallbackPageRef> refs = new ArrayList<>();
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
					String title = (page.title() != null && !page.title().isBlank()) ? page.title().trim() : null;
					refs.add(new FallbackPageRef(pagePath, title));
				}
			}
		}
		return refs;
	}

	private Path resolveReadableFilePath(String storageKey) {
		try {
			if (storageKey != null && !storageKey.isBlank()) {
				Path resolved = fileStorageService.resolvePath(storageKey);
				if (resolved != null && Files.exists(resolved) && Files.isRegularFile(resolved) && Files.size(resolved) > 0) {
					return resolved;
				}
			}
		}
		catch (Exception ex) {
			log.debug("Could not resolve file path for key={}: {}", storageKey, ex.getMessage());
		}
		return null;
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

	private static BufferedImage loadImageQuietly(Path path) {
		if (path == null) {
			return null;
		}
		try {
			return ImageIO.read(path.toFile());
		}
		catch (Exception ex) {
			log.debug("Could not read image {}: {}", path, ex.getMessage());
			return null;
		}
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
