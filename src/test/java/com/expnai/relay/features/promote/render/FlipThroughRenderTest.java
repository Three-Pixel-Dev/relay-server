package com.expnai.relay.features.promote.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.promote.music.MusicLibrary;
import com.expnai.relay.features.promote.music.MusicMoodMatcher;
import com.expnai.relay.features.promote.music.MusicProperties;
import com.expnai.relay.features.promote.render.PromoteRenderEngine.RenderRequest;
import com.expnai.relay.features.promote.render.PromoteRenderEngine.RenderResult;
import com.expnai.relay.features.promote.render.PromoteRenderProperties.EngineMode;
import com.expnai.relay.features.promote.render.runtime.FlipThroughTimeline;
import com.expnai.relay.features.promote.render.runtime.FlipThroughTimeline.Segment;
import com.expnai.relay.features.promote.render.runtime.FlipThroughTimeline.Timeline;
import com.expnai.relay.features.promote.render.runtime.FlipThroughVariantSelector;
import com.expnai.relay.features.promote.render.runtime.LocalFlipThroughRenderer;
import com.expnai.relay.features.promote.render.runtime.LocalRenderProcessExecutor;
import com.expnai.relay.features.promote.render.runtime.PageTurnFrameComposer;
import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelaySection;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelaySectionRepository;
import com.expnai.relay.features.promote.service.PromoteMediaSelector;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.CoverMedia;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.PageMedia;
import com.expnai.relay.features.promote.service.PromoteMediaTokenService;
import com.fasterxml.jackson.databind.ObjectMapper;

class FlipThroughRenderTest {

	@TempDir
	Path tempDir;

	@Test
	void engineModeParsesFlipthroughAliases() {
		assertEquals(EngineMode.FLIPTHROUGH, EngineMode.parse("flipthrough"));
		assertEquals(EngineMode.FLIPTHROUGH, EngineMode.parse("flip-through"));
		assertEquals(EngineMode.FLIPTHROUGH, EngineMode.parse("ffmpeg"));
		assertEquals(EngineMode.FLIPTHROUGH, EngineMode.parse("free"));
	}

	@Test
	void engineModePreservesExistingAliases() {
		assertEquals(EngineMode.HIGGSFIELD, EngineMode.parse("higgsfield"));
		assertEquals(EngineMode.CINEMATIC, EngineMode.parse("cinematic"));
		assertEquals(EngineMode.GEMINI_VIDEO, EngineMode.parse("gemini_video"));
	}

	@Test
	void engineModeDefaultsToFlipthrough() {
		assertEquals(EngineMode.FLIPTHROUGH, EngineMode.parse(null));
		assertEquals(EngineMode.FLIPTHROUGH, EngineMode.parse(""));
		assertEquals(EngineMode.FLIPTHROUGH, EngineMode.parse("unknown_engine"));
	}

	@Test
	void selectorSelectsFlipThroughForGateAndNonGate() {
		PromoteRenderProperties props = new PromoteRenderProperties();
		props.setRenderEngine("flipthrough");
		HiggsfieldRenderEngine higgsfield = mock(HiggsfieldRenderEngine.class);
		CinematicRenderEngine cinematic = mock(CinematicRenderEngine.class);
		GeminiVideoRenderEngine gemini = mock(GeminiVideoRenderEngine.class);
		FlipThroughRenderEngine flipThrough = mock(FlipThroughRenderEngine.class);
		when(flipThrough.engineId()).thenReturn("flipthrough");
		PromoteRenderEngineSelector selector = new PromoteRenderEngineSelector(
				props, higgsfield, cinematic, gemini, flipThrough);
		assertEquals(flipThrough, selector.selectFor(true));
		assertEquals(flipThrough, selector.selectFor(false));
		assertFalse(selector.requiresHiggsfieldFor(true));
		assertEquals("flipthrough", selector.engineIdFor(true));
	}

	@Test
	void flipthroughFailureDoesNotFallbackToHiggsfield() {
		PromoteRenderProperties props = new PromoteRenderProperties();
		props.setRenderEngine("flipthrough");
		props.setFallbackToHiggsfield(true);
		HiggsfieldRenderEngine higgsfield = mock(HiggsfieldRenderEngine.class);
		CinematicRenderEngine cinematic = mock(CinematicRenderEngine.class);
		GeminiVideoRenderEngine gemini = mock(GeminiVideoRenderEngine.class);
		FlipThroughRenderEngine flipThrough = mock(FlipThroughRenderEngine.class);
		PromoteRenderEngineSelector selector = new PromoteRenderEngineSelector(
				props, higgsfield, cinematic, gemini, flipThrough);
		RenderRequest req = new RenderRequest(5L, 7L, 100L, "test", null, true);
		when(flipThrough.render(eq(req), any())).thenThrow(new BusinessRuleException("ffmpeg failed"));
		assertThrows(BusinessRuleException.class, () -> selector.execute(req, null));
		verify(higgsfield, never()).render(any(), any());
	}

	// --- Timeline tests ---

	@Test
	void timelineCoverPlus3PagesWithinTargetRange() {
		Timeline t = FlipThroughTimeline.build(4);
		assertTrue(t.durationSeconds() >= 17.5 && t.durationSeconds() <= 20.0,
				"cover+3 pages duration should be [17.5,20], got " + t.durationSeconds());
	}

	@Test
	void timelineCoverPlus1PageCyclesWithinTargetRange() {
		Timeline t = FlipThroughTimeline.build(2);
		assertTrue(t.durationSeconds() >= 17.5 && t.durationSeconds() <= 20.0,
				"cover+1 page duration should be [17.5,20], got " + t.durationSeconds());
		boolean coverRepeated = false;
		boolean seenCover = false;
		for (Segment seg : t.segments()) {
			if (seg.imageIndex() == 0) {
				if (seenCover) coverRepeated = true;
				seenCover = true;
			}
		}
		assertFalse(coverRepeated, "Cover must not be repeated in cycling");
	}

	@Test
	void timelineCoverPlus8PagesUsesAllImagesOnce() {
		Timeline t = FlipThroughTimeline.build(9);
		assertTrue(t.durationSeconds() >= 17.5 && t.durationSeconds() <= 20.0,
				"cover+8 pages duration should be [17.5,20], got " + t.durationSeconds());
		assertEquals(9, t.segments().size(), "All 9 images should be used exactly once");
	}

