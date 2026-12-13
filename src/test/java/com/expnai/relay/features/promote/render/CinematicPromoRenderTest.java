package com.expnai.relay.features.promote.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayPromoAsset;
import com.expnai.relay.domain.enums.RelayPromoAssetStatus;
import com.expnai.relay.domain.enums.RelayPromoAssetType;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayPromoAssetRepository;
import com.expnai.relay.domain.repository.RelayThreadMessageRepository;
import com.expnai.relay.features.product.sse.ProductSseHub;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.promote.controller.RelayPromotePublicMediaController;
import com.expnai.relay.features.promote.render.CinematicRenderer.RenderOutput;
import com.expnai.relay.features.promote.render.GeminiVideoRenderEngine;
import com.expnai.relay.features.promote.render.CinematicScenePlanner.StoryboardPlan;
import com.expnai.relay.features.promote.render.ElevenLabsTtsClient.SynthesizedVoice;
import com.expnai.relay.features.promote.render.PromoteRenderEngine.RenderRequest;
import com.expnai.relay.features.promote.render.PromoteRenderEngine.RenderResult;
import com.expnai.relay.features.promote.render.runtime.LocalCinematicRenderer;
import com.expnai.relay.features.promote.render.runtime.LocalRenderProcessExecutor;
import com.expnai.relay.features.promote.render.runtime.LocalRenderProcessExecutor.ProcessResult;
import com.expnai.relay.features.promote.service.PromoteMediaSelector;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.PageMedia;
import com.expnai.relay.features.promote.service.PromoteMediaTokenService;
import com.expnai.relay.features.promote.worker.PromoteVideoWorker;
import com.fasterxml.jackson.databind.ObjectMapper;

@SuppressWarnings({ "unchecked", "rawtypes" })
class CinematicPromoRenderTest {

	private final ObjectMapper objectMapper = new ObjectMapper();

	@TempDir
	Path tempDir;

	private GroundedMedia sampleMedia() {
		return new GroundedMedia(
				"Calm Walk Guide",
				"Leash reactivity routines",
				"products/5/graphics/cover.png",
				"/api/products/5/brand/covers/0",
				"https://api.example.com/api/public/promote/media/signed-cover",
				List.of(
						new PageMedia(11L, "1. Set the distance", "Protect a calm buffer before reactions start.",
								"products/5/graphics/p1.png", "/api/products/5/brand/pages/11",
								"https://api.example.com/api/public/promote/media/signed-p1"),
						new PageMedia(12L, "2. Read the light", "Notice early tension cues in body posture.",
								null, null, null),
						new PageMedia(13L, "3. 14-day plan", "Build repeatable daily walks in two weeks.",
								"products/5/graphics/p3.png", "/api/products/5/brand/pages/13",
								"https://api.example.com/api/public/promote/media/signed-p3")),
				"cover + 3 pages",
				"{\"summary\":\"cover + 3 pages\"}");
	}

	@Test
	void engineSelectorHonorsPilotFullAndRollbackModesAndExplicitFallback() {
		PromoteRenderProperties props = new PromoteRenderProperties();
		HiggsfieldRenderEngine higgsfield = mock(HiggsfieldRenderEngine.class);
		CinematicRenderEngine cinematic = mock(CinematicRenderEngine.class);
		GeminiVideoRenderEngine geminiVideo = mock(GeminiVideoRenderEngine.class);
		FlipThroughRenderEngine flipThrough = mock(FlipThroughRenderEngine.class);
		PromoteRenderEngineSelector selector = new PromoteRenderEngineSelector(props, higgsfield, cinematic, geminiVideo, flipThrough);

		// Default: higgsfield (safe rollback)
		assertEquals(higgsfield, selector.selectFor(true));
		assertEquals(higgsfield, selector.selectFor(false));

		// Pilot mode: first video -> cinematic, remaining 9 -> higgsfield
		props.setRenderEngine("cinematic_pilot");
		assertEquals(cinematic, selector.selectFor(true));
		assertEquals(higgsfield, selector.selectFor(false));

		// Full cinematic mode: all videos -> cinematic
		props.setRenderEngine("cinematic");
		assertEquals(cinematic, selector.selectFor(true));
		assertEquals(cinematic, selector.selectFor(false));

		// No silent downgrade when fallbackToHiggsfield=false
		RenderRequest req = new RenderRequest(5L, 7L, 100L, "3 things inside", sampleMedia(), true);
		when(cinematic.render(eq(req), any())).thenThrow(new BusinessRuleException("Local ffmpeg failed"));
		props.setFallbackToHiggsfield(false);
		assertThrows(BusinessRuleException.class, () -> selector.execute(req, null));

		// Explicit fallback when fallbackToHiggsfield=true
		props.setFallbackToHiggsfield(true);
		when(higgsfield.render(eq(req), any())).thenReturn(new RenderResult(
				"higgsfield", "req_hf_1", "https://cdn.higgsfield.ai/v1.mp4", new BigDecimal("0.76"), "First ready."));
		RenderResult fallback = selector.execute(req, null);
		assertEquals("higgsfield", fallback.engineId());
		assertTrue(fallback.threadNote().contains("Higgsfield fallback"));
	}

