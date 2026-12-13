package com.expnai.relay.features.promote.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Assumptions;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.promote.render.PromoteRenderEngine.RenderRequest;
import com.expnai.relay.features.promote.render.PromoteRenderEngine.RenderResult;
import com.expnai.relay.features.promote.render.PromoteRenderProperties.EngineMode;
import com.expnai.relay.features.promote.render.runtime.LocalFlipThroughRenderer;
import com.expnai.relay.features.promote.render.runtime.LocalRenderProcessExecutor;
import com.expnai.relay.features.promote.render.runtime.LocalRenderProcessExecutor.ProcessResult;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.PageMedia;
import com.expnai.relay.features.promote.service.PromoteMediaTokenService;
import com.fasterxml.jackson.databind.ObjectMapper;

class FlipThroughRenderTest {

	@TempDir
	Path tempDir;

	// --- EngineMode parse tests ---

	@Test
	void engineModeParsesFlipthroughAliases() {
		assertEquals(EngineMode.FLIPTHROUGH, EngineMode.parse("flipthrough"));
		assertEquals(EngineMode.FLIPTHROUGH, EngineMode.parse("flip-through"));
		assertEquals(EngineMode.FLIPTHROUGH, EngineMode.parse("flip_through"));
		assertEquals(EngineMode.FLIPTHROUGH, EngineMode.parse("ffmpeg"));
		assertEquals(EngineMode.FLIPTHROUGH, EngineMode.parse("free"));
		assertEquals(EngineMode.FLIPTHROUGH, EngineMode.parse("FLIPTHROUGH"));
		assertEquals(EngineMode.FLIPTHROUGH, EngineMode.parse("  Flip-Through  "));
	}

	@Test
	void engineModePreservesExistingAliases() {
		assertEquals(EngineMode.HIGGSFIELD, EngineMode.parse("higgsfield"));
		assertEquals(EngineMode.CINEMATIC, EngineMode.parse("cinematic"));
		assertEquals(EngineMode.CINEMATIC, EngineMode.parse("remotion"));
		assertEquals(EngineMode.CINEMATIC, EngineMode.parse("local"));
		assertEquals(EngineMode.CINEMATIC_PILOT, EngineMode.parse("cinematic_pilot"));
		assertEquals(EngineMode.CINEMATIC_PILOT, EngineMode.parse("pilot"));
		assertEquals(EngineMode.GEMINI_VIDEO, EngineMode.parse("gemini_video"));
		assertEquals(EngineMode.GEMINI_VIDEO, EngineMode.parse("gemini"));
		assertEquals(EngineMode.GEMINI_VIDEO, EngineMode.parse("ai_video"));
	}

	@Test
	void engineModeDefaultsToFlipthrough() {
		assertEquals(EngineMode.FLIPTHROUGH, EngineMode.parse(null));
		assertEquals(EngineMode.FLIPTHROUGH, EngineMode.parse(""));
		assertEquals(EngineMode.FLIPTHROUGH, EngineMode.parse("   "));
		assertEquals(EngineMode.FLIPTHROUGH, EngineMode.parse("unknown_engine"));
	}

	// --- Selector tests ---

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
		assertFalse(selector.requiresHiggsfieldFor(false));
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

	// --- Duration math tests ---

	@Test
	void durationMathComputesCorrectly() {
		PromoteRenderProperties props = new PromoteRenderProperties();
		LocalRenderProcessExecutor executor = mock(LocalRenderProcessExecutor.class);
		FileStorageService storage = mock(FileStorageService.class);
		PromoteMediaTokenService tokenService = mock(PromoteMediaTokenService.class);
		LocalFlipThroughRenderer renderer = new LocalFlipThroughRenderer(props, executor, storage, tokenService);

		// 1 image: cover only = 2.5s -> rounds to 3 (min 1)
		// But spec says min 2 images required at render time; duration math is independent
		assertEquals(3, renderer.computeDurationSeconds(1));
		// 2 images: 2.5 + 2.0 - 0.4 = 4.1 -> 4
		assertEquals(4, renderer.computeDurationSeconds(2));
		// 3 images: 2.5 + 2*2.0 - 2*0.4 = 5.7 -> 6
		assertEquals(6, renderer.computeDurationSeconds(3));
		// 12 images: 2.5 + 11*2.0 - 11*0.4 = 2.5 + 22 - 4.4 = 20.1 -> 20
		assertEquals(20, renderer.computeDurationSeconds(12));
		// 0 images: 0
		assertEquals(0, renderer.computeDurationSeconds(0));
	}

