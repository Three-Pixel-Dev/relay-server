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
import java.util.Map;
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
import com.expnai.relay.domain.entity.RelayListing;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayProductFile;
import com.expnai.relay.domain.entity.RelayPromoAsset;
import com.expnai.relay.domain.entity.RelaySection;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayThreadMessage;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.enums.RelayPromoAssetStatus;
import com.expnai.relay.domain.enums.RelayPromoAssetType;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayListingRepository;
import com.expnai.relay.domain.repository.RelayProductFileRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayPromoAssetRepository;
import com.expnai.relay.domain.repository.RelaySectionRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayThreadMessageRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.ai.BrandingLlmService.BrandPalette;
import com.expnai.relay.features.product.sse.ProductSseHub;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.promote.higgsfield.HiggsfieldClient;
import com.expnai.relay.features.promote.higgsfield.HiggsfieldClient.StatusResult;
import com.expnai.relay.features.promote.render.FlipThroughRenderEngine;
import com.expnai.relay.features.promote.render.PromoteRenderEngine.RenderRequest;
import com.expnai.relay.features.promote.render.PromoteRenderEngine.RenderResult;
import com.expnai.relay.features.promote.render.PromoteRenderEngineSelector;
import com.expnai.relay.features.promote.service.PromoCaptionBuilder;
import com.expnai.relay.features.promote.service.PromoPostResults;
import com.expnai.relay.features.promote.service.PromoPostResults.PlatformPostResult;
import com.expnai.relay.features.promote.service.PromoPromiseResolver;
import com.expnai.relay.features.promote.service.PromoteMediaSelector;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia;
import com.expnai.relay.features.promote.service.PromoteMediaTokenService;
import com.expnai.relay.features.reach.ReachAuthException;
import com.expnai.relay.features.reach.ReachPublishClient;
import com.expnai.relay.features.reach.ReachPublishClient.ReachPublishResult;
import com.expnai.relay.features.reach.ReachTokenStore;
import com.expnai.relay.features.subscription.service.SubscriptionAccessService;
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
	void scheduleWorkerUpgradesOldAutoTitleAndCaptionAndPreservesUserEdited() {
		RelayPromoAssetRepository promoAssets = mock(RelayPromoAssetRepository.class);
		RelayServiceConnectionRepository connections = mock(RelayServiceConnectionRepository.class);
		RelayBrandRepository brands = mock(RelayBrandRepository.class);
		RelayWhopProductRepository whopProducts = mock(RelayWhopProductRepository.class);
		RelayThreadMessageRepository threads = mock(RelayThreadMessageRepository.class);
		ReachTokenStore tokenStore = mock(ReachTokenStore.class);
		ReachPublishClient publishClient = mock(ReachPublishClient.class);
		TransactionTemplate tx = syncTx();
		PromoPromiseResolver resolver = mock(PromoPromiseResolver.class);
		when(resolver.resolve(any(), any())).thenReturn("Turn messy notes into 30 days of content");
		PromoteScheduleWorker worker = new PromoteScheduleWorker(
				promoAssets, connections, brands, whopProducts, threads, tokenStore, publishClient, objectMapper, tx, resolver, mock(SubscriptionAccessService.class));
		RelayUser user = mock(RelayUser.class);
		when(user.getId()).thenReturn(7L);
		RelayProduct product = mock(RelayProduct.class);
		when(product.getId()).thenReturn(5L);
		when(product.getName()).thenReturn("Calm Walk Guide");
		when(product.getUser()).thenReturn(user);
		RelayWhopProduct whop = new RelayWhopProduct();
		whop.setCheckoutUrl("https://whop.com/checkout/plan_99");
		when(whopProducts.findByProductId(5L)).thenReturn(Optional.of(whop));
		when(brands.findByProductId(5L)).thenReturn(Optional.empty());
		RelayPromoAsset asset = new RelayPromoAsset();
		asset.setId(99L);
		asset.setProduct(product);
		asset.setAssetType(RelayPromoAssetType.VIDEO);
		asset.setStatus(RelayPromoAssetStatus.SCHEDULED);
		asset.setScheduledFor(Instant.now().minusSeconds(60));
		asset.setSchedulePlatforms("youtube");
		asset.setTitle(PromoCaptionBuilder.title("Calm Walk Guide", 0));
		asset.setCaption(PromoCaptionBuilder.baseCaption("Calm Walk Guide", 0));
		asset.setUrl("https://cdn.example.com/short1.mp4");
		when(promoAssets.findById(99L)).thenReturn(Optional.of(asset));
		when(promoAssets.findByProductIdAndAssetTypeOrderByIdAsc(5L, RelayPromoAssetType.VIDEO))
				.thenReturn(List.of(asset));
		when(promoAssets.save(any())).thenAnswer(inv -> inv.getArgument(0));
		RelayServiceConnection conn = mock(RelayServiceConnection.class);
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "youtube", RelayServiceStatus.CONNECTED)).thenReturn(Optional.of(conn));
		Tokens tokens = mock(Tokens.class);
		when(tokenStore.require(conn)).thenReturn(tokens);
		ArgumentCaptor<String> titleCap = ArgumentCaptor.forClass(String.class);
		ArgumentCaptor<String> captionCap = ArgumentCaptor.forClass(String.class);
		when(publishClient.publishYouTube(eq(tokens), titleCap.capture(), captionCap.capture(),
				eq("https://cdn.example.com/short1.mp4"), any())).thenReturn("yt_1");
		worker.postAsset(99L);
		assertEquals("Turn messy notes into 30 days of content", titleCap.getValue());
		assertTrue(captionCap.getValue().toLowerCase().contains("turn messy notes"), captionCap.getValue());
		assertTrue(captionCap.getValue().contains("Get it here:"));
	}

	@Test
	void scheduleWorkerBlankCaptionPostsCustomTitleAsCaption() {
		RelayPromoAssetRepository promoAssets = mock(RelayPromoAssetRepository.class);
		RelayServiceConnectionRepository connections = mock(RelayServiceConnectionRepository.class);
		RelayBrandRepository brands = mock(RelayBrandRepository.class);
		RelayWhopProductRepository whopProducts = mock(RelayWhopProductRepository.class);
		RelayThreadMessageRepository threads = mock(RelayThreadMessageRepository.class);
		ReachTokenStore tokenStore = mock(ReachTokenStore.class);
		ReachPublishClient publishClient = mock(ReachPublishClient.class);
		PromoteScheduleWorker worker = new PromoteScheduleWorker(
				promoAssets, connections, brands, whopProducts, threads, tokenStore, publishClient, objectMapper, syncTx(), mock(PromoPromiseResolver.class), mock(SubscriptionAccessService.class));
		RelayUser user = mock(RelayUser.class);
		when(user.getId()).thenReturn(7L);
		RelayProduct product = mock(RelayProduct.class);
		when(product.getId()).thenReturn(5L);
		when(product.getName()).thenReturn("Calm Walk Guide");
		when(product.getUser()).thenReturn(user);
		RelayWhopProduct whop = new RelayWhopProduct();
		whop.setCheckoutUrl("https://whop.com/checkout/plan_99");
		when(whopProducts.findByProductId(5L)).thenReturn(Optional.of(whop));
		when(brands.findByProductId(5L)).thenReturn(Optional.empty());
		RelayPromoAsset asset = new RelayPromoAsset();
		asset.setId(99L);
		asset.setProduct(product);
		asset.setAssetType(RelayPromoAssetType.VIDEO);
		asset.setStatus(RelayPromoAssetStatus.SCHEDULED);
		asset.setScheduledFor(Instant.now().minusSeconds(60));
		asset.setSchedulePlatforms("youtube");
		asset.setTitle("My Custom Title");
		asset.setCaption("  ");
		asset.setUrl("https://cdn.example.com/short1.mp4");
		when(promoAssets.findById(99L)).thenReturn(Optional.of(asset));
		when(promoAssets.findByProductIdAndAssetTypeOrderByIdAsc(5L, RelayPromoAssetType.VIDEO))
				.thenReturn(List.of(asset));
		when(promoAssets.save(any())).thenAnswer(inv -> inv.getArgument(0));
		RelayServiceConnection conn = mock(RelayServiceConnection.class);
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "youtube", RelayServiceStatus.CONNECTED)).thenReturn(Optional.of(conn));
		when(tokenStore.require(conn)).thenReturn(mock(Tokens.class));
		ArgumentCaptor<String> captionCap = ArgumentCaptor.forClass(String.class);
		when(publishClient.publishYouTube(any(), anyString(), captionCap.capture(), anyString(), any()))
				.thenReturn("yt_1");
		worker.postAsset(99L);
		assertTrue(captionCap.getValue().startsWith("My Custom Title"), captionCap.getValue());
	}

	@Test
	void scheduleWorkerPreservesPartialSuccessAndRetriesOnlyFailedPlatformWithoutDuplicates() throws Exception {
		RelayPromoAssetRepository promoAssets = mock(RelayPromoAssetRepository.class);
		RelayServiceConnectionRepository connections = mock(RelayServiceConnectionRepository.class);
		RelayBrandRepository brands = mock(RelayBrandRepository.class);
		RelayWhopProductRepository whopProducts = mock(RelayWhopProductRepository.class);
		RelayThreadMessageRepository threads = mock(RelayThreadMessageRepository.class);
		ReachTokenStore tokenStore = mock(ReachTokenStore.class);
		ReachPublishClient publishClient = mock(ReachPublishClient.class);
		TransactionTemplate tx = syncTx();

		PromoteScheduleWorker worker = new PromoteScheduleWorker(
				promoAssets, connections, brands, whopProducts, threads, tokenStore, publishClient, objectMapper, tx, mock(PromoPromiseResolver.class), mock(SubscriptionAccessService.class));

		RelayUser user = mock(RelayUser.class);
		when(user.getId()).thenReturn(7L);
		RelayProduct product = mock(RelayProduct.class);
		when(product.getId()).thenReturn(5L);
		when(product.getName()).thenReturn("Calm Walk Guide");
		when(product.getUser()).thenReturn(user);

		RelayWhopProduct whop = new RelayWhopProduct();
		whop.setCheckoutUrl("https://whop.com/checkout/plan_99");
		when(whopProducts.findByProductId(5L)).thenReturn(Optional.of(whop));
		when(brands.findByProductId(5L)).thenReturn(Optional.empty());

		RelayPromoAsset asset = new RelayPromoAsset();
		asset.setId(99L);
		asset.setProduct(product);
		asset.setAssetType(RelayPromoAssetType.VIDEO);
		asset.setStatus(RelayPromoAssetStatus.SCHEDULED);
		asset.setScheduledFor(Instant.now().minusSeconds(60));
		asset.setSchedulePlatforms("youtube,tiktok");
		asset.setTitle("Inside Calm Walk Guide");
		asset.setCaption("Quick 20-second flip-through.");
		asset.setUrl("https://cdn.example.com/short1.mp4");

		when(promoAssets.findById(99L)).thenReturn(Optional.of(asset));
		when(promoAssets.findByProductIdAndAssetTypeOrderByIdAsc(5L, RelayPromoAssetType.VIDEO))
				.thenReturn(List.of(asset));
		when(promoAssets.save(any())).thenAnswer(inv -> inv.getArgument(0));

		RelayServiceConnection ytConn = mock(RelayServiceConnection.class);
		RelayServiceConnection ttConn = mock(RelayServiceConnection.class);
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "youtube", RelayServiceStatus.CONNECTED)).thenReturn(Optional.of(ytConn));
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "tiktok", RelayServiceStatus.CONNECTED)).thenReturn(Optional.of(ttConn));

		Tokens ytTokens = mock(Tokens.class);
		Tokens ttTokens = mock(Tokens.class);
		when(tokenStore.require(ytConn)).thenReturn(ytTokens);
		when(tokenStore.require(ttConn)).thenReturn(ttTokens);

		// Tick 1: YouTube succeeds, TikTok fails
		when(publishClient.publishYouTube(eq(ytTokens), eq("Inside Calm Walk Guide"), anyString(),
				eq("https://cdn.example.com/short1.mp4"), any()))
				.thenReturn("yt_video_1");
		when(publishClient.publishTikTokWithStatus(eq(ttTokens), anyString(),
				eq("https://cdn.example.com/short1.mp4"), any()))
				.thenThrow(new RuntimeException("TikTok rate limit"));

		worker.postAsset(99L);

		// Partial failure: postedAt stays null so failed platform retries later; structured JSON preserved
		assertNull(asset.getPostedAt());
		var results1 = PromoPostResults.read(objectMapper, asset.getPostResultsJson());
		assertEquals("posted", results1.get("youtube").status());
		assertEquals("yt_video_1", results1.get("youtube").id());
		assertEquals("failed", results1.get("tiktok").status());
		assertEquals("TikTok rate limit", results1.get("tiktok").error());
		assertEquals(1, results1.get("tiktok").attempts());

		// Verify UTM caption + #Shorts passed to YouTube
		ArgumentCaptor<String> ytCaptionCap = ArgumentCaptor.forClass(String.class);
		verify(publishClient).publishYouTube(eq(ytTokens), eq("Inside Calm Walk Guide"),
				ytCaptionCap.capture(), anyString(), any());
		assertTrue(ytCaptionCap.getValue().contains("Get it here: https://whop.com/checkout/plan_99?utm_source=youtube&utm_medium=shorts&utm_campaign=promote&utm_content=short-1"));
		assertTrue(ytCaptionCap.getValue().contains("#Shorts #ebook #digitalproduct"));

		// Verify thread message for YouTube success
		ArgumentCaptor<RelayThreadMessage> threadCap = ArgumentCaptor.forClass(RelayThreadMessage.class);
		verify(threads, times(1)).save(threadCap.capture());
		assertEquals("Posted Short 1 to YouTube: https://youtube.com/shorts/yt_video_1", threadCap.getValue().getText());

		// Tick 2: TikTok succeeds (processing + SELF_ONLY); YouTube MUST NOT be called a second time
		when(publishClient.publishTikTokWithStatus(eq(ttTokens), anyString(),
				eq("https://cdn.example.com/short1.mp4"), any()))
				.thenReturn(new ReachPublishResult("tt_pub_2", "processing", "SELF_ONLY"));

		worker.postAsset(99L);

		verify(publishClient, times(1)).publishYouTube(any(), anyString(), anyString(), anyString(), any());
		ArgumentCaptor<String> ttCaptionCap = ArgumentCaptor.forClass(String.class);
		verify(publishClient, times(2)).publishTikTokWithStatus(any(), ttCaptionCap.capture(), anyString(), any());
		assertTrue(ttCaptionCap.getValue().contains("Link in bio"));
		assertFalse(ttCaptionCap.getValue().contains("http"));
		assertFalse(ttCaptionCap.getValue().contains("utm_"));
		assertFalse(ttCaptionCap.getValue().contains("#Shorts"));

		assertNotNull(asset.getPostedAt());
		assertNull(asset.getErrorMessage());
		var results2 = PromoPostResults.read(objectMapper, asset.getPostResultsJson());
		assertEquals("posted", results2.get("youtube").status());
		assertEquals("processing", results2.get("tiktok").status());
		assertEquals("tt_pub_2", results2.get("tiktok").id());

		verify(threads, times(2)).save(threadCap.capture());
		assertTrue(threadCap.getValue().getText().startsWith("Sent Short 1 to TikTok"));
		assertTrue(threadCap.getValue().getText().contains("private"));
		assertTrue(threadCap.getValue().getText().contains("processing"));
	}

	@Test
	void scheduleWorkerPostsOnlyToSchedulePlatformsAndNeverInstagram() {
		RelayPromoAssetRepository promoAssets = mock(RelayPromoAssetRepository.class);
		RelayServiceConnectionRepository connections = mock(RelayServiceConnectionRepository.class);
		RelayBrandRepository brands = mock(RelayBrandRepository.class);
		RelayWhopProductRepository whopProducts = mock(RelayWhopProductRepository.class);
		RelayThreadMessageRepository threads = mock(RelayThreadMessageRepository.class);
		ReachTokenStore tokenStore = mock(ReachTokenStore.class);
		ReachPublishClient publishClient = mock(ReachPublishClient.class);

		PromoteScheduleWorker worker = new PromoteScheduleWorker(
				promoAssets, connections, brands, whopProducts, threads, tokenStore, publishClient, objectMapper, syncTx(), mock(PromoPromiseResolver.class), mock(SubscriptionAccessService.class));

		RelayUser user = mock(RelayUser.class);
		when(user.getId()).thenReturn(7L);
		RelayProduct product = mock(RelayProduct.class);
		when(product.getId()).thenReturn(5L);
		when(product.getUser()).thenReturn(user);

		RelayPromoAsset asset = new RelayPromoAsset();
		asset.setId(105L);
		asset.setProduct(product);
		asset.setAssetType(RelayPromoAssetType.VIDEO);
		asset.setStatus(RelayPromoAssetStatus.SCHEDULED);
		asset.setScheduledFor(Instant.now().minusSeconds(60));
		asset.setSchedulePlatforms("youtube");
		asset.setTitle("Short title");
		asset.setUrl("https://cdn.example.com/short1.mp4");

		when(promoAssets.findById(105L)).thenReturn(Optional.of(asset));
		when(promoAssets.findByProductIdAndAssetTypeOrderByIdAsc(5L, RelayPromoAssetType.VIDEO))
				.thenReturn(List.of(asset));
		when(promoAssets.save(any())).thenAnswer(inv -> inv.getArgument(0));
		when(brands.findByProductId(5L)).thenReturn(Optional.empty());
		when(whopProducts.findByProductId(5L)).thenReturn(Optional.empty());

		RelayServiceConnection ytConn = mock(RelayServiceConnection.class);
		RelayServiceConnection ttConn = mock(RelayServiceConnection.class);
		RelayServiceConnection igConn = mock(RelayServiceConnection.class);
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "youtube", RelayServiceStatus.CONNECTED)).thenReturn(Optional.of(ytConn));
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "tiktok", RelayServiceStatus.CONNECTED)).thenReturn(Optional.of(ttConn));
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "instagram", RelayServiceStatus.CONNECTED)).thenReturn(Optional.of(igConn));
		when(tokenStore.require(ytConn)).thenReturn(mock(Tokens.class));
		when(publishClient.publishYouTube(any(), anyString(), anyString(), anyString(), any())).thenReturn("yt_only_1");

		worker.postAsset(105L);

		verify(publishClient, times(1)).publishYouTube(any(), anyString(), anyString(), anyString(), any());
		verify(publishClient, never()).publishTikTokWithStatus(any(), anyString(), anyString(), any());
		verify(publishClient, never()).publishInstagram(any(), anyString(), anyString());
		assertNotNull(asset.getPostedAt());
	}

	@Test
	void scheduleWorkerCapsRetriesAtThreeAndMarksAuthErrorReconnectWithoutRetries() {
		RelayPromoAssetRepository promoAssets = mock(RelayPromoAssetRepository.class);
		RelayServiceConnectionRepository connections = mock(RelayServiceConnectionRepository.class);
		RelayBrandRepository brands = mock(RelayBrandRepository.class);
		RelayWhopProductRepository whopProducts = mock(RelayWhopProductRepository.class);
		RelayThreadMessageRepository threads = mock(RelayThreadMessageRepository.class);
		ReachTokenStore tokenStore = mock(ReachTokenStore.class);
		ReachPublishClient publishClient = mock(ReachPublishClient.class);

		PromoteScheduleWorker worker = new PromoteScheduleWorker(
				promoAssets, connections, brands, whopProducts, threads, tokenStore, publishClient, objectMapper, syncTx(), mock(PromoPromiseResolver.class), mock(SubscriptionAccessService.class));

		RelayUser user = mock(RelayUser.class);
		when(user.getId()).thenReturn(7L);
		RelayProduct product = mock(RelayProduct.class);
		when(product.getId()).thenReturn(5L);
		when(product.getUser()).thenReturn(user);

		RelayPromoAsset asset = new RelayPromoAsset();
		asset.setId(110L);
		asset.setProduct(product);
		asset.setAssetType(RelayPromoAssetType.VIDEO);
		asset.setStatus(RelayPromoAssetStatus.SCHEDULED);
		asset.setScheduledFor(Instant.now().minusSeconds(60));
		asset.setSchedulePlatforms("youtube,tiktok");
		asset.setTitle("Short title");
		asset.setUrl("https://cdn.example.com/short1.mp4");

		when(promoAssets.findById(110L)).thenReturn(Optional.of(asset));
		when(promoAssets.findByProductIdAndAssetTypeOrderByIdAsc(5L, RelayPromoAssetType.VIDEO))
				.thenReturn(List.of(asset));
		when(promoAssets.save(any())).thenAnswer(inv -> inv.getArgument(0));
		when(brands.findByProductId(5L)).thenReturn(Optional.empty());
		when(whopProducts.findByProductId(5L)).thenReturn(Optional.empty());

		RelayServiceConnection ytConn = mock(RelayServiceConnection.class);
		RelayServiceConnection ttConn = mock(RelayServiceConnection.class);
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "youtube", RelayServiceStatus.CONNECTED)).thenReturn(Optional.of(ytConn));
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "tiktok", RelayServiceStatus.CONNECTED)).thenReturn(Optional.of(ttConn));
		when(tokenStore.require(ytConn)).thenReturn(mock(Tokens.class));
		when(tokenStore.require(ttConn)).thenReturn(mock(Tokens.class));

		// YouTube gets auth error (401/ReachAuthException) -> immediate reconnect, NO retries
		when(publishClient.publishYouTube(any(), anyString(), anyString(), anyString(), any()))
				.thenThrow(new ReachAuthException("Reconnect YouTube in Connections."));
		// TikTok gets transient error -> retries up to 3 attempts
		when(publishClient.publishTikTokWithStatus(any(), anyString(), anyString(), any()))
				.thenThrow(new RuntimeException("Upstream 503"));

		// Attempt 1
		worker.postAsset(110L);
		assertNull(asset.getPostedAt());
		var r1 = PromoPostResults.read(objectMapper, asset.getPostResultsJson());
		assertEquals("reconnect", r1.get("youtube").status());
		assertEquals("Reconnect YouTube in Connections.", r1.get("youtube").error());
		assertEquals("failed", r1.get("tiktok").status());
		assertEquals(1, r1.get("tiktok").attempts());

		// Attempt 2: YouTube is NOT retried; TikTok reaches attempt 2
		worker.postAsset(110L);
		assertNull(asset.getPostedAt());
		verify(publishClient, times(1)).publishYouTube(any(), anyString(), anyString(), anyString(), any());
		verify(publishClient, times(2)).publishTikTokWithStatus(any(), anyString(), anyString(), any());

		// Attempt 3: TikTok hits 3-attempt cap -> postedAt set & errorMessage summarizes both failures
		worker.postAsset(110L);
		verify(publishClient, times(1)).publishYouTube(any(), anyString(), anyString(), anyString(), any());
		verify(publishClient, times(3)).publishTikTokWithStatus(any(), anyString(), anyString(), any());
		assertNotNull(asset.getPostedAt());
		assertNotNull(asset.getErrorMessage());
		assertTrue(asset.getErrorMessage().contains("YouTube"));
		assertTrue(asset.getErrorMessage().contains("TikTok"));

		// Thread messages saved for both permanent failures (YouTube on attempt 1, TikTok on attempt 3)
		ArgumentCaptor<RelayThreadMessage> threadCap = ArgumentCaptor.forClass(RelayThreadMessage.class);
		verify(threads, times(2)).save(threadCap.capture());
		assertTrue(threadCap.getAllValues().get(0).getText().contains("Couldn't post Short 1 to YouTube"));
		assertTrue(threadCap.getAllValues().get(1).getText().contains("Couldn't post Short 1 to TikTok"));
		assertTrue(threadCap.getAllValues().get(1).getText().contains("Retry from Promote."));
	}

	@Test
	void scheduleWorkerReadsLegacyStringResultsWithoutRepostingSucceededPlatform() {
		RelayPromoAssetRepository promoAssets = mock(RelayPromoAssetRepository.class);
		RelayServiceConnectionRepository connections = mock(RelayServiceConnectionRepository.class);
		RelayBrandRepository brands = mock(RelayBrandRepository.class);
		RelayWhopProductRepository whopProducts = mock(RelayWhopProductRepository.class);
		RelayThreadMessageRepository threads = mock(RelayThreadMessageRepository.class);
		ReachTokenStore tokenStore = mock(ReachTokenStore.class);
		ReachPublishClient publishClient = mock(ReachPublishClient.class);

		PromoteScheduleWorker worker = new PromoteScheduleWorker(
				promoAssets, connections, brands, whopProducts, threads, tokenStore, publishClient, objectMapper, syncTx(), mock(PromoPromiseResolver.class), mock(SubscriptionAccessService.class));

		RelayUser user = mock(RelayUser.class);
		when(user.getId()).thenReturn(7L);
		RelayProduct product = mock(RelayProduct.class);
		when(product.getId()).thenReturn(5L);
		when(product.getUser()).thenReturn(user);

		// Legacy row: no schedulePlatforms, legacy string postResultsJson
		RelayPromoAsset asset = new RelayPromoAsset();
		asset.setId(120L);
		asset.setProduct(product);
		asset.setAssetType(RelayPromoAssetType.VIDEO);
		asset.setStatus(RelayPromoAssetStatus.SCHEDULED);
		asset.setScheduledFor(Instant.now().minusSeconds(60));
		asset.setSchedulePlatforms(null);
		asset.setTitle("Legacy Short");
		asset.setUrl("https://cdn.example.com/short1.mp4");
		asset.setPostResultsJson("{\"youtube\":\"yt_legacy_id\",\"tiktok\":\"err:Old timeout\"}");

		when(promoAssets.findById(120L)).thenReturn(Optional.of(asset));
		when(promoAssets.findByProductIdAndAssetTypeOrderByIdAsc(5L, RelayPromoAssetType.VIDEO))
				.thenReturn(List.of(asset));
		when(promoAssets.save(any())).thenAnswer(inv -> inv.getArgument(0));
		when(brands.findByProductId(5L)).thenReturn(Optional.empty());
		when(whopProducts.findByProductId(5L)).thenReturn(Optional.empty());

		RelayServiceConnection ytConn = mock(RelayServiceConnection.class);
		RelayServiceConnection ttConn = mock(RelayServiceConnection.class);
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "youtube", RelayServiceStatus.CONNECTED)).thenReturn(Optional.of(ytConn));
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "tiktok", RelayServiceStatus.CONNECTED)).thenReturn(Optional.of(ttConn));
		when(tokenStore.require(ttConn)).thenReturn(mock(Tokens.class));
		when(publishClient.publishTikTokWithStatus(any(), anyString(), anyString(), any()))
				.thenReturn(new ReachPublishResult("tt_ok", "posted", "PUBLIC_TO_EVERYONE", "7456789012345678901", "creator.one"));

		worker.postAsset(120L);

		// YouTube already succeeded in legacy format -> never called again; TikTok succeeds
		verify(publishClient, never()).publishYouTube(any(), anyString(), anyString(), anyString(), any());
		verify(publishClient, times(1)).publishTikTokWithStatus(any(), anyString(), anyString(), any());
		assertNotNull(asset.getPostedAt());
		assertNull(asset.getErrorMessage());
		Map<String, PlatformPostResult> parsed = PromoPostResults.read(objectMapper, asset.getPostResultsJson());
		assertEquals("posted", parsed.get("youtube").status());
		assertEquals("yt_legacy_id", parsed.get("youtube").id());
		assertEquals("posted", parsed.get("tiktok").status());
		assertEquals("7456789012345678901", parsed.get("tiktok").postId());
		assertEquals("creator.one", parsed.get("tiktok").username());
		assertFalse(PromoteScheduleWorker.isAuthError(
				new com.expnai.relay.common.exception.BusinessRuleException(
						"TikTok publish init failed (spam_risk_too_many_posts): Daily limit reached")));
	}

	@Test
	void scheduleWorkerNeverPostsUnscheduledAsset() {
		RelayPromoAssetRepository promoAssets = mock(RelayPromoAssetRepository.class);
		PromoteScheduleWorker worker = new PromoteScheduleWorker(
				promoAssets, mock(RelayServiceConnectionRepository.class),
				mock(RelayBrandRepository.class), mock(RelayWhopProductRepository.class),
				mock(RelayThreadMessageRepository.class),
				mock(ReachTokenStore.class), mock(ReachPublishClient.class), objectMapper, syncTx(), mock(PromoPromiseResolver.class), mock(SubscriptionAccessService.class));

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
				products, brands, sections, promoAssets, threads, storage, sseHub, syncTx(),
				mock(RelayProductFileRepository.class), objectMapper);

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
		assertTrue(savedPins.stream().allMatch(p -> p.getCaption() != null && !p.getCaption().contains("utm")));
		assertTrue(savedPins.stream().allMatch(p -> p.getTitle() != null && !p.getTitle().contains("utm")));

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

	@Test
	void videoWorkerLoadsPdfKeyWhopPricePaletteAndSectionsForFlipThrough() {
		RelayProductRepository products = mock(RelayProductRepository.class);
		RelayPromoAssetRepository promoAssets = mock(RelayPromoAssetRepository.class);
		RelayThreadMessageRepository threads = mock(RelayThreadMessageRepository.class);
		PromoteMediaSelector mediaSelector = mock(PromoteMediaSelector.class);
		PromoteRenderEngineSelector engineSelector = mock(PromoteRenderEngineSelector.class);
		ProductSseHub sseHub = mock(ProductSseHub.class);
		RelayProductFileRepository productFiles = mock(RelayProductFileRepository.class);
		RelayListingRepository listings = mock(RelayListingRepository.class);

		RelayProduct product = mock(RelayProduct.class);
		when(product.getId()).thenReturn(8L);
		when(products.findById(8L)).thenReturn(Optional.of(product));

		RelayPromoAsset asset = new RelayPromoAsset();
		asset.setId(500L);
		asset.setProduct(product);
		asset.setAssetType(RelayPromoAssetType.VIDEO);
		asset.setStatus(RelayPromoAssetStatus.RUNNING);
		asset.setTitle("3 things inside");
		when(promoAssets.findById(500L)).thenReturn(Optional.of(asset));
		when(promoAssets.findByProductIdAndAssetTypeOrderByIdAsc(8L, RelayPromoAssetType.VIDEO))
				.thenReturn(List.of(asset));
		when(promoAssets.save(any())).thenAnswer(inv -> inv.getArgument(0));

		when(engineSelector.engineIdFor(true)).thenReturn(FlipThroughRenderEngine.ENGINE_ID);

		BrandPalette palette = new BrandPalette(
				"Custom", List.of("#f3f5f2", "#0d1317", "#f04e23", "#e8ecef", "#5a666e"), "Inter", "Inter");
		GroundedMedia media = new GroundedMedia(
				"Calm Walk Guide", "dogs",
				"products/8/graphics/cover0.png", "/api/products/8/brand/covers/0",
				"https://api.example.com/cover0",
				List.of(),
				"cover + 2 pages",
				"{\"summary\":\"cover + 2 pages\"}",
				List.of(),
				palette,
				List.of("Section One", "Section Two"));
		when(mediaSelector.selectForProduct(8L, PromoteVideoWorker.FLIP_POOL_INTERIOR_PAGES)).thenReturn(media);

		RelayProductFile pdfFile = new RelayProductFile();
		pdfFile.setFileType("pdf_letter");
		pdfFile.setVersion(2);
		pdfFile.setUrl("products/8/exports/calm-walk-letter-v2.pdf");
		when(productFiles.findByProductIdOrderByIdAsc(8L)).thenReturn(List.of(pdfFile));

		RelayListing whopListing = new RelayListing();
		whopListing.setPlatform("whop");
		whopListing.setPrice(new java.math.BigDecimal("9.99"));
		when(listings.findFirstByProductIdAndPlatformIgnoreCase(8L, "whop")).thenReturn(Optional.of(whopListing));

		ArgumentCaptor<RenderRequest> reqCap = ArgumentCaptor.forClass(RenderRequest.class);
		when(engineSelector.execute(reqCap.capture(), any())).thenReturn(new RenderResult(
				FlipThroughRenderEngine.ENGINE_ID,
				"flip-8-500",
				"https://api.example.com/api/public/promote/videos/8/500/sig",
				java.math.BigDecimal.ZERO,
				"Ready",
				19,
				0));

		PromoteVideoWorker worker = new PromoteVideoWorker(
				products, promoAssets, threads, mediaSelector, engineSelector, sseHub, syncTx(),
				productFiles, listings);
		worker.generateSync(8L, 7L, 500L, true);

		RenderRequest captured = reqCap.getValue();
		assertEquals(palette, captured.brandPalette());
		assertEquals("products/8/exports/calm-walk-letter-v2.pdf", captured.pdfStorageKey());
		assertEquals(List.of("Section One", "Section Two"), captured.sectionTitles());
		assertEquals("$9.99", captured.priceDisplay());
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