	@Test
	void scenePlannerBuildsFiveBeatArcWithStockBrollAndContiguousCaptions() {
		StoryboardPlan plan = CinematicScenePlanner.buildInitialPlan(
				sampleMedia(), "3 things inside", List.of("https://stock.example.com/dog-walk.mp4"));

		assertEquals(5, plan.scenes().size());
		assertEquals(List.of("hook", "pain", "proof", "payoff", "cta"),
				plan.scenes().stream().map(CinematicScenePlanner.PromoScene::beat).toList());
		assertEquals("stock_broll", plan.scenes().get(1).visualKind());
		assertEquals("https://stock.example.com/dog-walk.mp4", plan.scenes().get(1).visualUrl());
		assertTrue(plan.totalDurationSec() >= 15.0 && plan.totalDurationSec() <= 25.0);
		assertFalse(plan.captions().isEmpty());

		double prevEnd = 0.0;
		for (CinematicScenePlanner.CaptionCue cue : plan.captions()) {
			assertTrue(cue.startSec() >= prevEnd - 0.01);
			assertTrue(cue.endSec() > cue.startSec());
			assertTrue(cue.endSec() <= plan.totalDurationSec() + 0.01);
			prevEnd = cue.endSec();
		}
	}

	@Test
	void cinematicEngineAttachesVoiceOverAndContinuesWithoutVoiceOnElevenLabsFailure() {
		PromoteRenderProperties props = new PromoteRenderProperties();
		RelayElevenLabsCredentialService creds = mock(RelayElevenLabsCredentialService.class);
		ElevenLabsTtsClient tts = mock(ElevenLabsTtsClient.class);
		CinematicRenderer localRenderer = mock(CinematicRenderer.class);

		CinematicRenderEngine engine = new CinematicRenderEngine(props, creds, tts, localRenderer);
		RenderRequest req = new RenderRequest(5L, 7L, 100L, "3 things inside", sampleMedia(), true);

		// Case 1: ElevenLabs succeeds -> voice attached
		when(creds.findApiKey(7L)).thenReturn(Optional.of("el_user_key_123"));
		when(tts.synthesize(eq("el_user_key_123"), anyString()))
				.thenReturn(new SynthesizedVoice(new byte[] { 1, 2, 3 }, 3.8));
		when(localRenderer.renderComposition(eq(5L), eq(100L), anyString(), anyString(), any(), eq("attached")))
				.thenReturn(new RenderOutput("local-job-1", "https://api.example.com/api/public/promote/videos/5/100/sig1"));

		RenderResult withVoice = engine.render(req, null);
		assertEquals("cinematic", withVoice.engineId());
		assertEquals("local-job-1", withVoice.providerRequestId());
		assertTrue(withVoice.threadNote().contains("ElevenLabs voice-over"));

		// Case 2: ElevenLabs fails -> continues rendering without voice-over with explicit warning note
		when(tts.synthesize(eq("el_user_key_123"), anyString()))
				.thenThrow(new BusinessRuleException("ElevenLabs quota or rate limit reached."));
		when(localRenderer.renderComposition(eq(5L), eq(100L), anyString(), anyString(), any(), eq("fallback_no_voice")))
				.thenReturn(new RenderOutput("local-job-2", "https://api.example.com/api/public/promote/videos/5/100/sig2"));

		RenderResult withoutVoice = engine.render(req, null);
		assertEquals("https://api.example.com/api/public/promote/videos/5/100/sig2", withoutVoice.videoUrl());
		assertTrue(withoutVoice.threadNote().contains("rendered without voice-over"));
		assertTrue(withoutVoice.threadNote().contains("quota"));
	}