	@Test
	void timelineNeverExceedsMaxSec() {
		for (int n = 2; n <= 9; n++) {
			Timeline t = FlipThroughTimeline.build(n);
			assertTrue(t.durationSeconds() <= FlipThroughTimeline.MAX_SEC,
					"n=" + n + " duration " + t.durationSeconds() + " exceeds MAX_SEC");
		}
	}

	@Test
	void timelineRejectsLessThan2Images() {
		assertThrows(IllegalArgumentException.class, () -> FlipThroughTimeline.build(1));
		assertThrows(IllegalArgumentException.class, () -> FlipThroughTimeline.build(0));
	}

	@Test
	void timelineCoverLastRespectsDurationAndNeverRepeatsCover() {
		for (int n = 2; n <= 9; n++) {
			Timeline evenT = FlipThroughTimeline.build(n, false);
			Timeline oddT = FlipThroughTimeline.build(n, true);
			assertTrue(oddT.durationSeconds() >= 17.5 && oddT.durationSeconds() <= FlipThroughTimeline.MAX_SEC,
					"coverLast n=" + n + " duration should be [17.5,20], got " + oddT.durationSeconds());
			assertEquals(evenT.totalFrames(), oddT.totalFrames(),
					"coverLast should preserve total frames for n=" + n);

			List<Segment> segs = oddT.segments();
			Segment last = segs.get(segs.size() - 1);
			assertEquals(n - 1, last.imageIndex(), "Cover (index n-1) must be last for n=" + n);
			// Cover must never appear before the last segment (even when cycling for n=2,3)
			for (int i = 0; i < segs.size() - 1; i++) {
				assertTrue(segs.get(i).imageIndex() < n - 1,
						"Cover must not appear before last segment at pos " + i + " for n=" + n);
			}
			// Cover gets the cover hold (same hold frames as cover segment in even timeline)
			assertEquals(evenT.segments().get(0).holdFrames(), last.holdFrames(),
					"Cover end card must receive cover hold frames for n=" + n);
		}
	}

	// --- Variant selection & cover rotation tests ---

	@Test
	void coverRotationChosen1With3CoversGivesBalancedDistribution() {
		List<CoverMedia> covers = List.of(
				new CoverMedia(0, "products/1/graphics/c0.png", "/api/products/1/brand/covers/0"),
				new CoverMedia(1, "products/1/graphics/c1.png", "/api/products/1/brand/covers/1"),
				new CoverMedia(2, "products/1/graphics/c2.png", "/api/products/1/brand/covers/2"));

		CoverMedia v0 = FlipThroughVariantSelector.selectCover(
				covers, "products/1/graphics/c1.png", "/api/products/1/brand/covers/1", 0);
		assertEquals(1, v0.variantIndex(), "Variant 0 must always use the chosen cover");

		List<Integer> rest = new ArrayList<>();
		Map<Integer, Integer> counts = new HashMap<>();
		counts.merge(v0.variantIndex(), 1, Integer::sum);
		for (int v = 1; v <= 9; v++) {
			CoverMedia picked = FlipThroughVariantSelector.selectCover(
					covers, "products/1/graphics/c1.png", "/api/products/1/brand/covers/1", v);
			rest.add(picked.variantIndex());
			counts.merge(picked.variantIndex(), 1, Integer::sum);
		}
		assertEquals(List.of(2, 0, 1, 2, 0, 1, 2, 0, 1), rest);
		assertEquals(Map.of(0, 3, 1, 4, 2, 3), counts);
	}

	@Test
	void coverRotationSingleReadableCoverAlwaysUsesIt() {
		List<CoverMedia> covers = List.of(
				new CoverMedia(2, "products/1/graphics/c2.png", "/api/products/1/brand/covers/2"));
		for (int v = 0; v < 10; v++) {
			CoverMedia picked = FlipThroughVariantSelector.selectCover(
					covers, "products/1/graphics/c2.png", "/api/products/1/brand/covers/2", v);
			assertEquals(2, picked.variantIndex());
		}
	}

	@Test
	void mediaSelectorCollectsReadableCoversAndSkipsMissingFiles() throws Exception {
		RelayProductRepository products = mock(RelayProductRepository.class);
		RelayBrandRepository brands = mock(RelayBrandRepository.class);
		RelaySectionRepository sections = mock(RelaySectionRepository.class);
		FileStorageService storage = mock(FileStorageService.class);

		RelayProduct product = mock(RelayProduct.class);
		when(product.getId()).thenReturn(9L);
		when(product.getName()).thenReturn("Test Guide");
		when(product.getInput()).thenReturn("Topic");
		when(products.findById(9L)).thenReturn(Optional.of(product));

		Path cover0 = tempDir.resolve("c0.png");
		Path cover2 = tempDir.resolve("c2.png");
		Files.write(cover0, new byte[] { 1, 2, 3 });
		Files.write(cover2, new byte[] { 4, 5, 6 });
		Path missingCover1 = tempDir.resolve("c1-missing.png");

		RelayBrand brand = new RelayBrand();
		brand.setTitle("Test Guide");
		brand.setCoverVariant(2);
		brand.setCoverImageKeysJson("[\"k0\",\"k1\",\"k2\"]");
		when(brands.findByProductId(9L)).thenReturn(Optional.of(brand));
		when(storage.resolvePath("k0")).thenReturn(cover0);
		when(storage.resolvePath("k1")).thenReturn(missingCover1);
		when(storage.resolvePath("k2")).thenReturn(cover2);

		RelaySection sec = new RelaySection();
		sec.setId(1L);
		sec.setTitle("Chapter 1");
		sec.setText("Content");
		when(sections.findByProductIdOrderBySortOrderAscIdAsc(9L)).thenReturn(List.of(sec));

		PromoteMediaTokenService tokenService = new PromoteMediaTokenService(new ObjectMapper(), "test-secret");
		PromoteMediaSelector selector = new PromoteMediaSelector(
				products, brands, sections, storage, tokenService, new ObjectMapper());
		org.springframework.test.util.ReflectionTestUtils.setField(selector, "publicApiUrl", "https://api.example.com");

		GroundedMedia media = selector.selectForProduct(9L, 24);
		assertEquals("k2", media.coverStorageKey(), "Chosen cover should remain variant 2");
		assertEquals("/api/products/9/brand/covers/2", media.ownerCoverPath());
		assertEquals(2, media.covers().size(), "Missing cover 1 must be skipped");
		assertEquals(0, media.covers().get(0).variantIndex());
		assertEquals(2, media.covers().get(1).variantIndex());

		// Variant 0 uses chosen cover (2), variant 1 rotates to 0, variant 2 back to 2
		assertEquals(2, FlipThroughVariantSelector.selectCover(media.covers(), media.coverStorageKey(), media.ownerCoverPath(), 0).variantIndex());
		assertEquals(0, FlipThroughVariantSelector.selectCover(media.covers(), media.coverStorageKey(), media.ownerCoverPath(), 1).variantIndex());
		assertEquals(2, FlipThroughVariantSelector.selectCover(media.covers(), media.coverStorageKey(), media.ownerCoverPath(), 2).variantIndex());
	}

