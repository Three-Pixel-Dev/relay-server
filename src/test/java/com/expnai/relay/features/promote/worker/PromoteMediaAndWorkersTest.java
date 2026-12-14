package com.expnai.relay.features.promote.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayPromoAsset;
import com.expnai.relay.domain.entity.RelaySection;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelayPromoAssetStatus;
import com.expnai.relay.domain.enums.RelayPromoAssetType;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayPromoAssetRepository;
import com.expnai.relay.domain.repository.RelaySectionRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayThreadMessageRepository;
import com.expnai.relay.features.product.sse.ProductSseHub;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.promote.higgsfield.HiggsfieldClient;
import com.expnai.relay.features.promote.higgsfield.HiggsfieldClient.StatusResult;
import com.expnai.relay.features.promote.render.FlipThroughRenderEngine;
import com.expnai.relay.features.promote.render.PromoteRenderEngine.RenderRequest;
import com.expnai.relay.features.promote.render.PromoteRenderEngine.RenderResult;
import com.expnai.relay.features.promote.render.PromoteRenderEngineSelector;
import com.expnai.relay.features.promote.service.PromoteMediaSelector;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia;
import com.expnai.relay.features.promote.service.PromoteMediaTokenService;
import com.expnai.relay.features.reach.ReachPublishClient;
import com.expnai.relay.features.reach.ReachTokenStore;
import com.expnai.relay.features.reach.ReachTokenStore.Tokens;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

@SuppressWarnings({ "unchecked", "rawtypes" })
class PromoteMediaAndWorkersTest {

	private final ObjectMapper objectMapper = new ObjectMapper();

	@TempDir
	Path tempDir;

	@Test
	void mediaSelectorSelectsCoverAndThreeRepresentativePagesAndFailsWhenMissing() throws Exception {
		RelayProductRepository products = mock(RelayProductRepository.class);
		RelayBrandRepository brands = mock(RelayBrandRepository.class);
		RelaySectionRepository sections = mock(RelaySectionRepository.class);
		FileStorageService storage = mock(FileStorageService.class);

		PromoteMediaTokenService tokenService = new PromoteMediaTokenService(objectMapper, "test-secret");
		PromoteMediaSelector selector = new PromoteMediaSelector(
				products, brands, sections, storage, tokenService, objectMapper);
		ReflectionTestUtils.setField(selector, "publicApiUrl", "https://api.example.com");

		RelayProduct product = mock(RelayProduct.class);
		when(product.getId()).thenReturn(5L);
		when(product.getName()).thenReturn("Calm Walk Guide");
		when(product.getInput()).thenReturn("Leash reactivity routines");
		when(products.findById(5L)).thenReturn(Optional.of(product));

		// Missing cover -> explicit failure
		when(brands.findByProductId(5L)).thenReturn(Optional.empty());
		assertThrows(BusinessRuleException.class, () -> selector.selectForProduct(5L));

		// Valid cover + 5 sections -> picks cover + 3 representative pages
		Path coverFile = tempDir.resolve("cover.png");
		Files.write(coverFile, new byte[] { 1, 2, 3, 4 });
		RelayBrand brand = new RelayBrand();
		brand.setTitle("Calm Walk Guide");
		brand.setCoverVariant(0);
		brand.setCoverImageKeysJson("[\"products/5/graphics/cover.png\"]");
		when(brands.findByProductId(5L)).thenReturn(Optional.of(brand));
		when(storage.resolvePath("products/5/graphics/cover.png")).thenReturn(coverFile);

		List<RelaySection> allSections = new ArrayList<>();
		for (int i = 1; i <= 5; i++) {
			RelaySection s = new RelaySection();
			s.setId((long) i);
			s.setTitle("Section " + i);
			s.setText("Practical steps for section " + i + " to help owners stay calm.");
			allSections.add(s);
		}
		when(sections.findByProductIdOrderBySortOrderAscIdAsc(5L)).thenReturn(allSections);

		GroundedMedia media = selector.selectForProduct(5L);
		assertEquals("cover + 3 pages", media.summary());
		assertEquals(3, media.pages().size());
		assertEquals("Section 1", media.pages().get(0).title());
		assertEquals("Section 3", media.pages().get(1).title());
		assertEquals("Section 5", media.pages().get(2).title());
		assertTrue(media.coverPublicUrl().startsWith("https://api.example.com/api/public/promote/media/"));
		assertEquals("/api/products/5/brand/covers/0", media.ownerCoverPath());
		assertTrue(media.sourceMediaJson().contains("cover + 3 pages"));

		String prompt = PromoteMediaSelector.buildGroundedPrompt(media, "3 things inside");
		assertTrue(prompt.contains("9:16"));
		assertTrue(prompt.contains("20 seconds"));
		assertTrue(prompt.contains("no watermarks"));
		assertTrue(prompt.contains("Section 1"));
		assertTrue(prompt.contains("Section 5"));
	}

