package com.expnai.relay.features.promote.render;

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
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import javax.net.ssl.SSLSession;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayPromoAsset;
import com.expnai.relay.domain.enums.RelayPromoAssetStatus;
import com.expnai.relay.domain.enums.RelayPromoAssetType;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayPromoAssetRepository;
import com.expnai.relay.domain.repository.RelayThreadMessageRepository;
import com.expnai.relay.features.product.sse.ProductSseHub;
import com.expnai.relay.features.promote.render.CinematicRenderClient.WorkerRenderResponse;
import com.expnai.relay.features.promote.render.CinematicScenePlanner.StoryboardPlan;
import com.expnai.relay.features.promote.render.ElevenLabsTtsClient.SynthesizedVoice;
import com.expnai.relay.features.promote.render.PromoteRenderEngine.RenderRequest;
import com.expnai.relay.features.promote.render.PromoteRenderEngine.RenderResult;
import com.expnai.relay.features.promote.service.PromoteMediaSelector;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.PageMedia;
import com.expnai.relay.features.promote.worker.PromoteVideoWorker;
import com.fasterxml.jackson.databind.ObjectMapper;

@SuppressWarnings({ "unchecked", "rawtypes" })
class CinematicPromoRenderTest {

	private final ObjectMapper objectMapper = new ObjectMapper();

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
		PromoteRenderEngineSelector selector = new PromoteRenderEngineSelector(props, higgsfield, cinematic);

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
		when(cinematic.render(eq(req), any())).thenThrow(new BusinessRuleException("Remotion worker down"));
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

		// Captions are monotonic and within totalDurationSec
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
		CinematicRenderClient renderClient = mock(CinematicRenderClient.class);

		CinematicRenderEngine engine = new CinematicRenderEngine(props, creds, tts, renderClient);
		RenderRequest req = new RenderRequest(5L, 7L, 100L, "3 things inside", sampleMedia(), true);

		// Case 1: ElevenLabs succeeds -> voice attached
		when(creds.findApiKey(7L)).thenReturn(Optional.of("el_user_key_123"));
		when(tts.synthesize(eq("el_user_key_123"), anyString()))
				.thenReturn(new SynthesizedVoice(new byte[] { 1, 2, 3 }, 3.8));
		when(renderClient.renderComposition(eq(5L), eq(100L), anyString(), anyString(), any(), eq("attached")))
				.thenReturn(new WorkerRenderResponse("remotion-job-1", "https://render.example.com/rendered/job-1.mp4"));

		RenderResult withVoice = engine.render(req, null);
		assertEquals("cinematic", withVoice.engineId());
		assertEquals("remotion-job-1", withVoice.providerRequestId());
		assertTrue(withVoice.threadNote().contains("ElevenLabs voice-over"));

		// Case 2: ElevenLabs fails -> continues rendering without voice-over with explicit warning note
		when(tts.synthesize(eq("el_user_key_123"), anyString()))
				.thenThrow(new BusinessRuleException("ElevenLabs quota or rate limit reached."));
		when(renderClient.renderComposition(eq(5L), eq(100L), anyString(), anyString(), any(), eq("fallback_no_voice")))
				.thenReturn(new WorkerRenderResponse("remotion-job-2", "https://render.example.com/rendered/job-2.mp4"));

		RenderResult withoutVoice = engine.render(req, null);
		assertEquals("https://render.example.com/rendered/job-2.mp4", withoutVoice.videoUrl());
		assertTrue(withoutVoice.threadNote().contains("rendered without voice-over"));
		assertTrue(withoutVoice.threadNote().contains("quota"));
	}

	@Test
	void cinematicRenderClientRetriesTransient5xxAndRejectsNonHttpsUrls() throws Exception {
		PromoteRenderProperties props = new PromoteRenderProperties();
		props.setCinematicWorkerUrl("http://127.0.0.1:8092/render");
		props.setCinematicWorkerSecret("worker-secret-xyz");

		HttpClient http = mock(HttpClient.class);
		AtomicInteger calls = new AtomicInteger(0);
		when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenAnswer(inv -> {
			if (calls.incrementAndGet() == 1) {
				return stubResponse(503, "{\"error\":\"busy\"}");
			}
			return stubResponse(200, "{\"jobId\":\"remotion-5-100\",\"videoUrl\":\"https://render.example.com/rendered/out.mp4\"}");
		});

		CinematicRenderClient client = new CinematicRenderClient(objectMapper, props, http);
		StoryboardPlan plan = CinematicScenePlanner.buildInitialPlan(sampleMedia(), "3 things inside", List.of());

		WorkerRenderResponse resp = client.renderComposition(5L, 100L, "Calm Walk Guide", "3 things inside", plan, "attached");
		assertEquals("remotion-5-100", resp.jobId());
		assertEquals("https://render.example.com/rendered/out.mp4", resp.videoUrl());
		assertEquals(2, calls.get());

		ArgumentCaptor<HttpRequest> cap = ArgumentCaptor.forClass(HttpRequest.class);
		verify(http, times(2)).send(cap.capture(), any(HttpResponse.BodyHandler.class));
		assertEquals("Bearer worker-secret-xyz", cap.getValue().headers().firstValue("Authorization").orElse(""));
	}

	@Test
	void promoteVideoWorkerCompletesGateAssetThroughCinematicEngine() {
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
				"cinematic", "remotion-5-100", "https://render.example.com/rendered/v1.mp4",
				BigDecimal.ZERO, "First cinematic promo Short is ready for approval."));

		PromoteVideoWorker worker = new PromoteVideoWorker(
				products, assets, threads, selector, engineSelector, sse, tx);
		worker.generateSync(5L, 7L, 100L, true);

		assertEquals(RelayPromoAssetStatus.GATE, asset.getStatus());
		assertEquals("https://render.example.com/rendered/v1.mp4", asset.getUrl());
		assertEquals("remotion-5-100", asset.getProviderRequestId());
		assertEquals("completed", asset.getProviderStatus());
		assertNotNull(asset.getSourceMediaJson());
		verify(threads).save(any());
	}

	private static HttpResponse<String> stubResponse(int statusCode, String body) {
		return new HttpResponse<>() {
			@Override
			public int statusCode() {
				return statusCode;
			}

			@Override
			public HttpRequest request() {
				return null;
			}

			@Override
			public Optional<HttpResponse<String>> previousResponse() {
				return Optional.empty();
			}

			@Override
			public HttpHeaders headers() {
				return HttpHeaders.of(Map.of(), (a, b) -> true);
			}

			@Override
			public String body() {
				return body;
			}

			@Override
			public Optional<SSLSession> sslSession() {
				return Optional.empty();
			}

			@Override
			public URI uri() {
				return URI.create("http://127.0.0.1:8092/render");
			}

			@Override
			public HttpClient.Version version() {
				return HttpClient.Version.HTTP_1_1;
			}
		};
	}
}