	@Test
	void localRendererStagesRetriesStoresMp4CleansWorkDirAndStreamsViaSignedEndpoint() throws Exception {
		Path workRoot = tempDir.resolve("work");
		Path storageRoot = tempDir.resolve("storage");
		PromoteRenderProperties props = new PromoteRenderProperties();
		props.setCinematicWorkDir(workRoot.toString());
		props.setCinematicMaxAttempts(2);
		props.setCinematicMaxConcurrency(1);

		FileStorageService storage = new FileStorageService(storageRoot.toString());
		PromoteMediaTokenService tokenService = new PromoteMediaTokenService(objectMapper, "test-secret-12345");
		byte[] fakeMp4 = new byte[] { 0x00, 0x00, 0x00, 0x18, 'f', 't', 'y', 'p', 'm', 'p', '4', '2' };

		AtomicInteger attempts = new AtomicInteger(0);
		LocalRenderProcessExecutor executor = (cmd, workDir, timeout) -> {
			assertTrue(Files.exists(workDir.resolve("storyboard.json")));
			assertTrue(Files.exists(workDir.resolve("frames.txt")));
			assertTrue(Files.exists(workDir.resolve("scene-0.png")));
			assertTrue(cmd.contains("-profile:v") && cmd.contains("main"));
			assertTrue(cmd.contains("-level") && cmd.contains("4.0"));
			assertTrue(cmd.contains("-pix_fmt") && cmd.contains("yuv420p"));
			assertTrue(cmd.contains("-movflags") && cmd.contains("+faststart"));
			assertTrue(cmd.stream().anyMatch(arg -> arg.contains("fps=30,format=yuv420p")));
			if (attempts.incrementAndGet() == 1) {
				return new ProcessResult(1, "transient ffmpeg error");
			}
			try {
				Files.write(workDir.resolve("output.mp4"), fakeMp4);
			}
			catch (Exception ex) {
				throw new RuntimeException(ex);
			}
			return new ProcessResult(0, "");
		};

		LocalCinematicRenderer renderer = new LocalCinematicRenderer(
				objectMapper, props, executor, storage, tokenService);
		ReflectionTestUtils.setField(renderer, "publicApiUrl", "https://api.example.com");

		StoryboardPlan plan = CinematicScenePlanner.buildInitialPlan(sampleMedia(), "3 things inside", List.of());
		RenderOutput out = renderer.renderComposition(5L, 100L, "Calm Walk Guide", "3 things inside", plan, "skipped_missing_key");

		assertEquals(2, attempts.get());
		assertTrue(out.jobId().startsWith("local-5-100-"));
		assertTrue(out.videoUrl().startsWith("https://api.example.com/api/public/promote/videos/5/100/"));

		// Temp job directory must be cleaned up after render
		try (Stream<Path> remaining = Files.list(workRoot)) {
			assertEquals(0L, remaining.count(), "Temp job workdir should be cleaned up");
		}

		// Public video endpoint streams full MP4 (200) and byte ranges (206) via real Spring MVC converters
		String sig = out.videoUrl().substring(out.videoUrl().lastIndexOf('/') + 1);
		RelayPromotePublicMediaController controller = new RelayPromotePublicMediaController(
				tokenService, mock(RelayBrandRepository.class), storage, objectMapper);
		MockMvc mockMvc = MockMvcBuilders.standaloneSetup(controller).build();

		mockMvc.perform(MockMvcRequestBuilders.get("/api/public/promote/videos/5/100/" + sig))
				.andExpect(MockMvcResultMatchers.status().isOk())
				.andExpect(MockMvcResultMatchers.header().string(HttpHeaders.ACCEPT_RANGES, "bytes"))
				.andExpect(MockMvcResultMatchers.header().string(HttpHeaders.CONTENT_TYPE, "video/mp4"))
				.andExpect(MockMvcResultMatchers.content().bytes(fakeMp4));

		mockMvc.perform(MockMvcRequestBuilders.get("/api/public/promote/videos/5/100/" + sig)
						.header(HttpHeaders.RANGE, "bytes=0-5"))
				.andExpect(MockMvcResultMatchers.status().isPartialContent())
				.andExpect(MockMvcResultMatchers.header().string(HttpHeaders.ACCEPT_RANGES, "bytes"))
				.andExpect(MockMvcResultMatchers.header().string(HttpHeaders.CONTENT_TYPE, "video/mp4"))
				.andExpect(MockMvcResultMatchers.header().string(HttpHeaders.CONTENT_RANGE, "bytes 0-5/" + fakeMp4.length))
				.andExpect(MockMvcResultMatchers.content().bytes(Arrays.copyOfRange(fakeMp4, 0, 6)));

		mockMvc.perform(MockMvcRequestBuilders.head("/api/public/promote/videos/5/100/" + sig))
				.andExpect(MockMvcResultMatchers.status().isOk())
				.andExpect(MockMvcResultMatchers.header().string(HttpHeaders.ACCEPT_RANGES, "bytes"))
				.andExpect(MockMvcResultMatchers.header().string(HttpHeaders.CONTENT_TYPE, "video/mp4"));

		mockMvc.perform(MockMvcRequestBuilders.get("/api/public/promote/videos/5/100/" + sig)
						.header(HttpHeaders.RANGE, "bytes=999-1000"))
				.andExpect(MockMvcResultMatchers.status().isRequestedRangeNotSatisfiable());

		mockMvc.perform(MockMvcRequestBuilders.get("/api/public/promote/videos/5/100/tampered"))
				.andExpect(MockMvcResultMatchers.status().isUnauthorized());
	}