	@Test
	void higgsfieldClientMapsTerminalFailuresAndValidatesHttpsUrls() {
		assertTrue(HiggsfieldClient.isPlayableHttpsUrl("https://cdn.higgsfield.ai/video.mp4"));
		assertFalse(HiggsfieldClient.isPlayableHttpsUrl("http://cdn.higgsfield.ai/video.mp4"));
		assertFalse(HiggsfieldClient.isPlayableHttpsUrl("higgsfield:req_123"));

		assertTrue(HiggsfieldClient.mapTerminalFailure(new StatusResult("nsfw", null, null))
				.toLowerCase().contains("nsfw"));
		assertTrue(HiggsfieldClient.mapTerminalFailure(new StatusResult("canceled", null, null))
				.toLowerCase().contains("canceled"));
		assertTrue(HiggsfieldClient.mapTerminalFailure(new StatusResult("timeout", null, null))
				.toLowerCase().contains("timed out"));
		assertTrue(HiggsfieldClient.mapTerminalFailure(new StatusResult("completed", "http://bad.example/v.mp4", null))
				.toLowerCase().contains("https"));
	}

	@Test
	void scheduleWorkerPreservesPartialSuccessAndRetriesOnlyFailedPlatformWithoutDuplicates() throws Exception {
		RelayPromoAssetRepository promoAssets = mock(RelayPromoAssetRepository.class);
		RelayServiceConnectionRepository connections = mock(RelayServiceConnectionRepository.class);
		ReachTokenStore tokenStore = mock(ReachTokenStore.class);
		ReachPublishClient publishClient = mock(ReachPublishClient.class);
		TransactionTemplate tx = syncTx();

		PromoteScheduleWorker worker = new PromoteScheduleWorker(
				promoAssets, connections, tokenStore, publishClient, objectMapper, tx);

		RelayUser user = mock(RelayUser.class);
		when(user.getId()).thenReturn(7L);
		RelayProduct product = mock(RelayProduct.class);
		when(product.getUser()).thenReturn(user);

		RelayPromoAsset asset = new RelayPromoAsset();
		asset.setId(99L);
		asset.setProduct(product);
		asset.setAssetType(RelayPromoAssetType.VIDEO);
		asset.setStatus(RelayPromoAssetStatus.SCHEDULED);
		asset.setScheduledFor(Instant.now().minusSeconds(60));
		asset.setTitle("3 things inside");
		asset.setUrl("https://cdn.example.com/short1.mp4");

		when(promoAssets.findById(99L)).thenReturn(Optional.of(asset));
		when(promoAssets.save(any())).thenAnswer(inv -> inv.getArgument(0));

		RelayServiceConnection ytConn = mock(RelayServiceConnection.class);
		RelayServiceConnection ttConn = mock(RelayServiceConnection.class);
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "youtube", RelayServiceStatus.CONNECTED)).thenReturn(Optional.of(ytConn));
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "tiktok", RelayServiceStatus.CONNECTED)).thenReturn(Optional.of(ttConn));
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "instagram", RelayServiceStatus.CONNECTED)).thenReturn(Optional.empty());

		Tokens ytTokens = mock(Tokens.class);
		Tokens ttTokens = mock(Tokens.class);
		when(tokenStore.require(ytConn)).thenReturn(ytTokens);
		when(tokenStore.require(ttConn)).thenReturn(ttTokens);

		// Tick 1: YouTube succeeds, TikTok fails
		when(publishClient.publishYouTube(eq(ytTokens), eq("3 things inside"), anyString(), eq("https://cdn.example.com/short1.mp4")))
				.thenReturn("yt_video_1");
		when(publishClient.publishTikTok(eq(ttTokens), eq("3 things inside"), eq("https://cdn.example.com/short1.mp4")))
				.thenThrow(new RuntimeException("TikTok rate limit"));

		worker.postAsset(99L);

		// Partial failure: postedAt stays null so failed platform retries later; results preserve both
		assertNull(asset.getPostedAt());
		assertTrue(asset.getPostResultsJson().contains("yt_video_1"));
		assertTrue(asset.getPostResultsJson().contains("err:TikTok rate limit"));

		// Verify UTM caption was passed to YouTube
		ArgumentCaptor<String> captionCap = ArgumentCaptor.forClass(String.class);
		verify(publishClient).publishYouTube(eq(ytTokens), eq("3 things inside"), captionCap.capture(), anyString());
		assertTrue(captionCap.getValue().contains("utm_source=relay&utm_medium=promote&utm_campaign=schedule"));

		// Tick 2: TikTok succeeds on retry; YouTube MUST NOT be called a second time
		when(publishClient.publishTikTok(eq(ttTokens), eq("3 things inside"), eq("https://cdn.example.com/short1.mp4")))
				.thenReturn("tt_video_2");

		worker.postAsset(99L);

		verify(publishClient, times(1)).publishYouTube(any(), anyString(), anyString(), anyString());
		verify(publishClient, times(2)).publishTikTok(any(), anyString(), anyString());
		assertNotNull(asset.getPostedAt());
		assertTrue(asset.getPostResultsJson().contains("yt_video_1"));
		assertTrue(asset.getPostResultsJson().contains("tt_video_2"));
	}

	@Test
	void scheduleWorkerNeverPostsUnscheduledAsset() {
		RelayPromoAssetRepository promoAssets = mock(RelayPromoAssetRepository.class);
		PromoteScheduleWorker worker = new PromoteScheduleWorker(
				promoAssets, mock(RelayServiceConnectionRepository.class),
				mock(ReachTokenStore.class), mock(ReachPublishClient.class), objectMapper, syncTx());

		RelayPromoAsset unscheduled = new RelayPromoAsset();
		unscheduled.setId(101L);
		unscheduled.setStatus(RelayPromoAssetStatus.DONE);
		unscheduled.setScheduledFor(null);
		unscheduled.setUrl("https://cdn.example.com/v1.mp4");
		when(promoAssets.findById(101L)).thenReturn(Optional.of(unscheduled));

		worker.postAsset(101L);
		verify(promoAssets, never()).save(any());
	}

	@Test
	void pinWorkerGeneratesFortyGroundedPinsAndIsIdempotent() {
		RelayProductRepository products = mock(RelayProductRepository.class);
		RelayBrandRepository brands = mock(RelayBrandRepository.class);
		RelaySectionRepository sections = mock(RelaySectionRepository.class);
		RelayPromoAssetRepository promoAssets = mock(RelayPromoAssetRepository.class);
		RelayThreadMessageRepository threads = mock(RelayThreadMessageRepository.class);
		FileStorageService storage = new FileStorageService(tempDir.toString());
		ProductSseHub sseHub = mock(ProductSseHub.class);

		PromotePinWorker worker = new PromotePinWorker(
				products, brands, sections, promoAssets, threads, storage, sseHub, syncTx());

		RelayProduct product = mock(RelayProduct.class);
		when(product.getId()).thenReturn(5L);
		when(product.getName()).thenReturn("Calm Walk Guide");
		when(products.findById(5L)).thenReturn(Optional.of(product));
		when(brands.findByProductId(5L)).thenReturn(Optional.empty());

		RelaySection s1 = new RelaySection();
		s1.setTitle("1. Set the distance");
		s1.setText("Give your dog enough space to stay below threshold during walks.");
		when(sections.findByProductIdOrderBySortOrderAscIdAsc(5L)).thenReturn(List.of(s1));

		List<RelayPromoAsset> savedPins = new ArrayList<>();
		AtomicLong idGen = new AtomicLong(1);
		when(promoAssets.findByProductIdAndAssetTypeOrderByIdAsc(5L, RelayPromoAssetType.IMAGE))
				.thenAnswer(inv -> List.copyOf(savedPins));
		when(promoAssets.save(any())).thenAnswer(inv -> {
			RelayPromoAsset a = inv.getArgument(0);
			if (a.getId() == null) {
				a.setId(idGen.getAndIncrement());
			}
			if (a.isEnable() && !savedPins.contains(a)) {
				savedPins.add(a);
			}
			if (!a.isEnable()) {
				savedPins.remove(a);
			}
			return a;
		});
		when(promoAssets.saveAndFlush(any())).thenAnswer(inv -> {
			RelayPromoAsset a = inv.getArgument(0);
			if (a.getId() == null) {
				a.setId(idGen.getAndIncrement());
			}
			if (a.isEnable() && !savedPins.contains(a)) {
				savedPins.add(a);
			}
			return a;
		});

		// First reservation wins and inserts RUNNING marker; second concurrent reservation is rejected
		assertTrue(worker.reserveGenerationSlot(product));
		assertFalse(worker.reserveGenerationSlot(product));
		assertEquals(1, savedPins.size());
		assertEquals(RelayPromoAssetStatus.RUNNING, savedPins.get(0).getStatus());

		int created = worker.generatePinsSync(5L, 7L);
		assertEquals(PromotePinWorker.TARGET_PIN_COUNT, created);
		assertEquals(40, savedPins.size());
		assertTrue(savedPins.stream().allMatch(p -> p.getAssetType() == RelayPromoAssetType.IMAGE));
		assertTrue(savedPins.stream().allMatch(p -> p.getStatus() == RelayPromoAssetStatus.DONE));
		assertTrue(savedPins.stream().allMatch(p -> p.getUrl() != null && Files.exists(storage.resolvePath(p.getUrl()))));
		assertTrue(savedPins.stream().allMatch(p -> p.getCaption() != null && p.getCaption().contains("utm_medium=pinterest")));

		// Second call and reservation are idempotent
		assertFalse(worker.reserveGenerationSlot(product));
		int secondRun = worker.generatePinsSync(5L, 7L);
		assertEquals(0, secondRun);
		assertEquals(40, savedPins.size());
	}

	@Test
	void videoWorkerComputesVariantIndexFromAssetOrderUses24PagePoolAndRecordsCoverVariant() throws Exception {
		RelayProductRepository products = mock(RelayProductRepository.class);
		RelayPromoAssetRepository promoAssets = mock(RelayPromoAssetRepository.class);
		RelayThreadMessageRepository threads = mock(RelayThreadMessageRepository.class);
		PromoteMediaSelector mediaSelector = mock(PromoteMediaSelector.class);
		PromoteRenderEngineSelector engineSelector = mock(PromoteRenderEngineSelector.class);
		ProductSseHub sseHub = mock(ProductSseHub.class);

		RelayProduct product = mock(RelayProduct.class);
		when(product.getId()).thenReturn(5L);
		when(products.findById(5L)).thenReturn(Optional.of(product));

		List<RelayPromoAsset> videoAssets = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			RelayPromoAsset a = new RelayPromoAsset();
			a.setId(100L + i * 10L);
			a.setProduct(product);
			a.setAssetType(RelayPromoAssetType.VIDEO);
			a.setStatus(RelayPromoAssetStatus.RUNNING);
			a.setTitle("Short " + i);
			videoAssets.add(a);
			when(promoAssets.findById(a.getId())).thenReturn(Optional.of(a));
		}
		when(promoAssets.findByProductIdAndAssetTypeOrderByIdAsc(5L, RelayPromoAssetType.VIDEO))
				.thenReturn(videoAssets);
		when(promoAssets.save(any())).thenAnswer(inv -> inv.getArgument(0));

		when(engineSelector.engineIdFor(true)).thenReturn(FlipThroughRenderEngine.ENGINE_ID);
		when(engineSelector.engineIdFor(false)).thenReturn(FlipThroughRenderEngine.ENGINE_ID);

		GroundedMedia media = new GroundedMedia(
				"Calm Walk Guide", "dogs",
				"products/5/graphics/cover1.png", "/api/products/5/brand/covers/1",
				"https://api.example.com/cover1",
				List.of(),
				"cover + 24 pages",
				"{\"summary\":\"cover + 24 pages\",\"coverVariant\":1}");
		when(mediaSelector.selectForProduct(5L, PromoteVideoWorker.FLIP_POOL_INTERIOR_PAGES)).thenReturn(media);

		List<RenderRequest> captured = new ArrayList<>();
		when(engineSelector.execute(any(), any())).thenAnswer(inv -> {
			RenderRequest req = inv.getArgument(0);
			captured.add(req);
			int usedCover = (1 + req.variantIndex()) % 3;
			return new RenderResult(
					FlipThroughRenderEngine.ENGINE_ID,
					"flip-5-" + req.assetId(),
					"https://api.example.com/api/public/promote/videos/5/" + req.assetId() + "/sig",
					java.math.BigDecimal.ZERO,
					"Promo Short ready.",
					19,
					usedCover);
		});

		PromoteVideoWorker worker = new PromoteVideoWorker(
				products, promoAssets, threads, mediaSelector, engineSelector, sseHub, syncTx());

		// First asset (id 100) -> variantIndex 0, coverVariant 1
		worker.generateSync(5L, 7L, 100L, true);
		// Fifth asset (id 140) -> variantIndex 4, coverVariant (1 + 4) % 3 = 2
		worker.generateSync(5L, 7L, 140L, false);

		verify(mediaSelector, times(2)).selectForProduct(5L, 24);
		assertEquals(2, captured.size());
		assertEquals(0, captured.get(0).variantIndex(), "First asset must get variantIndex 0");
		assertEquals(4, captured.get(1).variantIndex(), "Fifth asset must get variantIndex 4");

		JsonNode firstJson = objectMapper.readTree(videoAssets.get(0).getSourceMediaJson());
		assertEquals(1, firstJson.get("coverVariant").asInt());
		JsonNode fifthJson = objectMapper.readTree(videoAssets.get(4).getSourceMediaJson());
		assertEquals(2, fifthJson.get("coverVariant").asInt());
	}

	private static TransactionTemplate syncTx() {
		TransactionTemplate tx = mock(TransactionTemplate.class);
		when(tx.execute(any())).thenAnswer(inv -> ((TransactionCallback) inv.getArgument(0)).doInTransaction(null));
		doAnswer(inv -> {
			((Consumer<TransactionStatus>) inv.getArgument(0)).accept(null);
			return null;
		}).when(tx).executeWithoutResult(any());
		return tx;
	}
}
