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
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import javax.imageio.ImageIO;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.domain.entity.RelayProductFile;
import com.expnai.relay.features.ai.BrandingLlmService;
import com.expnai.relay.features.ai.BrandingLlmService.BrandPalette;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.promote.music.MusicLibrary;
import com.expnai.relay.features.promote.music.MusicMoodMatcher;
import com.expnai.relay.features.promote.music.MusicProperties;
import com.expnai.relay.features.promote.render.PromoteRenderEngine.RenderRequest;
import com.expnai.relay.features.promote.render.PromoteRenderEngine.RenderResult;
import com.expnai.relay.features.promote.render.PromoteRenderProperties.EngineMode;
import com.expnai.relay.features.promote.render.runtime.BrandVisualTheme;
import com.expnai.relay.features.promote.service.PromoCaptionBuilder;
import com.expnai.relay.features.promote.render.runtime.FlipThroughTextLayout;
import com.expnai.relay.features.promote.render.runtime.FlipThroughTextLayout.WrappedText;
import com.expnai.relay.features.promote.render.runtime.FlipThroughTimeline;
import com.expnai.relay.features.promote.render.runtime.FlipThroughTimeline.Segment;
import com.expnai.relay.features.promote.render.runtime.FlipThroughTimeline.Timeline;
import com.expnai.relay.features.promote.render.runtime.FlipThroughTimeline.TimelineWithEndCard;
import com.expnai.relay.features.promote.render.runtime.FlipThroughVariantSelector;
import com.expnai.relay.features.promote.render.runtime.LocalFlipThroughRenderer;
import com.expnai.relay.features.promote.render.runtime.LocalFlipThroughRenderer.RenderOptions;
import com.expnai.relay.features.promote.render.runtime.LocalRenderProcessExecutor;
import com.expnai.relay.features.promote.render.runtime.PageTurnFrameComposer;
import com.expnai.relay.features.promote.render.runtime.ProductPdfPageExtractor;
import com.expnai.relay.features.promote.render.runtime.ProductPdfPageExtractor.ExtractedPage;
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

		// The page at scale 1.0 should be centered around (width/2, pageCenterY). Compute expected displayed area.
		int pw = page.getWidth();
		int ph = page.getHeight();
		double scale = 1.0;
		int displayedW = (int) Math.round(pw * scale);
		int displayedH = (int) Math.round(ph * scale);
		int drawY = (int) Math.round(composer.getPageCenterY() - displayedH / 2.0);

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
		int rgbCenter = frame.getRGB(midX, (int) Math.round(composer.getPageCenterY()));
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

	// --- Shorts look upgrade unit tests ---

	@Test
	void sectionTitleCarryForwardMappingHandlesPrefixCarryForwardNormalizationAndMultiSection() {
		List<String> sectionTitles = List.of(
				"Section One: Reading Early Signals",
				"Section Two — Building Distance & Calm Habits With A Very Long Subtitle That Exceeds Sixty Characters",
				"Section Three: Recovery Routine");
		List<String> pageTexts = List.of(
				"Welcome preface before any section starts.",
				"SECTION 1\nSection One: Reading Early Signals\nWatch your dog's ears and posture.",
				"Continuation page with practical exercises and checklists.",
				"More wrap-up notes.\nSection Two - Building Distance & Calm Habits With A Very Long Subtitle That Exceeds Sixty Characters\nStart at 15 feet.",
				"Follow-up drills that casually mention Section One: Reading Early Signals again.",
				"Section Three: Recovery Routine\nCool down after each walk.");

		List<String> mapped = ProductPdfPageExtractor.mapSectionTitles(pageTexts, sectionTitles);
		assertEquals(6, mapped.size());
		assertNull(mapped.get(0), "Pages before first section must have no title");
		assertEquals("Section One: Reading Early Signals", mapped.get(1));
		assertEquals("Section One: Reading Early Signals", mapped.get(2), "Must carry forward active section");
		assertEquals(sectionTitles.get(1), mapped.get(3), "Case/punctuation normalized first ~60 chars match");
		assertEquals(sectionTitles.get(1), mapped.get(4), "Must not regress to earlier section when mentioned later");
		assertEquals("Section Three: Recovery Routine", mapped.get(5));
	}

	@Test
	void priceFormattingSupportsSymbolsOtherCurrenciesAndOmitsEmpty() {
		assertEquals("$9.99", BrandVisualTheme.formatPrice(new BigDecimal("9.99"), "USD"));
		assertEquals("$12.00", BrandVisualTheme.formatPrice(new BigDecimal("12"), null));
		assertEquals("$12.00", BrandVisualTheme.formatPrice(new BigDecimal("12"), " "));
		assertEquals("€14.50", BrandVisualTheme.formatPrice(new BigDecimal("14.5"), "eur"));
		assertEquals("£7.99", BrandVisualTheme.formatPrice(new BigDecimal("7.99"), "GBP"));
		assertEquals("9.99 CAD", BrandVisualTheme.formatPrice(new BigDecimal("9.99"), "cad"));
		assertEquals("25.00 AUD", BrandVisualTheme.formatPrice(new BigDecimal("25"), "AUD"));
		assertNull(BrandVisualTheme.formatPrice(null, "USD"));
		assertNull(BrandVisualTheme.formatPrice(BigDecimal.ZERO, "USD"));
		assertNull(BrandVisualTheme.formatPrice(new BigDecimal("-5.00"), "USD"));
	}

	@Test
	void textWrapAndAutoShrinkAlwaysFitsWidthAndMaxLines() {
		BufferedImage canvas = new BufferedImage(1080, 400, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = canvas.createGraphics();
		try {
			int maxWidth = 1080 - 64 * 2; // 952px
			List<String> samples = List.of(
					"Calm Walk Guide",
					"Inside “Calm Walk Guide” — a 20-second flip-through",
					"A remarkably detailed, comprehensive, multi-clause digital workbook title that definitely needs wrapping and shrinking to stay safely inside margins",
					"SupercalifragilisticexpialidociousUnbreakableTokenWithoutSpacesForStressTestingOverflow");

			for (String sample : samples) {
				WrappedText wrapped = FlipThroughTextLayout.fitText(g, sample, Font.BOLD, 78, 36, maxWidth, 3);
				assertFalse(wrapped.isEmpty(), "Wrapped lines should not be empty for: " + sample);
				assertTrue(wrapped.lines().size() <= 3,
						"Should wrap to at most 3 lines, got " + wrapped.lines().size() + " for: " + sample);
				FontMetrics fm = g.getFontMetrics(wrapped.font());
				for (String line : wrapped.lines()) {
					int w = fm.stringWidth(line);
					assertTrue(w <= maxWidth,
							"Line width " + w + " exceeded maxWidth " + maxWidth + ": '" + line + "'");
				}
			}
		}
		finally {
			g.dispose();
		}
	}

	@Test
	void brandBackgroundGradientGuaranteesStrongContrastEvenForLightInkPalettes() {
		List<BrandPalette> palettes = new ArrayList<>(BrandingLlmService.HOUSE_PALETTES);
		palettes.add(new BrandPalette(
				"Sample", List.of("#f3f5f2", "#0d1317", "#f04e23", "#e8ecef", "#5a666e"), "Inter", "Inter"));
		palettes.add(new BrandPalette(
				"Very Light Ink", List.of("#ffffff", "#f5f5f5", "#ffeb3b", "#eeeeee", "#dddddd"), "Inter", "Inter"));
		palettes.add(new BrandPalette(
				"Pure Black Ink", List.of("#ffffff", "#000000", "#111111", "#cccccc", "#888888"), "Inter", "Inter"));
		palettes.add(null);

		for (BrandPalette pal : palettes) {
			BrandVisualTheme theme = BrandVisualTheme.fromPalette(pal);
			double topLum = BrandVisualTheme.relativeLuminance(theme.bgTop());
			double botLum = BrandVisualTheme.relativeLuminance(theme.bgBottom());
			double topContrast = BrandVisualTheme.contrastRatio(theme.bgTop(), Color.WHITE);
			double botContrast = BrandVisualTheme.contrastRatio(theme.bgBottom(), Color.WHITE);

			assertTrue(topLum <= BrandVisualTheme.MAX_TOP_LUMINANCE + 1e-6,
					"bgTop luminance too high (" + topLum + ") for palette " + pal);
			assertTrue(botLum <= BrandVisualTheme.MAX_BOTTOM_LUMINANCE + 1e-6,
					"bgBottom luminance too high (" + botLum + ") for palette " + pal);
			assertTrue(topContrast >= 7.0,
					"bgTop contrast against white must be >= 7.0, got " + topContrast + " for " + pal);
			assertTrue(botContrast >= 7.0,
					"bgBottom contrast against white must be >= 7.0, got " + botContrast + " for " + pal);
			assertTrue(botLum > topLum,
					"bgBottom should be lighter than bgTop for smooth gradient (" + topLum + " vs " + botLum + ")");
		}
	}

	@Test
	void hookTextReplacesGenericLegacyTitlesAndPreservesCustomTitles() {
		assertTrue(FlipThroughTextLayout.resolveHookText("3 things inside", "Calm Walk Guide", 0)
				.contains("Calm Walk Guide"));
		assertTrue(FlipThroughTextLayout.resolveHookText("Set the distance", "Calm Walk Guide", 1)
				.contains("Calm Walk Guide"));
		assertTrue(FlipThroughTextLayout.resolveHookText("Short 4", "Calm Walk Guide", 2)
				.contains("Calm Walk Guide"));
		assertEquals("Why your leash walks feel chaotic",
				FlipThroughTextLayout.resolveHookText("Why your leash walks feel chaotic", "Calm Walk Guide", 0));
	}

	@Test
	void hookTextWithPromiseReplacesGenericAndOldAutoButKeepsCustom() {
		String promise = "Turn messy notes into 30 days of content without rigid spreadsheets";
		String generic = FlipThroughTextLayout.resolveHookText("3 things inside", "Calm Walk Guide", 0, promise);
		assertTrue(generic.contains("Turn messy notes"), generic);
		String oldAuto = FlipThroughTextLayout.resolveHookText(
				PromoCaptionBuilder.title("Calm Walk Guide", 1), "Calm Walk Guide", 0, promise);
		assertTrue(oldAuto.contains("Turn messy notes"), oldAuto);
		assertEquals("My custom hook",
				FlipThroughTextLayout.resolveHookText("My custom hook", "Calm Walk Guide", 0, promise));
		assertEquals("My custom hook",
				FlipThroughTextLayout.resolveHookText("My custom hook", "Calm Walk Guide", 0, null));
	}

	@Test
	void timelineWithEndCardStaysWithin18To20SecondsForAllImageCounts() {
		for (int n = 2; n <= 9; n++) {
			for (boolean coverLast : new boolean[] { false, true }) {
				TimelineWithEndCard t = FlipThroughTimeline.buildWithEndCard(n, coverLast);
				assertEquals(60, t.endCardFrames(), "End card must be 2.0s (60 frames)");
				assertTrue(t.durationSeconds() >= 17.5 && t.durationSeconds() <= 20.0,
						"n=" + n + " coverLast=" + coverLast + " duration=" + t.durationSeconds());
			}
		}
	}

	@Test
	void pdfExtractorSkipsCoverTocBlankPagesAndMapsSections() throws Exception {
		Path pdfPath = tempDir.resolve("book-with-frontmatter.pdf");
		List<String> sectionTitles = List.of("Section One", "Section Two");
		try (PDDocument doc = new PDDocument()) {
			// Page 0: short cover page (no section title)
			PDPage cover = new PDPage(PDRectangle.LETTER);
			doc.addPage(cover);
			try (PDPageContentStream cs = new PDPageContentStream(doc, cover)) {
				cs.beginText();
				cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD), 28);
				cs.newLineAtOffset(72, 620);
				cs.showText("Calm Walk Guide");
				cs.endText();
			}
			// Page 1: Table of Contents
			PDPage toc = new PDPage(PDRectangle.LETTER);
			doc.addPage(toc);
			try (PDPageContentStream cs = new PDPageContentStream(doc, toc)) {
				cs.beginText();
				cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD), 20);
				cs.newLineAtOffset(72, 700);
				cs.showText("Table of contents");
				cs.newLineAtOffset(0, -30);
				cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
				cs.showText("1. Section One .... 3");
				cs.endText();
			}
			// Page 2: Near-empty blank page
			doc.addPage(new PDPage(PDRectangle.LETTER));
			// Page 3: Real content page for Section One
			addRichPdfPage(doc, "Section One", "Practical leash cues and calm observation habits.");
			// Page 4: Continuation page (carries forward Section One)
			addRichPdfPage(doc, "Daily Walk Checklist", "Review your distance markers before every walk.");
			// Page 5: Section Two
			addRichPdfPage(doc, "Section Two", "Building steady focus in busy neighborhood parks.");
			doc.save(pdfPath.toFile());
		}

		List<ExtractedPage> pages = ProductPdfPageExtractor.extractPages(pdfPath, sectionTitles, 24);
		assertEquals(3, pages.size(), "Cover, TOC, and blank pages should be skipped");
		assertEquals("Section One", pages.get(0).sectionTitle());
		assertEquals("Section One", pages.get(1).sectionTitle());
		assertEquals("Section Two", pages.get(2).sectionTitle());
		assertTrue(pages.get(0).page().getWidth() >= 950 && pages.get(0).page().getHeight() > pages.get(0).page().getWidth(),
				"Extracted Letter page should be portrait ~1020px wide");

		// Verify findLatestLetterPdfKey helper
		RelayProductFile f1 = new RelayProductFile();
		f1.setFileType("pdf_a4");
		f1.setVersion(2);
		f1.setUrl("products/1/exports/a4.pdf");
		RelayProductFile f2 = new RelayProductFile();
		f2.setFileType("pdf_letter");
		f2.setVersion(1);
		f2.setUrl("products/1/exports/letter-v1.pdf");
		RelayProductFile f3 = new RelayProductFile();
		f3.setFileType("pdf_letter");
		f3.setVersion(2);
		f3.setUrl("products/1/exports/letter-v2.pdf");
		assertEquals("products/1/exports/letter-v2.pdf",
				ProductPdfPageExtractor.findLatestLetterPdfKey(List.of(f1, f2, f3)));
	}

	@Test
	void fallbackPaperCardRendersBigPortraitPageWithPalettePaperColor() {
		BrandPalette palette = new BrandPalette(
				"Sample", List.of("#f3f5f2", "#0d1317", "#f04e23", "#e8ecef", "#5a666e"), "Inter", "Inter");
		BrandVisualTheme theme = BrandVisualTheme.fromPalette(palette);
		PageTurnFrameComposer composer = new PageTurnFrameComposer(1080, 1920);
		BufferedImage wideIllustration = createSolidImage(1200, 900, new Color(40, 120, 180));

		BufferedImage card = composer.prepareFallbackPageCard(wideIllustration, theme);
		assertEquals(composer.getPageW(), card.getWidth(), "Fallback paper card should span full pageW (88%)");
		assertTrue(card.getHeight() > card.getWidth(), "Fallback paper card must be portrait");

		// Margin inside card should show palette paper colour #f3f5f2
		int marginRgb = card.getRGB(20, 40);
		Color marginColor = new Color(marginRgb);
		assertTrue(Math.abs(marginColor.getRed() - 0xF3) <= 3
				&& Math.abs(marginColor.getGreen() - 0xF5) <= 3
				&& Math.abs(marginColor.getBlue() - 0xF2) <= 3,
				"Paper card margin should use palette col[0], got " + marginColor);
	}

	// --- PDF-backed integration test + reviewer sample renders (v0 & v1) ---

	@Test
	void integrationRenderWithTestPdfVerifiesLookAndWritesReviewerSamples() throws Exception {
		boolean ffmpegAvailable = isCommandAvailable("ffmpeg", "-version");
		boolean ffprobeAvailable = isCommandAvailable("ffprobe", "-version");
		Assumptions.assumeTrue(ffmpegAvailable && ffprobeAvailable,
				"ffmpeg/ffprobe not available on PATH; skipping PDF integration test");

		Path workRoot = tempDir.resolve("work-pdf-integration");
		Path storageRoot = tempDir.resolve("storage-pdf-integration");
		PromoteRenderProperties props = new PromoteRenderProperties();
		props.setCinematicWorkDir(workRoot.toString());
		props.setCinematicMaxAttempts(1);
		props.setCinematicMaxConcurrency(1);
		props.setCinematicTimeoutSeconds(180);

		FileStorageService storage = new FileStorageService(storageRoot.toString());
		PromoteMediaTokenService tokenService = new PromoteMediaTokenService(new ObjectMapper(), "test-secret");
		LocalRenderProcessExecutor executor =
				new com.expnai.relay.features.promote.render.runtime.DefaultLocalRenderProcessExecutor();

		MusicProperties musicProps = new MusicProperties();
		musicProps.setEnabled(false);
		MusicLibrary musicLib = mock(MusicLibrary.class);
		MusicMoodMatcher moodMatcher = new MusicMoodMatcher();
		LocalFlipThroughRenderer renderer = new LocalFlipThroughRenderer(
				props, executor, storage, tokenService, musicProps, musicLib, moodMatcher);
		org.springframework.test.util.ReflectionTestUtils.setField(renderer, "publicApiUrl", "https://api.example.com");

		// Fake palette specified for reviewer samples
		BrandPalette fakePalette = new BrandPalette(
				"Calm Walk",
				List.of("#f3f5f2", "#0d1317", "#f04e23", "#e8ecef", "#5a666e"),
				"DejaVu Sans",
				"DejaVu Sans");
		List<String> sectionTitles = List.of(
				"Section One",
				"Section Two",
				"Section Three",
				"Section Four",
				"Section Five",
				"Section Six");

		// Build 6-page portrait US-Letter test PDF
		Path exportsDir = storageRoot.resolve("products/10/exports");
		Path graphicsDir = storageRoot.resolve("products/10/graphics");
		Files.createDirectories(exportsDir);
		Files.createDirectories(graphicsDir);

		String pdfKey = "products/10/exports/calm-walk-guide-letter-v1.pdf";
		Path pdfPath = storageRoot.resolve(pdfKey);
		try (PDDocument doc = new PDDocument()) {
			String[] blurbs = {
					"Start every walk with a calm pause at the door before stepping onto the sidewalk.",
					"Choose wide paths and cross early so your dog stays relaxed below threshold.",
					"Read tail carriage, ear angle, and breathing to spot tension two steps earlier.",
					"Use a relaxed J-shaped leash loop and reward every voluntary check-in.",
					"End the session while things are going well to lock in a positive memory.",
					"Track distance, triggers, and small wins across your fourteen-day plan."
			};
			for (int i = 0; i < sectionTitles.size(); i++) {
				addRichPdfPage(doc, sectionTitles.get(i), blurbs[i]);
			}
			doc.save(pdfPath.toFile());
		}

		// Create 2 distinct portrait cover variants
		createLabeledTestPng(graphicsDir.resolve("cover0.png"), 800, 1200, new Color(22, 46, 56), "circle", "CALM WALK");
		createLabeledTestPng(graphicsDir.resolve("cover1.png"), 800, 1200, new Color(185, 68, 34), "rect", "CALM WALK");

		List<CoverMedia> covers = List.of(
				new CoverMedia(0, "products/10/graphics/cover0.png", "/api/products/10/brand/covers/0"),
				new CoverMedia(1, "products/10/graphics/cover1.png", "/api/products/10/brand/covers/1"));

		GroundedMedia media = new GroundedMedia(
				"Calm Walk Guide",
				"Calm leash walks for reactive dogs",
				"products/10/graphics/cover0.png",
				"/api/products/10/brand/covers/0",
				"https://api.example.com/cover0",
				List.of(),
				"cover + 6 PDF pages",
				"{\"summary\":\"cover + 6 PDF pages\"}",
				covers,
				fakePalette,
				sectionTitles);

		RenderOptions options = new RenderOptions(fakePalette, pdfKey, sectionTitles, "$9.99");

		LocalFlipThroughRenderer.FlipRenderOutput outV0 = renderer.render(10L, 1000L, media, "3 things inside", 0, options);
		LocalFlipThroughRenderer.FlipRenderOutput outV1 = renderer.render(10L, 1001L, media, "Set the distance", 1, options);

		Path mp4V0 = storageRoot.resolve("products/10/exports/promo-1000.mp4");
		Path mp4V1 = storageRoot.resolve("products/10/exports/promo-1001.mp4");
		assertTrue(Files.exists(mp4V0) && Files.size(mp4V0) > 0);
		assertTrue(Files.exists(mp4V1) && Files.size(mp4V1) > 0);
		assertEquals(0, outV0.coverVariant());
		assertEquals(1, outV1.coverVariant());

		// Copy reviewer samples to target/flip-sample-v0.mp4 and target/flip-sample-v1.mp4
		Path targetDir = Path.of("target");
		Files.createDirectories(targetDir);
		Files.copy(mp4V0, targetDir.resolve("flip-sample-v0.mp4"), StandardCopyOption.REPLACE_EXISTING);
		Files.copy(mp4V1, targetDir.resolve("flip-sample-v1.mp4"), StandardCopyOption.REPLACE_EXISTING);

		// 1. Duration check: 17-21 s for both variants
		double durV0 = probeDuration(mp4V0);
		double durV1 = probeDuration(mp4V1);
		assertTrue(durV0 >= 17.0 && durV0 <= 21.0, "v0 duration should be 17-21s, got " + durV0);
		assertTrue(durV1 >= 17.0 && durV1 <= 21.0, "v1 duration should be 17-21s, got " + durV1);

		// 2. Frame at ~1.0 s contains hook text region non-background pixels
		Path hookFramePath = tempDir.resolve("frame-hook.png");
		extractFrameAt(mp4V0, "1.0", hookFramePath);
		BufferedImage hookFrame = ImageIO.read(hookFramePath.toFile());
		BrandVisualTheme theme = BrandVisualTheme.fromPalette(fakePalette);
		BufferedImage cleanBg = new PageTurnFrameComposer(hookFrame.getWidth(), hookFrame.getHeight())
				.prepareBrandBackground(theme);
		int brightHookPixels = 0;
		for (int y = 40; y < 270; y++) {
			for (int x = 64; x < hookFrame.getWidth() - 64; x++) {
				int rgb = hookFrame.getRGB(x, y);
				int r = (rgb >> 16) & 0xFF;
				int g = (rgb >> 8) & 0xFF;
				int b = rgb & 0xFF;
				int bgRgb = cleanBg.getRGB(x, y);
				int br = (bgRgb >> 16) & 0xFF;
				int bg = (bgRgb >> 8) & 0xFF;
				int bb = bgRgb & 0xFF;
				if (Math.abs(r - br) + Math.abs(g - bg) + Math.abs(b - bb) > 250 && r > 180 && g > 180 && b > 180) {
					brightHookPixels++;
				}
			}
		}
		assertTrue(brightHookPixels > 500,
				"Frame at ~1s should contain crisp bright hook text pixels in top band, found " + brightHookPixels);

		// 3. Page frame (~3.8 s, interior PDF page hold): page bounding box width >= 85% of frame width
		Path pageFramePath = tempDir.resolve("frame-page.png");
		extractFrameAt(mp4V0, "3.8", pageFramePath);
		BufferedImage pageFrame = ImageIO.read(pageFramePath.toFile());
		int scanY = (int) Math.round(pageFrame.getHeight() * PageTurnFrameComposer.PAGE_CENTER_Y_RATIO);
		int minX = pageFrame.getWidth();
		int maxX = -1;
		for (int x = 0; x < pageFrame.getWidth(); x++) {
			int rgb = pageFrame.getRGB(x, scanY);
			int r = (rgb >> 16) & 0xFF;
			int g = (rgb >> 8) & 0xFF;
			int b = rgb & 0xFF;
			if (r > 210 && g > 210 && b > 210) {
				if (x < minX) minX = x;
				if (x > maxX) maxX = x;
			}
		}
		int pageBoxWidth = maxX >= minX ? (maxX - minX + 1) : 0;
		double widthFraction = (double) pageBoxWidth / pageFrame.getWidth();
		assertTrue(widthFraction >= 0.85,
				"PDF page bounding box width must be >= 85% of frame width, got "
						+ String.format("%.1f%% (%d/%d)", widthFraction * 100.0, pageBoxWidth, pageFrame.getWidth()));

		// 4. Last frame is end card (distinct from interior page frame)
		Path endFramePath = tempDir.resolve("frame-end.png");
		extractLastFrame(mp4V0, endFramePath);
		BufferedImage endFrame = ImageIO.read(endFramePath.toFile());
		double endVsPageDiff = meanAbsDiff(pageFrame, endFrame);
		assertTrue(endVsPageDiff > 45.0,
				"End card frame must differ substantially from an interior page frame, meanAbsDiff=" + endVsPageDiff);
	}

	private static void addRichPdfPage(PDDocument doc, String heading, String summary) throws IOException {
		PDPage page = new PDPage(PDRectangle.LETTER);
		doc.addPage(page);
		try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
			// Soft top accent bar on white portrait page
			cs.setNonStrokingColor(new Color(0xF0, 0x4E, 0x23));
			cs.addRect(56, 738, 500, 6);
			cs.fill();

			// Heading
			cs.beginText();
			cs.setNonStrokingColor(new Color(0x0D, 0x13, 0x17));
			cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD), 24);
			cs.newLineAtOffset(56, 700);
			cs.showText(heading);
			cs.endText();

			// Subtle callout box so the page looks like a real designed ebook spread
			cs.setNonStrokingColor(new Color(0xE8, 0xEC, 0xEF));
			cs.addRect(56, 610, 500, 64);
			cs.fill();

			cs.beginText();
			cs.setNonStrokingColor(new Color(0x0D, 0x13, 0x17));
			cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA_OBLIQUE), 13);
			cs.newLineAtOffset(72, 646);
			cs.showText(summary);
			cs.endText();

			// Body prose paragraphs
			String[] lines = {
					"Consistent short practice sessions outperform long stressful outings every time.",
					"Keep your shoulders loose, breathe steadily, and scan the environment ahead.",
					"When a trigger appears at distance, mark the calm glance and reward immediately.",
					"Step behind a parked car or onto a quiet side driveway whenever space narrows.",
					"Over two weeks these predictable micro-routines turn reactive habits into calm focus.",
					"Checklist: loose harness, high-value treats, six-foot leash, and a clear exit route.",
					"Remember: distance is your best training tool, and ending early is always a win."
			};
			float y = 568;
			for (int para = 0; para < 3; para++) {
				for (String line : lines) {
					cs.beginText();
					cs.setNonStrokingColor(new Color(0x22, 0x28, 0x2E));
					cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
					cs.newLineAtOffset(56, y);
					cs.showText(line);
					cs.endText();
					y -= 20;
				}
				y -= 14;
			}
		}
	}

	private static boolean isCommandAvailable(String... cmd) {
		try {
			Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
			p.getInputStream().readAllBytes();
			p.waitFor();
			return p.exitValue() == 0;
		}
		catch (Exception ex) {
			return false;
		}
	}

	private static double probeDuration(Path mp4) throws Exception {
		Process proc = new ProcessBuilder(
				"ffprobe", "-v", "error", "-show_entries", "format=duration",
				"-of", "default=noprint_wrappers=1:nokey=1", mp4.toAbsolutePath().toString())
				.redirectErrorStream(true).start();
		String out = new String(proc.getInputStream().readAllBytes()).trim();
		proc.waitFor();
		return Double.parseDouble(out);
	}

	private static void extractFrameAt(Path mp4, String seconds, Path outPng) throws Exception {
		Process proc = new ProcessBuilder(
				"ffmpeg", "-y", "-ss", seconds, "-i", mp4.toAbsolutePath().toString(),
				"-frames:v", "1", outPng.toAbsolutePath().toString())
				.redirectErrorStream(true).start();
		proc.getInputStream().readAllBytes();
		proc.waitFor();
		assertEquals(0, proc.exitValue(), "ffmpeg frame extraction failed at " + seconds + "s");
	}

	private static void extractLastFrame(Path mp4, Path outPng) throws Exception {
		Process proc = new ProcessBuilder(
				"ffmpeg", "-y", "-sseof", "-0.2", "-i", mp4.toAbsolutePath().toString(),
				"-update", "1", "-frames:v", "1", outPng.toAbsolutePath().toString())
				.redirectErrorStream(true).start();
		proc.getInputStream().readAllBytes();
		proc.waitFor();
		assertEquals(0, proc.exitValue(), "ffmpeg last-frame extraction failed");
	}
}