	@Test
	void variantSelectionN24ProducesPairwiseDistinctSetsOfSize8() {
		List<Integer> pool = new ArrayList<>();
		for (int i = 0; i < 24; i++) {
			pool.add(i);
		}
		Set<Set<Integer>> distinctSets = new HashSet<>();
		for (int v = 0; v < 10; v++) {
			List<Integer> picked = FlipThroughVariantSelector.selectPages(pool, v);
			assertEquals(8, picked.size(), "Variant " + v + " should select 8 pages");
			// Verify sorted ascending in book order and all elements unique
			for (int i = 1; i < picked.size(); i++) {
				assertTrue(picked.get(i) > picked.get(i - 1),
						"Variant " + v + " pages must be strictly ascending: " + picked);
			}
			distinctSets.add(new HashSet<>(picked));
		}
		assertEquals(10, distinctSets.size(), "All 10 variants for n=24 must produce pairwise distinct page sets");
	}

	@Test
	void variantSelectionN5UsesAllPagesWithDistinctFirstPage() {
		List<String> pool = List.of("P0", "P1", "P2", "P3", "P4");
		Set<String> firstPages = new HashSet<>();
		for (int v = 0; v < 5; v++) {
			List<String> picked = FlipThroughVariantSelector.selectPages(pool, v);
			assertEquals(5, picked.size());
			assertEquals(new HashSet<>(pool), new HashSet<>(picked));
			assertEquals("P" + v, picked.get(0), "Variant " + v + " should start at P" + v);
			firstPages.add(picked.get(0));
		}
		assertEquals(5, firstPages.size());
	}

	@Test
	void variantSelectionPlacesCoverFirstForEvenAndLastForOdd() {
		List<String> pages = List.of("P1", "P2", "P3");
		for (int v = 0; v < 10; v++) {
			List<String> seq = FlipThroughVariantSelector.orderSequence("COVER", pages, v);
			assertEquals(4, seq.size());
			if (v % 2 == 0) {
				assertFalse(FlipThroughVariantSelector.isCoverLast(v));
				assertEquals("COVER", seq.get(0), "Even variant " + v + " must place cover first");
			} else {
				assertTrue(FlipThroughVariantSelector.isCoverLast(v));
				assertEquals("COVER", seq.get(seq.size() - 1), "Odd variant " + v + " must place cover last");
			}
		}
	}

	// --- Composer tests ---

	@Test
	void composerTurnP0MatchesLastHoldFrame() {
		PageTurnFrameComposer composer = new PageTurnFrameComposer(216, 384);
		BufferedImage bg1 = createSolidImage(composer.getWidth(), composer.getHeight(), Color.RED);
		BufferedImage bg2 = createSolidImage(composer.getWidth(), composer.getHeight(), Color.BLUE);
		// Use non-square, non-box-aspect image (16:9) to verify no stretching
		int pageSrcW = 160;
		int pageSrcH = 90;
		BufferedImage page1 = createSolidImage(pageSrcW, pageSrcH, Color.GREEN);
		BufferedImage page2 = createSolidImage(pageSrcW, pageSrcH, Color.YELLOW);
		BufferedImage holdEnd = new BufferedImage(composer.getWidth(), composer.getHeight(), BufferedImage.TYPE_INT_RGB);
		Graphics2D gh = holdEnd.createGraphics();
		composer.renderHoldFrame(gh, bg1, page1, 1.0);
		gh.dispose();
		BufferedImage turnP0 = new BufferedImage(composer.getWidth(), composer.getHeight(), BufferedImage.TYPE_INT_RGB);
		Graphics2D gt = turnP0.createGraphics();
		composer.renderTurnFrame(gt, bg1, bg2, page1, page2, 0.0);
		gt.dispose();
		double diff = meanAbsDiff(holdEnd, turnP0);
		assertTrue(diff < 2.0, "p=0 turn should closely match last hold frame, diff=" + diff);
	}

	@Test
	void composerHoldFrameDoesNotStretchNonSquarePage() {
		// 16:9 source on a 9:16 canvas (216x384): page should NOT be stretched to fill the box.
		// Rows just above/below the displayed page area must be background pixels.
		PageTurnFrameComposer composer = new PageTurnFrameComposer(216, 384);
		Color bgColor = new Color(255, 0, 0); // red background
		Color pageColor = new Color(0, 255, 0); // green page
		BufferedImage bg = createSolidImage(composer.getWidth(), composer.getHeight(), bgColor);
		// 16:9 source -> fitted to max box but preserving aspect ratio
		BufferedImage page = createSolidImage(160, 90, pageColor);

		BufferedImage frame = new BufferedImage(composer.getWidth(), composer.getHeight(), BufferedImage.TYPE_INT_RGB);
		Graphics2D g = frame.createGraphics();
		composer.renderHoldFrame(g, bg, page, 0.0);
		g.dispose();

		// The page at scale 1.0 should be centered. Compute expected displayed area.
		int pw = page.getWidth();
		int ph = page.getHeight();
		double scale = 1.0;
		int displayedW = (int) Math.round(pw * scale);
		int displayedH = (int) Math.round(ph * scale);
		int drawX = (composer.getWidth() - displayedW) / 2;
		int drawY = (composer.getHeight() - displayedH) / 2;

		// Row just above the page should be background (red), not page (green)
		int rowAbove = Math.max(0, drawY - 2);
		int midX = composer.getWidth() / 2;
		int rgbAbove = frame.getRGB(midX, rowAbove);
		int rAbove = (rgbAbove >> 16) & 0xFF;
		int gAbove = (rgbAbove >> 8) & 0xFF;
		assertTrue(rAbove > 200 && gAbove < 50,
				"Row above page should be background (red), got R=" + rAbove + " G=" + gAbove);

		// Row just below the page should also be background
		int rowBelow = Math.min(composer.getHeight() - 1, drawY + displayedH + 2);
		int rgbBelow = frame.getRGB(midX, rowBelow);
		int rBelow = (rgbBelow >> 16) & 0xFF;
		int gBelow = (rgbBelow >> 8) & 0xFF;
		assertTrue(rBelow > 200 && gBelow < 50,
				"Row below page should be background (red), got R=" + rBelow + " G=" + gBelow);

		// Center of the page area should be page color (green)
		int rgbCenter = frame.getRGB(midX, composer.getHeight() / 2);
		int rCenter = (rgbCenter >> 16) & 0xFF;
		int gCenter = (rgbCenter >> 8) & 0xFF;
		assertTrue(gCenter > 200 && rCenter < 50,
				"Center of page should be page color (green), got R=" + rCenter + " G=" + gCenter);
	}