	// --- FFmpeg command builder tests ---

	@Test
	void ffmpegCommandContainsRequiredElements() throws IOException {
		PromoteRenderProperties props = new PromoteRenderProperties();
		props.setFfmpegBin("ffmpeg");
		LocalRenderProcessExecutor executor = mock(LocalRenderProcessExecutor.class);
		FileStorageService storage = mock(FileStorageService.class);
		PromoteMediaTokenService tokenService = mock(PromoteMediaTokenService.class);
		LocalFlipThroughRenderer renderer = new LocalFlipThroughRenderer(props, executor, storage, tokenService);

		Path jobDir = tempDir.resolve("job");
		Files.createDirectories(jobDir);
		Path img1 = jobDir.resolve("cover.png");
		Path img2 = jobDir.resolve("page1.png");
		Path img3 = jobDir.resolve("page2.png");
		createTestPng(img1);
		createTestPng(img2);
		createTestPng(img3);
		Path output = jobDir.resolve("output.mp4");

		List<String> cmd = renderer.buildFfmpegCommand(jobDir, List.of(img1, img2, img3), output);

		assertTrue(cmd.contains("ffmpeg"));
		assertTrue(cmd.contains("-y"));
		assertTrue(cmd.contains("libx264"));
		assertTrue(cmd.contains("yuv420p"));
		assertTrue(cmd.contains("veryfast"));
		assertTrue(cmd.contains("+faststart"));
		assertTrue(cmd.contains("-an"));
		assertTrue(cmd.contains("-filter_complex"));

		String filterComplex = cmd.get(cmd.indexOf("-filter_complex") + 1);
		assertTrue(filterComplex.contains("1080"));
		assertTrue(filterComplex.contains("1920"));
		assertTrue(filterComplex.contains("boxblur"));
		assertTrue(filterComplex.contains("zoompan"));
		assertTrue(filterComplex.contains("xfade"));
		assertTrue(filterComplex.contains("slideleft"));
		assertTrue(filterComplex.contains("overlay"));
		// Required filter elements for correct duration and aspect ratio
		assertTrue(filterComplex.contains("split=2"), "filter must use split=2 to avoid double-consuming input pads");
		assertTrue(filterComplex.contains("d=1"), "zoompan must use d=1 with on-based zoom, not d=<frames>");
		assertTrue(filterComplex.contains("force_original_aspect_ratio=decrease"), "foreground must preserve aspect ratio");
		assertFalse(filterComplex.contains("s=1000x1840"), "must not force 1000x1840 output size in zoompan");
		assertTrue(filterComplex.contains("y='ih/2-(ih/zoom/2)'"), "zoompan y must use ih, not iw, to keep zoom centered");
	}

	@Test
	void ffmpegCommandFallsBackToConcatWithoutXfade() throws Exception {
		PromoteRenderProperties props = new PromoteRenderProperties();
		props.setFfmpegBin("ffmpeg");
		LocalRenderProcessExecutor executor = mock(LocalRenderProcessExecutor.class);
		FileStorageService storage = mock(FileStorageService.class);
		PromoteMediaTokenService tokenService = mock(PromoteMediaTokenService.class);
		LocalFlipThroughRenderer renderer = new LocalFlipThroughRenderer(props, executor, storage, tokenService);

		Path jobDir = tempDir.resolve("job-concat");
		Files.createDirectories(jobDir);
		Path img1 = jobDir.resolve("a.png");
		Path img2 = jobDir.resolve("b.png");
		createTestPng(img1);
		createTestPng(img2);
		Path output = jobDir.resolve("out.mp4");

		// Use reflection to call buildFfmpegCommandInternal with useXfade=false
		java.lang.reflect.Method method = LocalFlipThroughRenderer.class.getDeclaredMethod(
				"buildFfmpegCommandInternal", Path.class, List.class, Path.class, boolean.class);
		method.setAccessible(true);
		@SuppressWarnings("unchecked")
		List<String> cmd = (List<String>) method.invoke(renderer, jobDir, List.of(img1, img2), output, false);

		String filterComplex = cmd.get(cmd.indexOf("-filter_complex") + 1);
		assertTrue(filterComplex.contains("concat"));
		assertFalse(filterComplex.contains("xfade"));
	}