	@Test
	void localRendererCleansUpWorkDirOnTimeoutOrFailure() throws Exception {
		Path workRoot = tempDir.resolve("work-fail");
		PromoteRenderProperties props = new PromoteRenderProperties();
		props.setCinematicWorkDir(workRoot.toString());
		props.setCinematicMaxAttempts(1);

		FileStorageService storage = new FileStorageService(tempDir.resolve("storage-fail").toString());
		PromoteMediaTokenService tokenService = new PromoteMediaTokenService(objectMapper, "test-secret-12345");
		LocalRenderProcessExecutor failingExecutor = (cmd, workDir, timeout) -> {
			throw new BusinessRuleException("Local cinematic render timed out after 180s.");
		};

		LocalCinematicRenderer renderer = new LocalCinematicRenderer(
				objectMapper, props, failingExecutor, storage, tokenService);
		ReflectionTestUtils.setField(renderer, "publicApiUrl", "https://api.example.com");

		StoryboardPlan plan = CinematicScenePlanner.buildInitialPlan(sampleMedia(), "3 things inside", List.of());
		BusinessRuleException ex = assertThrows(BusinessRuleException.class,
				() -> renderer.renderComposition(5L, 101L, "Calm Walk Guide", "3 things inside", plan, "skipped_missing_key"));
		assertTrue(ex.getMessage().contains("timed out"));

		try (Stream<Path> remaining = Files.list(workRoot)) {
			assertEquals(0L, remaining.count(), "Temp job workdir should be cleaned up on failure");
		}
	}

	@Test
	void promoteVideoWorkerCompletesGateAssetThroughLocalCinematicEngine() {
		RelayProductRepository products = mock(RelayProductRepository.class);
		RelayPromoAssetRepository assets = mock(RelayPromoAssetRepository.class);
		RelayThreadMessageRepository threads = mock(RelayThreadMessageRepository.class);
		PromoteMediaSelector selector = mock(PromoteMediaSelector.class);
		PromoteRenderEngineSelector engineSelector = mock(PromoteRenderEngineSelector.class);
		ProductSseHub sse = mock(ProductSseHub.class);

		TransactionTemplate tx = mock(TransactionTemplate.class);
		when(tx.execute(any())).thenAnswer(inv -> ((TransactionCallback) inv.getArgument(0)).doInTransaction(null));
		doAnswer(inv -> {
			((Consumer<TransactionStatus>) inv.getArgument(0)).accept(null);
			return null;
		}).when(tx).executeWithoutResult(any());

		RelayProduct product = mock(RelayProduct.class);
		when(product.getId()).thenReturn(5L);
		when(products.findById(5L)).thenReturn(Optional.of(product));

		RelayPromoAsset asset = new RelayPromoAsset();
		asset.setId(100L);
		asset.setProduct(product);
		asset.setAssetType(RelayPromoAssetType.VIDEO);
		asset.setStatus(RelayPromoAssetStatus.RUNNING);
		asset.setTitle("3 things inside");
		when(assets.findById(100L)).thenReturn(Optional.of(asset));
		when(assets.save(any())).thenAnswer(inv -> inv.getArgument(0));
		when(selector.selectForProduct(5L)).thenReturn(sampleMedia());
		when(engineSelector.execute(any(), any())).thenReturn(new RenderResult(
				"cinematic", "local-5-100", "https://api.example.com/api/public/promote/videos/5/100/sig",
				BigDecimal.ZERO, "First cinematic promo Short is ready for approval."));

		PromoteVideoWorker worker = new PromoteVideoWorker(
				products, assets, threads, selector, engineSelector, sse, tx);
		worker.generateSync(5L, 7L, 100L, true);

		assertEquals(RelayPromoAssetStatus.GATE, asset.getStatus());
		assertEquals("https://api.example.com/api/public/promote/videos/5/100/sig", asset.getUrl());
		assertEquals("local-5-100", asset.getProviderRequestId());
		assertEquals("completed", asset.getProviderStatus());
		assertNotNull(asset.getSourceMediaJson());
		verify(threads).save(any());
	}
}