	@Test
	void composerTurnP1MatchesNextHoldStart() {
		PageTurnFrameComposer composer = new PageTurnFrameComposer(216, 384);
		BufferedImage bg1 = createSolidImage(composer.getWidth(), composer.getHeight(), Color.RED);
		BufferedImage bg2 = createSolidImage(composer.getWidth(), composer.getHeight(), Color.BLUE);
		BufferedImage page1 = createSolidImage(composer.getPageW(), composer.getPageH(), Color.GREEN);
		BufferedImage page2 = createSolidImage(composer.getPageW(), composer.getPageH(), Color.YELLOW);
		BufferedImage nextHoldStart = new BufferedImage(composer.getWidth(), composer.getHeight(), BufferedImage.TYPE_INT_RGB);
		Graphics2D gh = nextHoldStart.createGraphics();
		composer.renderHoldFrame(gh, bg2, page2, 0.0);
		gh.dispose();
		BufferedImage turnP1 = new BufferedImage(composer.getWidth(), composer.getHeight(), BufferedImage.TYPE_INT_RGB);
		Graphics2D gt = turnP1.createGraphics();
		composer.renderTurnFrame(gt, bg1, bg2, page1, page2, 1.0);
		gt.dispose();
		double diff = meanAbsDiff(nextHoldStart, turnP1);
		assertTrue(diff < 20.0, "p=1 turn should closely match next hold start, diff=" + diff);
	}

	@Test
	void composerHoldScaleStrictlyIncreasing() {
		PageTurnFrameComposer composer = new PageTurnFrameComposer(216, 384);
		double prev = composer.holdScale(0.0, false);
		assertEquals(1.0, prev, 1e-9);
		for (int i = 1; i <= 10; i++) {
			double p = (double) i / 10.0;
			double scale = composer.holdScale(p, false);
			assertTrue(scale > prev, "Scale must be strictly increasing: " + prev + " -> " + scale);
			prev = scale;
		}
		assertEquals(1.035, prev, 1e-9);
	}

	@Test
	void composerOddVariantHoldScaleStrictlyDecreases() {
		PageTurnFrameComposer composer = new PageTurnFrameComposer(216, 384);
		double prev = composer.holdScale(0.0, true);
		assertEquals(1.035, prev, 1e-9);
		for (int i = 1; i <= 10; i++) {
			double p = (double) i / 10.0;
			double scale = composer.holdScale(p, true);
			assertTrue(scale < prev, "Odd variant scale must strictly decrease: " + prev + " -> " + scale);
			prev = scale;
		}
		assertEquals(1.0, prev, 1e-9);
	}

	@Test
	void composerTurnP0AndP1ContinuityForBothZoomDirections() {
		PageTurnFrameComposer composer = new PageTurnFrameComposer(216, 384);
		BufferedImage bg1 = createSolidImage(composer.getWidth(), composer.getHeight(), Color.RED);
		BufferedImage bg2 = createSolidImage(composer.getWidth(), composer.getHeight(), Color.BLUE);
		// Non-square page (16:9) on 9:16 canvas
		BufferedImage page1 = createSolidImage(160, 90, Color.GREEN);
		BufferedImage page2 = createSolidImage(160, 90, Color.YELLOW);

		for (boolean zoomOut : new boolean[] { false, true }) {
			BufferedImage holdEnd = new BufferedImage(composer.getWidth(), composer.getHeight(), BufferedImage.TYPE_INT_RGB);
			Graphics2D gh = holdEnd.createGraphics();
			composer.renderHoldFrame(gh, bg1, page1, 1.0, zoomOut);
			gh.dispose();

			BufferedImage turnP0 = new BufferedImage(composer.getWidth(), composer.getHeight(), BufferedImage.TYPE_INT_RGB);
			Graphics2D gt0 = turnP0.createGraphics();
			composer.renderTurnFrame(gt0, bg1, bg2, page1, page2, 0.0, zoomOut);
			gt0.dispose();

			double diffP0 = meanAbsDiff(holdEnd, turnP0);
			assertTrue(diffP0 < 2.0,
					"zoomOut=" + zoomOut + " p=0 turn should match last hold frame (<2.0), diff=" + diffP0);

			BufferedImage nextHoldStart = new BufferedImage(composer.getWidth(), composer.getHeight(), BufferedImage.TYPE_INT_RGB);
			Graphics2D gnh = nextHoldStart.createGraphics();
			composer.renderHoldFrame(gnh, bg2, page2, 0.0, zoomOut);
			gnh.dispose();

			BufferedImage turnP1 = new BufferedImage(composer.getWidth(), composer.getHeight(), BufferedImage.TYPE_INT_RGB);
			Graphics2D gt1 = turnP1.createGraphics();
			composer.renderTurnFrame(gt1, bg1, bg2, page1, page2, 1.0, zoomOut);
			gt1.dispose();

			double diffP1 = meanAbsDiff(nextHoldStart, turnP1);
			assertTrue(diffP1 < 20.0,
					"zoomOut=" + zoomOut + " p=1 turn should closely match next hold start (<20.0), diff=" + diffP1);
		}
	}

	// --- Duration math tests ---

	@Test
	void durationMathComputesCorrectly() {
		PromoteRenderProperties props = new PromoteRenderProperties();
		LocalRenderProcessExecutor executor = mock(LocalRenderProcessExecutor.class);
		FileStorageService storage = mock(FileStorageService.class);
		PromoteMediaTokenService tokenService = mock(PromoteMediaTokenService.class);
		MusicProperties musicProps = new MusicProperties();
		musicProps.setEnabled(false);
		MusicLibrary musicLib = mock(MusicLibrary.class);
		MusicMoodMatcher moodMatcher = new MusicMoodMatcher();
		LocalFlipThroughRenderer renderer = new LocalFlipThroughRenderer(props, executor, storage, tokenService, musicProps, musicLib, moodMatcher);
		assertEquals(0, renderer.computeDurationSeconds(0));
		assertEquals(0, renderer.computeDurationSeconds(1));
		for (int n = 2; n <= 9; n++) {
			int dur = renderer.computeDurationSeconds(n);
			assertTrue(dur >= 17 && dur <= 21, "n=" + n + " duration " + dur + " outside expected range");
		}
	}