	// --- RenderResult backward compatibility ---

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

	// --- Integration test (guarded) ---

	@Test
	void integrationRenderProducesNonEmptyMp4() throws Exception {
		// Guard: skip if ffmpeg not available
		ProcessBuilder pb = new ProcessBuilder("ffmpeg", "-version");
		boolean ffmpegAvailable;
		try {
			Process p = pb.start();
			p.waitFor();
			ffmpegAvailable = (p.exitValue() == 0);
		}
		catch (Exception e) {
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
		LocalRenderProcessExecutor executor = new com.expnai.relay.features.promote.render.runtime.DefaultLocalRenderProcessExecutor();

		LocalFlipThroughRenderer renderer = new LocalFlipThroughRenderer(props, executor, storage, tokenService);
		org.springframework.test.util.ReflectionTestUtils.setField(renderer, "publicApiUrl", "https://api.example.com");

		// Create 3 tiny PNGs in storage
		Path coverFile = storageRoot.resolve("products/1/graphics/cover.png");
		Path page1File = storageRoot.resolve("products/1/graphics/p1.png");
		Path page2File = storageRoot.resolve("products/1/graphics/p2.png");
		Files.createDirectories(coverFile.getParent());
		createTestPng(coverFile);
		createTestPng(page1File);
		createTestPng(page2File);

		GroundedMedia media = new GroundedMedia(
				"Test Product", "test topic",
				"products/1/graphics/cover.png", "/api/products/1/brand/covers/0",
				"https://api.example.com/cover",
				List.of(
						new PageMedia(1L, "Page 1", "excerpt1", "products/1/graphics/p1.png", "/api/products/1/brand/pages/1", "https://api.example.com/p1"),
						new PageMedia(2L, "Page 2", "excerpt2", "products/1/graphics/p2.png", "/api/products/1/brand/pages/2", "https://api.example.com/p2")),
				"cover + 2 pages",
				"{\"summary\":\"cover + 2 pages\"}");

		LocalFlipThroughRenderer.FlipRenderOutput output = renderer.render(1L, 100L, media);

		assertNotNull(output);
		assertNotNull(output.videoUrl());
		assertTrue(output.videoUrl().startsWith("https://api.example.com/api/public/promote/videos/1/100/"));
		assertTrue(output.durationSeconds() > 0);

		// Verify MP4 was stored (FileStorageService.storeBytes writes to products/{id}/exports/)
		Path storedMp4 = storageRoot.resolve("products/1/exports/promo-100.mp4");
		assertTrue(Files.exists(storedMp4), "Stored MP4 should exist at " + storedMp4);
		assertTrue(Files.size(storedMp4) > 0, "Stored MP4 should be non-empty");

		// Verify MP4 duration is within ±1s of expected using ffprobe (guarded)
		int expectedDuration = renderer.computeDurationSeconds(3);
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
			assertTrue(Math.abs(actualDuration - expectedDuration) <= 1.0,
					"MP4 duration should be within ±1s of computed " + expectedDuration + "s but was " + actualDuration);
		}

		// Verify work dir cleaned up
		try (Stream<Path> remaining = Files.list(workRoot)) {
			assertEquals(0L, remaining.count(), "Temp job workdir should be cleaned up");
		}
	}

	private static void createTestPng(Path path) throws IOException {
		BufferedImage img = new BufferedImage(100, 100, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = img.createGraphics();
		g.setColor(Color.BLUE);
		g.fillRect(0, 0, 100, 100);
		g.dispose();
		ImageIO.write(img, "png", path.toFile());
	}
}