	@Test
	void renderResultBackwardCompatibleConstructor() {
		RenderResult r = new RenderResult("flipthrough", "job-1", "https://example.com/v.mp4",
				BigDecimal.ZERO, "note");
		assertEquals("flipthrough", r.engineId());
		assertEquals("job-1", r.providerRequestId());
		assertNull(r.durationSeconds());
	}

	@Test
	void renderResultWithDuration() {
		RenderResult r = new RenderResult("flipthrough", "job-1", "https://example.com/v.mp4",
				BigDecimal.ZERO, "note", 20);
		assertEquals(20, r.durationSeconds());
	}

	// --- Integration test (guarded by ffmpeg availability) ---

	@Test
	void integrationRenderProducesNonEmptyMp4() throws Exception {
		ProcessBuilder pb = new ProcessBuilder("ffmpeg", "-version");
		boolean ffmpegAvailable;
		try {
			Process p = pb.start();
			p.waitFor();
			ffmpegAvailable = (p.exitValue() == 0);
		} catch (Exception e) {
			ffmpegAvailable = false;
		}
		Assumptions.assumeTrue(ffmpegAvailable, "ffmpeg not available on PATH; skipping integration test");

		Path workRoot = tempDir.resolve("work-integration");
		Path storageRoot = tempDir.resolve("storage-integration");
		PromoteRenderProperties props = new PromoteRenderProperties();
		props.setCinematicWorkDir(workRoot.toString());
		props.setCinematicMaxAttempts(1);
		props.setCinematicMaxConcurrency(1);
		props.setCinematicTimeoutSeconds(120);

		FileStorageService storage = new FileStorageService(storageRoot.toString());
		PromoteMediaTokenService tokenService = new PromoteMediaTokenService(new ObjectMapper(), "test-secret");
		LocalRenderProcessExecutor executor =
				new com.expnai.relay.features.promote.render.runtime.DefaultLocalRenderProcessExecutor();

		MusicProperties musicProps = new MusicProperties();
		musicProps.setEnabled(false);
		MusicLibrary musicLib = mock(MusicLibrary.class);
		MusicMoodMatcher moodMatcher = new MusicMoodMatcher();
		LocalFlipThroughRenderer renderer = new LocalFlipThroughRenderer(props, executor, storage, tokenService, musicProps, musicLib, moodMatcher);
		org.springframework.test.util.ReflectionTestUtils.setField(renderer, "publicApiUrl", "https://api.example.com");

		Path graphicsDir = storageRoot.resolve("products/1/graphics");
		Files.createDirectories(graphicsDir);
		createLabeledTestPng(graphicsDir.resolve("cover0.png"), 800, 1200, new Color(180, 45, 45), "circle", "COVER 0");
		createLabeledTestPng(graphicsDir.resolve("cover1.png"), 800, 1200, new Color(115, 45, 165), "rect", "COVER 1");
		createLabeledTestPng(graphicsDir.resolve("cover2.png"), 800, 1200, new Color(35, 130, 145), "triangle", "COVER 2");

		List<CoverMedia> covers = List.of(
				new CoverMedia(0, "products/1/graphics/cover0.png", "/api/products/1/brand/covers/0"),
				new CoverMedia(1, "products/1/graphics/cover1.png", "/api/products/1/brand/covers/1"),
				new CoverMedia(2, "products/1/graphics/cover2.png", "/api/products/1/brand/covers/2"));

		Color[] pageColors = {
				new Color(55, 125, 65), new Color(60, 75, 155), new Color(175, 110, 40),
				new Color(140, 50, 105), new Color(45, 135, 120), new Color(165, 65, 65),
				new Color(85, 110, 50), new Color(75, 65, 145), new Color(185, 135, 45),
				new Color(50, 100, 140), new Color(135, 70, 55), new Color(70, 140, 95)
		};
		String[] shapes = { "rect", "triangle", "circle" };
		List<PageMedia> pages = new ArrayList<>();
		for (int i = 0; i < pageColors.length; i++) {
			String key = "products/1/graphics/p" + (i + 1) + ".png";
			int w = (i % 2 == 0) ? 1200 : 700;
			int h = (i % 2 == 0) ? 800 : 1000;
			createLabeledTestPng(graphicsDir.resolve("p" + (i + 1) + ".png"), w, h, pageColors[i], shapes[i % 3],
					"PAGE " + (i + 1));
			pages.add(new PageMedia((long) (i + 1), "Page " + (i + 1), "excerpt" + (i + 1), key,
					"/api/products/1/brand/pages/" + (i + 1), "https://api.example.com/p" + (i + 1)));
		}

		GroundedMedia media = new GroundedMedia(
				"Test Product", "test topic",
				"products/1/graphics/cover0.png", "/api/products/1/brand/covers/0",
				"https://api.example.com/cover0",
				pages,
				"cover + " + pages.size() + " pages",
				"{\"summary\":\"cover + " + pages.size() + " pages\"}",
				covers);

		LocalFlipThroughRenderer.FlipRenderOutput output = renderer.render(1L, 100L, media, "Sample Flip", 0);

		assertNotNull(output);
		assertNotNull(output.videoUrl());
		assertTrue(output.videoUrl().startsWith("https://api.example.com/api/public/promote/videos/1/100/"));
		assertTrue(output.durationSeconds() > 0);
		assertEquals(0, output.coverVariant());

		Path storedMp4 = storageRoot.resolve("products/1/exports/promo-100.mp4");
		assertTrue(Files.exists(storedMp4), "Stored MP4 should exist at " + storedMp4);
		assertTrue(Files.size(storedMp4) > 0, "Stored MP4 should be non-empty");

		boolean ffprobeAvailable;
		try {
			Process pp = new ProcessBuilder("ffprobe", "-version").start();
			pp.waitFor();
			ffprobeAvailable = (pp.exitValue() == 0);
		} catch (Exception e) {
			ffprobeAvailable = false;
		}
		if (ffprobeAvailable) {
			ProcessBuilder probePb = new ProcessBuilder(
					"ffprobe", "-v", "error", "-show_entries", "format=duration",
					"-of", "default=noprint_wrappers=1:nokey=1", storedMp4.toAbsolutePath().toString());
			Process probeProc = probePb.start();
			String durStr = new String(probeProc.getInputStream().readAllBytes()).trim();
			probeProc.waitFor();
			double actualDuration = Double.parseDouble(durStr);
			assertTrue(actualDuration >= 17.5 && actualDuration <= 20.5,
					"MP4 duration should be within [17.5,20.5] but was " + actualDuration);
		}

		String sampleOut = System.getProperty("flip.sample.out");
		if (sampleOut != null && !sampleOut.isBlank()) {
			Path v0Path = Path.of(sampleOut + "-v0.mp4");
			Files.createDirectories(v0Path.getParent());
			Files.copy(storedMp4, v0Path, java.nio.file.StandardCopyOption.REPLACE_EXISTING);

			LocalFlipThroughRenderer.FlipRenderOutput outputV1 = renderer.render(1L, 101L, media, "Sample Flip", 1);
			assertNotNull(outputV1);
			assertEquals(1, outputV1.coverVariant());
			Path storedMp4V1 = storageRoot.resolve("products/1/exports/promo-101.mp4");
			assertTrue(Files.exists(storedMp4V1) && Files.size(storedMp4V1) > 0);
			if (ffprobeAvailable) {
				ProcessBuilder probePb = new ProcessBuilder(
						"ffprobe", "-v", "error", "-show_entries", "format=duration",
						"-of", "default=noprint_wrappers=1:nokey=1", storedMp4V1.toAbsolutePath().toString());
				Process probeProc = probePb.start();
				String durStr = new String(probeProc.getInputStream().readAllBytes()).trim();
				probeProc.waitFor();
				double actualDurationV1 = Double.parseDouble(durStr);
				assertTrue(actualDurationV1 >= 17.5 && actualDurationV1 <= 20.5,
						"v1 MP4 duration should be within [17.5,20.5] but was " + actualDurationV1);
			}
			Path v1Path = Path.of(sampleOut + "-v1.mp4");
			Files.copy(storedMp4V1, v1Path, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
		}

		try (Stream<Path> remaining = Files.list(workRoot)) {
			assertEquals(0L, remaining.count(), "Temp job workdir should be cleaned up");
		}
	}

	private static void createTestPng(Path path, int w, int h) throws IOException {
		createDistinctTestPng(path, w, h, Color.BLUE, null);
	}

	private static void createDistinctTestPng(Path path, int w, int h, Color bgColor, String shape) throws IOException {
		createLabeledTestPng(path, w, h, bgColor, shape, null);
	}

	private static void createLabeledTestPng(Path path, int w, int h, Color bgColor, String shape, String label) throws IOException {
		BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = img.createGraphics();
		g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
		g.setColor(bgColor);
		g.fillRect(0, 0, w, h);
		if ("circle".equals(shape)) {
			g.setColor(Color.WHITE);
			int d = Math.min(w, h) / 3;
			g.fillOval((w - d) / 2, (h - d) / 2, d, d);
		} else if ("rect".equals(shape)) {
			g.setColor(Color.YELLOW);
			int rw = w / 3;
			int rh = h / 4;
			g.fillRect((w - rw) / 2, (h - rh) / 2, rw, rh);
		} else if ("triangle".equals(shape)) {
			g.setColor(Color.CYAN);
			int[] xPts = {w / 2, w / 4, 3 * w / 4};
			int[] yPts = {h / 4, 3 * h / 4, 3 * h / 4};
			g.fillPolygon(xPts, yPts, 3);
		}
		if (label != null && !label.isBlank()) {
			g.setFont(new java.awt.Font(java.awt.Font.SANS_SERIF, java.awt.Font.BOLD, Math.min(w, h) / 8));
			java.awt.FontMetrics fm = g.getFontMetrics();
			int tx = (w - fm.stringWidth(label)) / 2;
			int ty = Math.min(h - 40, h / 5);
			g.setColor(Color.BLACK);
			g.drawString(label, tx + 3, ty + 3);
			g.setColor(Color.WHITE);
			g.drawString(label, tx, ty);
		}
		g.dispose();
		ImageIO.write(img, "png", path.toFile());
	}

	private static double smoothstep(double t) {
		t = Math.max(0, Math.min(1, t));
		return t * t * (3 - 2 * t);
	}

	private static double meanAbsDiff(BufferedImage a, BufferedImage b) {
		int w = Math.min(a.getWidth(), b.getWidth());
		int h = Math.min(a.getHeight(), b.getHeight());
		long sum = 0;
		int count = 0;
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				int ra = (a.getRGB(x, y) >> 16) & 0xFF;
				int ga = (a.getRGB(x, y) >> 8) & 0xFF;
				int ba = a.getRGB(x, y) & 0xFF;
				int rb = (b.getRGB(x, y) >> 16) & 0xFF;
				int gb = (b.getRGB(x, y) >> 8) & 0xFF;
				int bb = b.getRGB(x, y) & 0xFF;
				sum += Math.abs(ra - rb) + Math.abs(ga - gb) + Math.abs(ba - bb);
				count += 3;
			}
		}
		return count > 0 ? (double) sum / count : 0;
	}

	private static BufferedImage createSolidImage(int w, int h, Color color) {
		BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = img.createGraphics();
		g.setColor(color);
		g.fillRect(0, 0, w, h);
		g.dispose();
		return img;
	}

	// --- pickRepresentativeSections tests ---

	@Test
	void pickRepresentativeSections20Count8Picks8EvenlySpaced() {
		List<RelaySection> sections = new ArrayList<>();
		for (int i = 0; i < 20; i++) {
			RelaySection s = new RelaySection();
			s.setId((long) i);
			s.setTitle("S" + i);
			sections.add(s);
		}
		List<RelaySection> picked = PromoteMediaSelector.pickRepresentativeSections(sections, 8);
		assertEquals(8, picked.size(), "Should pick exactly 8 sections");
		assertEquals(sections.get(0), picked.get(0), "First section must be included");
		assertEquals(sections.get(19), picked.get(picked.size() - 1), "Last section must be included");
		// Strictly increasing indices
		for (int i = 1; i < picked.size(); i++) {
			int prevIdx = sections.indexOf(picked.get(i - 1));
			int currIdx = sections.indexOf(picked.get(i));
			assertTrue(currIdx > prevIdx,
					"Indices must be strictly increasing: " + prevIdx + " -> " + currIdx);
		}
	}

	@Test
	void pickRepresentativeSections20Count3MatchesLegacyBehaviour() {
		List<RelaySection> sections = new ArrayList<>();
		for (int i = 0; i < 20; i++) {
			RelaySection s = new RelaySection();
			s.setId((long) i);
			s.setTitle("S" + i);
			sections.add(s);
		}
		List<RelaySection> picked = PromoteMediaSelector.pickRepresentativeSections(sections, 3);
		assertEquals(3, picked.size());
		assertEquals(sections.get(0), picked.get(0), "First");
		assertEquals(sections.get(9), picked.get(1), "Middle (index 9 for size 20)");
		assertEquals(sections.get(19), picked.get(2), "Last");
	}

	@Test
	void pickRepresentativeSections5Count8ReturnsAll() {
		List<RelaySection> sections = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			RelaySection s = new RelaySection();
			s.setId((long) i);
			s.setTitle("S" + i);
			sections.add(s);
		}
		List<RelaySection> picked = PromoteMediaSelector.pickRepresentativeSections(sections, 8);
		assertEquals(5, picked.size(), "Should return all 5 when count exceeds size");
		assertEquals(sections, picked);
	}

	// --- Music command tests ---

	@Test
	void silentCommandContainsAn() throws Exception {
		PromoteRenderProperties props = new PromoteRenderProperties();
		MusicProperties musicProps = new MusicProperties();
		musicProps.setEnabled(false);
		LocalRenderProcessExecutor executor = mock(LocalRenderProcessExecutor.class);
		FileStorageService storage = mock(FileStorageService.class);
		PromoteMediaTokenService tokenService = mock(PromoteMediaTokenService.class);
		MusicLibrary musicLib = mock(MusicLibrary.class);
		MusicMoodMatcher moodMatcher = new MusicMoodMatcher();
		LocalFlipThroughRenderer renderer = new LocalFlipThroughRenderer(props, executor, storage, tokenService, musicProps, musicLib, moodMatcher);

		java.lang.reflect.Method method = LocalFlipThroughRenderer.class.getDeclaredMethod("buildSilentCommand", Path.class, Path.class);
		method.setAccessible(true);
		@SuppressWarnings("unchecked")
		List<String> cmd = (List<String>) method.invoke(renderer, Path.of("/tmp/frames"), Path.of("/tmp/out.mp4"));
		assertTrue(cmd.contains("-an"), "Silent command must contain -an");
		assertFalse(cmd.contains("-stream_loop"), "Silent command must not contain -stream_loop");
	}

	@Test
	void musicCommandContainsAudioFilters() throws Exception {
		PromoteRenderProperties props = new PromoteRenderProperties();
		MusicProperties musicProps = new MusicProperties();
		musicProps.setEnabled(true);
		musicProps.setVolume(0.8);
		musicProps.setFadeInSec(1.0);
		musicProps.setFadeOutSec(1.5);
		LocalRenderProcessExecutor executor = mock(LocalRenderProcessExecutor.class);
		FileStorageService storage = mock(FileStorageService.class);
		PromoteMediaTokenService tokenService = mock(PromoteMediaTokenService.class);
		MusicLibrary musicLib = mock(MusicLibrary.class);
		when(musicLib.getDir()).thenReturn(Path.of("/tmp/music"));
		MusicMoodMatcher moodMatcher = new MusicMoodMatcher();
		LocalFlipThroughRenderer renderer = new LocalFlipThroughRenderer(props, executor, storage, tokenService, musicProps, musicLib, moodMatcher);

		MusicLibrary.Track track = new MusicLibrary.Track("t1", "CALM", "T1", "c", "cc0", "1.0", "fs", "", "", "calm/t1.mp3", 60000, "2026-01-01T00:00:00Z", true);

		java.lang.reflect.Method method = LocalFlipThroughRenderer.class.getDeclaredMethod("buildMusicCommand", Path.class, Path.class, MusicLibrary.Track.class, int.class);
		method.setAccessible(true);
		@SuppressWarnings("unchecked")
		List<String> cmd = (List<String>) method.invoke(renderer, Path.of("/tmp/frames"), Path.of("/tmp/out.mp4"), track, 570);

		assertTrue(cmd.contains("-stream_loop"), "Music command must contain -stream_loop");
		assertTrue(cmd.stream().anyMatch(a -> a.contains("afade=t=in")), "Must contain afade=t=in");
		assertTrue(cmd.stream().anyMatch(a -> a.contains("afade=t=out")), "Must contain afade=t=out");
		assertTrue(cmd.contains("-c:a"), "Must contain -c:a");
		assertTrue(cmd.contains("aac"), "Must contain aac codec");
		assertTrue(cmd.contains("-shortest"), "Must contain -shortest");
		int acIdx = cmd.indexOf("-ac");
		assertTrue(acIdx >= 0 && acIdx + 1 < cmd.size() && "2".equals(cmd.get(acIdx + 1)),
				"Music command must contain -ac 2 for stereo output");
		assertFalse(cmd.contains("-an"), "Music command must NOT contain -an");
	}

	// --- Mood fallback tests ---

	@Test
	void resolveMusicTrackFallsBackToCalmForAnyEmptyMoodPool() throws Exception {
		MusicProperties musicProps = new MusicProperties();
		musicProps.setEnabled(true);
		musicProps.setDir(tempDir.resolve("music-fallback").toString());
		MusicLibrary musicLib = new MusicLibrary(musicProps, new ObjectMapper());
		musicLib.ensureDirectories();
		Files.writeString(musicLib.getDir().resolve("calm/c1.mp3"), "audio");
		musicLib.addTrack(new MusicLibrary.Track("c1", "CALM", "C1", "c", "cc0", "1.0", "fs", "", "",
				"calm/c1.mp3", 60000, "2026-01-01T00:00:00Z", true), "2026-01-15");

		PromoteRenderProperties props = new PromoteRenderProperties();
		LocalRenderProcessExecutor executor = mock(LocalRenderProcessExecutor.class);
		FileStorageService storage = mock(FileStorageService.class);
		PromoteMediaTokenService tokenService = mock(PromoteMediaTokenService.class);
		LocalFlipThroughRenderer renderer = new LocalFlipThroughRenderer(
				props, executor, storage, tokenService, musicProps, musicLib, new MusicMoodMatcher());

		// TECH title ("agent" keyword) with an empty TECH pool -> must fall back to CALM
		GroundedMedia media = new GroundedMedia("Surviving the Autonomous Agent Swarm", "ai agents",
				null, null, null, List.of(), null, null);
		java.lang.reflect.Method method = LocalFlipThroughRenderer.class.getDeclaredMethod(
				"resolveMusicTrack", Long.class, GroundedMedia.class, String.class);
		method.setAccessible(true);
		MusicLibrary.Track track = (MusicLibrary.Track) method.invoke(renderer, 42L, media,
				"Surviving the Autonomous Agent Swarm");

		assertNotNull(track, "TECH match with empty pool must not produce a silent video");
		assertEquals("CALM", track.mood(), "Fallback pool should be CALM");
	}

	// --- Integration test with music (guarded by ffmpeg+ffprobe availability) ---

	@Test
	void integrationRenderWithMusicProducesAacAudio() throws Exception {
 boolean ffmpegAvailable;
 try { Process p = new ProcessBuilder("ffmpeg", "-version").start(); p.waitFor(); ffmpegAvailable = (p.exitValue() == 0); } catch (Exception e) { ffmpegAvailable = false; }
 boolean ffprobeAvailable;
 try { Process p = new ProcessBuilder("ffprobe", "-version").start(); p.waitFor(); ffprobeAvailable = (p.exitValue() == 0); } catch (Exception e) { ffprobeAvailable = false; }
 Assumptions.assumeTrue(ffmpegAvailable && ffprobeAvailable, "ffmpeg/ffprobe not available; skipping music integration test");

 Path workRoot = tempDir.resolve("work-music-integration");
 Path storageRoot = tempDir.resolve("storage-music-integration");
 Path musicDir = tempDir.resolve("music-integration");
 Files.createDirectories(musicDir.resolve("calm"));

 Path musicFile = musicDir.resolve("calm/test-track.mp3");
 Process genProc = new ProcessBuilder("ffmpeg", "-y", "-f", "lavfi", "-i", "sine=frequency=440:duration=10", "-b:a", "128k", musicFile.toAbsolutePath().toString()).redirectErrorStream(true).start();
 genProc.getInputStream().readAllBytes();
 genProc.waitFor();
 Assumptions.assumeTrue(Files.exists(musicFile) && Files.size(musicFile) > 0, "Could not generate test music");

 PromoteRenderProperties props = new PromoteRenderProperties();
 props.setCinematicWorkDir(workRoot.toString());
 props.setCinematicMaxAttempts(1);
 props.setCinematicMaxConcurrency(1);
 props.setCinematicTimeoutSeconds(120);

 MusicProperties musicProps = new MusicProperties();
 musicProps.setEnabled(true);
 musicProps.setDir(musicDir.toString());
 musicProps.setVolume(0.8);
 musicProps.setFadeInSec(1.0);
 musicProps.setFadeOutSec(1.5);

 ObjectMapper om = new ObjectMapper();
 MusicLibrary musicLib = new MusicLibrary(musicProps, om);
 musicLib.ensureDirectories();
 musicLib.addTrack(new MusicLibrary.Track("test-track", "CALM", "Test Track", "tester", "cc0", "1.0", "test", "", "", "calm/test-track.mp3", 10000, "2026-01-01T00:00:00Z", true), "2026-01-15");

 MusicMoodMatcher moodMatcher = new MusicMoodMatcher();
 FileStorageService storage = new FileStorageService(storageRoot.toString());
 PromoteMediaTokenService tokenService = new PromoteMediaTokenService(om, "test-secret");
 LocalRenderProcessExecutor executor = new com.expnai.relay.features.promote.render.runtime.DefaultLocalRenderProcessExecutor();

 LocalFlipThroughRenderer renderer = new LocalFlipThroughRenderer(props, executor, storage, tokenService, musicProps, musicLib, moodMatcher);
 org.springframework.test.util.ReflectionTestUtils.setField(renderer, "publicApiUrl", "https://api.example.com");

 Path coverFile = storageRoot.resolve("products/2/graphics/cover.png");
 Path page1File = storageRoot.resolve("products/2/graphics/p1.png");
 Path page2File = storageRoot.resolve("products/2/graphics/p2.png");
 Files.createDirectories(coverFile.getParent());
 createDistinctTestPng(coverFile, 800, 1200, new Color(180, 60, 60), "circle");
 createDistinctTestPng(page1File, 1200, 800, new Color(60, 120, 60), "rect");
 createDistinctTestPng(page2File, 600, 900, new Color(60, 60, 150), "triangle");

 GroundedMedia media = new GroundedMedia("Calm Journal", "mindfulness", "products/2/graphics/cover.png", null, null,
 List.of(new PageMedia(1L, "Page 1", "excerpt1", "products/2/graphics/p1.png", null, null),
 new PageMedia(2L, "Page 2", "excerpt2", "products/2/graphics/p2.png", null, null)),
 "cover + 2 pages", null);

 LocalFlipThroughRenderer.FlipRenderOutput output = renderer.render(2L, 200L, media, "Calm Journal Demo");
 assertNotNull(output);
 Path storedMp4 = storageRoot.resolve("products/2/exports/promo-200.mp4");
 assertTrue(Files.exists(storedMp4), "Stored MP4 should exist at " + storedMp4);
 assertTrue(Files.size(storedMp4) > 0, "Stored MP4 should be non-empty");

 ProcessBuilder probePb = new ProcessBuilder("ffprobe", "-v", "error", "-select_streams", "a:0", "-show_entries", "stream=codec_name", "-of", "default=noprint_wrappers=1:nokey=1", storedMp4.toAbsolutePath().toString());
 Process probeProc = probePb.start();
 String codec = new String(probeProc.getInputStream().readAllBytes()).trim();
 probeProc.waitFor();
 assertEquals("aac", codec, "Audio codec should be aac, got: " + codec);

 ProcessBuilder durPb = new ProcessBuilder("ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "default=noprint_wrappers=1:nokey=1", storedMp4.toAbsolutePath().toString());
 Process durProc = durPb.start();
 String durStr = new String(durProc.getInputStream().readAllBytes()).trim();
 durProc.waitFor();
 double actualDuration = Double.parseDouble(durStr);
 assertTrue(actualDuration >= 17.5 && actualDuration <= 20.5, "MP4 duration should be within [17.5,20.5] but was " + actualDuration);

 String sampleOut = System.getProperty("flip.sample.out");
 if (sampleOut != null && !sampleOut.isBlank() && sampleOut.endsWith(".mp4")) {
 Path samplePath = Path.of(sampleOut);
 Files.createDirectories(samplePath.getParent());
 Files.copy(storedMp4, samplePath, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
 }
	}
}