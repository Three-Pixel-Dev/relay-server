package com.expnai.relay.features.promote.serviceImpl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.exception.ResourceNotFoundException;
import com.expnai.relay.common.web.ApiResponse;
import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayPromoAsset;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelayProductStage;
import com.expnai.relay.domain.enums.RelayPromoAssetStatus;
import com.expnai.relay.domain.enums.RelayPromoAssetType;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayAuditEventRepository;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayPromoAssetRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayUserRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.auth.security.RelayUserPrincipal;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PromoPinDto;
import com.expnai.relay.features.product.service.RelayProductService;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.promote.dto.SchedulePromoteRequest;
import com.expnai.relay.features.promote.dto.UpdatePromoVideoRequest;
import com.expnai.relay.features.promote.higgsfield.RelayHiggsfieldCredentialService;
import com.expnai.relay.features.promote.service.PromoCaptionBuilder;
import com.expnai.relay.features.promote.service.PromoPostResults;
import com.expnai.relay.features.promote.service.PromoPostResults.PlatformPostResult;
import com.expnai.relay.features.promote.service.PromoPromiseResolver;
import com.expnai.relay.features.promote.service.PromoteMediaSelector;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia;
import com.expnai.relay.features.promote.render.PromoteRenderEngineSelector;
import com.expnai.relay.features.promote.worker.PromotePinWorker;
import com.expnai.relay.features.promote.worker.PromoteQueue;
import com.expnai.relay.features.promote.worker.PromoteVideoWorker;
import com.fasterxml.jackson.databind.ObjectMapper;

class RelayPromoteServiceImplTest {

	private RelayProductRepository products;
	private RelayUserRepository users;
	private RelayPromoAssetRepository promoAssets;
	private RelayServiceConnectionRepository connections;
	private RelayWhopProductRepository whopProducts;
	private RelayBrandRepository brands;
	private RelayAuditEventRepository audits;
	private RelayProductService productService;
	private RelayHiggsfieldCredentialService higgsfieldCredentials;
	private PromoteMediaSelector mediaSelector;
	private PromoteVideoWorker worker;
	private PromotePinWorker pinWorker;
	private PromoteQueue promoteQueue;
	private FileStorageService fileStorage;
	private ObjectMapper objectMapper;
	private RelayPromoteServiceImpl service;

	private RelayUser user;
	private RelayProduct product;
	private List<RelayPromoAsset> storedVideos;
	private List<RelayPromoAsset> storedPins;
	private AtomicLong ids;

	@BeforeEach
	void setUp() {
		products = mock(RelayProductRepository.class);
		users = mock(RelayUserRepository.class);
		promoAssets = mock(RelayPromoAssetRepository.class);
		connections = mock(RelayServiceConnectionRepository.class);
		whopProducts = mock(RelayWhopProductRepository.class);
		brands = mock(RelayBrandRepository.class);
		audits = mock(RelayAuditEventRepository.class);
		productService = mock(RelayProductService.class);
		higgsfieldCredentials = mock(RelayHiggsfieldCredentialService.class);
		mediaSelector = mock(PromoteMediaSelector.class);
		worker = mock(PromoteVideoWorker.class);
		pinWorker = mock(PromotePinWorker.class);
		promoteQueue = mock(PromoteQueue.class);
		fileStorage = mock(FileStorageService.class);
		objectMapper = new ObjectMapper();

		service = new RelayPromoteServiceImpl(
				products, users, promoAssets, connections, whopProducts, brands, audits, productService,
				higgsfieldCredentials, mediaSelector, worker, pinWorker, promoteQueue, fileStorage, objectMapper);

		user = mock(RelayUser.class);
		when(user.getId()).thenReturn(7L);
		RelayUserPrincipal principal = new RelayUserPrincipal(user);
		SecurityContextHolder.getContext().setAuthentication(
				new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
		when(users.findById(7L)).thenReturn(Optional.of(user));

		product = mock(RelayProduct.class);
		when(product.getId()).thenReturn(5L);
		when(product.getName()).thenReturn("Calm Walk Guide");
		when(product.getUser()).thenReturn(user);
		when(product.getStage()).thenReturn(RelayProductStage.DISTRIBUTE);
		when(product.getSpend()).thenReturn(BigDecimal.ZERO);
		when(products.findByIdAndUserIdForUpdate(5L, 7L)).thenReturn(Optional.of(product));
		when(products.save(any())).thenAnswer(inv -> inv.getArgument(0));
		when(brands.findByProductId(5L)).thenReturn(Optional.empty());
		when(productService.getProduct(5L)).thenReturn(ApiResponse.ok("OK", null));
		when(audits.save(any())).thenAnswer(inv -> inv.getArgument(0));
		doNothing().when(promoteQueue).queueVideo(anyLong(), anyLong(), anyLong(), anyBoolean());
		doNothing().when(promoteQueue).queuePins(anyLong(), anyLong(), anyBoolean());

		when(mediaSelector.selectForProduct(5L)).thenReturn(new GroundedMedia(
				"Calm Walk Guide",
				"Leash reactivity",
				"products/5/graphics/cover.png",
				"/api/products/5/brand/covers/0",
				"https://api.example.com/api/public/promote/media/signed-cover",
				List.of(),
				"cover + 3 pages",
				"{\"summary\":\"cover + 3 pages\"}"));

		ids = new AtomicLong(100);
		storedVideos = new ArrayList<>();
		storedPins = new ArrayList<>();
		when(promoAssets.findByProductIdAndAssetTypeOrderByIdAsc(5L, RelayPromoAssetType.VIDEO))
				.thenAnswer(inv -> List.copyOf(storedVideos));
		when(promoAssets.findByProductIdAndAssetTypeOrderByIdAsc(5L, RelayPromoAssetType.IMAGE))
				.thenAnswer(inv -> List.copyOf(storedPins));
		when(promoAssets.findById(anyLong())).thenAnswer(inv -> {
			Long id = inv.getArgument(0);
			return storedVideos.stream().filter(a -> id.equals(a.getId())).findFirst();
		});
		when(promoAssets.save(any())).thenAnswer(inv -> {
			RelayPromoAsset asset = inv.getArgument(0);
			if (asset.getId() == null) {
				asset.setId(ids.getAndIncrement());
			}
			List<RelayPromoAsset> target = asset.getAssetType() == RelayPromoAssetType.IMAGE ? storedPins : storedVideos;
			if (!target.contains(asset) && asset.isEnable()) {
				target.add(asset);
			}
			if (!asset.isEnable()) {
				target.remove(asset);
			}
			return asset;
		});

		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				eq(7L), eq("higgsfield"), eq(RelayServiceStatus.CONNECTED)))
				.thenReturn(Optional.of(mock(RelayServiceConnection.class)));
	}

	@AfterEach
	void clear() {
		SecurityContextHolder.clearContext();
	}

	@Test
	void startEnqueuesRunningFirstVideoWithGroundedSourceMedia() {
		service.start(5L);

		assertEquals(1, storedVideos.size());
		assertEquals(RelayPromoAssetStatus.RUNNING, storedVideos.get(0).getStatus());
		assertEquals("{\"summary\":\"cover + 3 pages\"}", storedVideos.get(0).getSourceMediaJson());
		verify(promoteQueue).queueVideo(5L, 7L, storedVideos.get(0).getId(), true);
		verify(product, never()).setSpend(any());
	}

	@Test
	void startFailsWhenActiveAssetsAlreadyExist() {
		storedVideos.add(gateVideo());

		assertThrows(BusinessRuleException.class, () -> service.start(5L));
		verify(promoteQueue, never()).queueVideo(anyLong(), anyLong(), anyLong(), anyBoolean());
	}

	@Test
	void startFailsExplicitlyWhenGroundedMediaMissing() {
		when(mediaSelector.selectForProduct(5L))
				.thenThrow(new BusinessRuleException("A readable product cover image is required"));

		BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> service.start(5L));
		assertTrue(ex.getMessage().toLowerCase().contains("cover"));
		verify(promoAssets, never()).save(any());
	}

	@Test
	void startFailsWithoutHiggsfieldWhenRequired() {
		PromoteRenderEngineSelector selector = mock(PromoteRenderEngineSelector.class);
		when(selector.requiresHiggsfieldFor(true)).thenReturn(true);
		org.springframework.test.util.ReflectionTestUtils.setField(service, "renderEngineSelector", selector);

		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				eq(7L), eq("higgsfield"), eq(RelayServiceStatus.CONNECTED)))
				.thenReturn(Optional.empty());
		when(higgsfieldCredentials.requireCredentials(7L))
				.thenThrow(new BusinessRuleException("Add your Higgsfield key in Connections first."));

		BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> service.start(5L));
		assertTrue(ex.getMessage().toLowerCase().contains("higgsfield"));
		verify(promoAssets, never()).save(any());
	}

	@Test
	void startSucceedsWithoutHiggsfieldWhenFlipthroughEngine() {
		PromoteRenderEngineSelector selector = mock(PromoteRenderEngineSelector.class);
		when(selector.requiresHiggsfieldFor(true)).thenReturn(false);
		org.springframework.test.util.ReflectionTestUtils.setField(service, "renderEngineSelector", selector);

		// No Higgsfield connection or credentials — must NOT throw
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				eq(7L), eq("higgsfield"), eq(RelayServiceStatus.CONNECTED)))
				.thenReturn(Optional.empty());

		service.start(5L);

		assertEquals(1, storedVideos.size());
		assertEquals(RelayPromoAssetStatus.RUNNING, storedVideos.get(0).getStatus());
		verify(promoteQueue).queueVideo(5L, 7L, storedVideos.get(0).getId(), true);
		verify(higgsfieldCredentials, never()).requireCredentials(anyLong());
	}

	@Test
	void approveGateEnqueuesNineRunningAndPersistsSourceMedia() {
		storedVideos.add(gateVideo());

		service.approve(5L);

		assertEquals(10, storedVideos.size());
		assertEquals(RelayPromoAssetStatus.DONE, storedVideos.get(0).getStatus());
		assertTrue(storedVideos.stream().skip(1).allMatch(a -> a.getStatus() == RelayPromoAssetStatus.RUNNING));
		assertTrue(storedVideos.stream().skip(1).allMatch(a -> a.getSourceMediaJson() != null));
		verify(promoteQueue, org.mockito.Mockito.times(9)).queueVideo(eq(5L), eq(7L), anyLong(), eq(false));
	}

	@Test
	void approveAndRedoRequireExactlyOneGateVideo() {
		assertThrows(BusinessRuleException.class, () -> service.approve(5L));
		assertThrows(BusinessRuleException.class, () -> service.redo(5L));

		storedVideos.add(gateVideo());
		storedVideos.add(doneVideo(2, "https://cdn.example.com/v2.mp4"));
		assertThrows(BusinessRuleException.class, () -> service.approve(5L));
		assertThrows(BusinessRuleException.class, () -> service.redo(5L));
	}

	@Test
	void scheduleSchedulesOnlyDonePlayableVideosAndIsIdempotent() {
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				eq(7L), eq("youtube"), eq(RelayServiceStatus.CONNECTED)))
				.thenReturn(Optional.of(mock(RelayServiceConnection.class)));

		// No videos -> rejected
		assertThrows(BusinessRuleException.class, () -> service.schedule(5L));

		// Only non-HTTPS URL -> rejected
		RelayPromoAsset badUrl = doneVideo(0, "http://insecure.example.com/v0.mp4");
		storedVideos.add(badUrl);
		assertThrows(BusinessRuleException.class, () -> service.schedule(5L));

		// 6 playable + 1 non-HTTPS -> schedules only the 6 playable ones
		for (int i = 1; i <= 6; i++) {
			storedVideos.add(doneVideo(i, "https://cdn.example.com/v" + i + ".mp4"));
		}
		service.schedule(5L);

		long scheduledCount = storedVideos.stream()
				.filter(v -> v.getStatus() == RelayPromoAssetStatus.SCHEDULED)
				.count();
		assertEquals(6, scheduledCount);
		assertEquals(RelayPromoAssetStatus.DONE, badUrl.getStatus());
		assertTrue(storedVideos.stream()
				.filter(v -> v.getStatus() == RelayPromoAssetStatus.SCHEDULED)
				.allMatch(v -> v.getScheduledFor() != null));

		// Duplicate schedule is idempotent (no additional audit event)
		service.schedule(5L);
		verify(audits, org.mockito.Mockito.times(1)).save(any());
	}

	@Test
	void scheduleRejectsWhenAnyVideoRunningOrAtGate() {
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				eq(7L), eq("youtube"), eq(RelayServiceStatus.CONNECTED)))
				.thenReturn(Optional.of(mock(RelayServiceConnection.class)));

		storedVideos.add(doneVideo(1, "https://cdn.example.com/v1.mp4"));
		RelayPromoAsset running = doneVideo(2, null);
		running.setStatus(RelayPromoAssetStatus.RUNNING);
		storedVideos.add(running);

		BusinessRuleException exRunning = assertThrows(BusinessRuleException.class, () -> service.schedule(5L));
		assertTrue(exRunning.getMessage().contains("Wait until generation finishes"));

		running.setStatus(RelayPromoAssetStatus.GATE);
		BusinessRuleException exGate = assertThrows(BusinessRuleException.class, () -> service.schedule(5L));
		assertTrue(exGate.getMessage().contains("Wait until generation finishes"));
	}

	@Test
	void retryFailedCreatesExactlyMissingCountAndReusesUnusedTitles() {
		storedVideos.add(doneVideoWithTitle(1, "3 things inside", "https://cdn.example.com/v1.mp4"));
		storedVideos.add(doneVideoWithTitle(2, "The one decision first", "https://cdn.example.com/v2.mp4"));
		storedVideos.add(doneVideoWithTitle(3, "Set the distance", "https://cdn.example.com/v3.mp4"));
		storedVideos.add(doneVideoWithTitle(4, "Read the light", "https://cdn.example.com/v4.mp4"));
		storedVideos.add(doneVideoWithTitle(5, "Ask for space", "https://cdn.example.com/v5.mp4"));
		storedVideos.add(doneVideoWithTitle(6, "Leave early", "https://cdn.example.com/v6.mp4"));

		service.retryFailed(5L);

		assertEquals(10, storedVideos.size());
		List<RelayPromoAsset> created = storedVideos.subList(6, 10);
		assertTrue(created.stream().allMatch(a -> a.getStatus() == RelayPromoAssetStatus.RUNNING));
		assertEquals(
				List.of("Recover the walk", "14-day plan", "Decision sheet", "Worksheet tour"),
				created.stream().map(RelayPromoAsset::getTitle).toList());
		verify(promoteQueue, org.mockito.Mockito.times(4)).queueVideo(eq(5L), eq(7L), anyLong(), eq(false));
		verify(audits, org.mockito.Mockito.times(1)).save(any());
	}

	@Test
	void retryFailedRejectsWhenGateRunningEmptyOrFull() {
		// Empty
		assertThrows(BusinessRuleException.class, () -> service.retryFailed(5L));

		// Gate
		storedVideos.add(gateVideo());
		assertThrows(BusinessRuleException.class, () -> service.retryFailed(5L));

		// Running
		storedVideos.clear();
		RelayPromoAsset running = doneVideo(1, null);
		running.setStatus(RelayPromoAssetStatus.RUNNING);
		storedVideos.add(running);
		assertThrows(BusinessRuleException.class, () -> service.retryFailed(5L));

		// All 10 present
		storedVideos.clear();
		for (int i = 0; i < 10; i++) {
			storedVideos.add(doneVideo(i, "https://cdn.example.com/v" + i + ".mp4"));
		}
		BusinessRuleException fullEx = assertThrows(BusinessRuleException.class, () -> service.retryFailed(5L));
		assertEquals("Nothing to retry — all 10 Shorts are there.", fullEx.getMessage());
		verify(promoteQueue, never()).queueVideo(anyLong(), anyLong(), anyLong(), anyBoolean());
	}

	@Test
	void generatePinsTriggersPinWorkerOnceIdempotently() {
		when(pinWorker.reserveGenerationSlot(product, false)).thenReturn(true, false);

		service.generatePins(5L);
		service.generatePins(5L);

		verify(promoteQueue, org.mockito.Mockito.times(1)).queuePins(5L, 7L, false);
	}

	@Test
	void scheduleUpgradesOldAutoTitleAndCaptionAndPreservesUserEdited() {
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				eq(7L), eq("youtube"), eq(RelayServiceStatus.CONNECTED)))
				.thenReturn(Optional.of(mock(RelayServiceConnection.class)));
		RelayBrand brand = new RelayBrand();
		brand.setTitle("Loose-Leash Playbook");
		when(brands.findByProductId(5L)).thenReturn(Optional.of(brand));
		RelayPromoAsset oldAuto = doneVideoWithTitle(0,
				PromoCaptionBuilder.title("Loose-Leash Playbook", 0), "https://cdn.example.com/v0.mp4");
		oldAuto.setCaption(PromoCaptionBuilder.baseCaption("Loose-Leash Playbook", 0));
		RelayPromoAsset userEdited = doneVideoWithTitle(1, "My Custom Hook Title", "https://cdn.example.com/v1.mp4");
		userEdited.setCaption("User custom caption.");
		storedVideos.addAll(List.of(oldAuto, userEdited));
		PromoPromiseResolver resolver = mock(PromoPromiseResolver.class);
		when(resolver.resolve(any(), any())).thenReturn("Turn messy notes into 30 days of content");
		org.springframework.test.util.ReflectionTestUtils.setField(service, "promiseResolver", resolver);
		service.schedule(5L);
		assertEquals("Turn messy notes into 30 days of content", oldAuto.getTitle());
		assertTrue(oldAuto.getCaption().toLowerCase().contains("turn messy notes"), oldAuto.getCaption());
		assertEquals("My Custom Hook Title", userEdited.getTitle());
		assertEquals("User custom caption.", userEdited.getCaption());
	}

	@Test
	void scheduleWithBodyOptionsComputesExactInstantsAndPersistsPlatformsAndGeneratedCopy() {
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				eq(7L), eq("youtube"), eq(RelayServiceStatus.CONNECTED)))
				.thenReturn(Optional.of(mock(RelayServiceConnection.class)));
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				eq(7L), eq("tiktok"), eq(RelayServiceStatus.CONNECTED)))
				.thenReturn(Optional.of(mock(RelayServiceConnection.class)));

		RelayBrand brand = new RelayBrand();
		brand.setTitle("Loose-Leash Playbook");
		when(brands.findByProductId(5L)).thenReturn(Optional.of(brand));

		// Video 0 has generic "3 things inside" & blank caption -> both generated
		RelayPromoAsset v0 = doneVideoWithTitle(0, "3 things inside", "https://cdn.example.com/v0.mp4");
		// Video 1 has generic REST_TITLES entry -> title replaced, caption generated
		RelayPromoAsset v1 = doneVideoWithTitle(1, "The one decision first", "https://cdn.example.com/v1.mp4");
		// Video 2 has user-edited title & caption -> both preserved
		RelayPromoAsset v2 = doneVideoWithTitle(2, "My Custom Hook Title", "https://cdn.example.com/v2.mp4");
		v2.setCaption("User custom caption.");
		storedVideos.addAll(List.of(v0, v1, v2));

		SchedulePromoteRequest req = new SchedulePromoteRequest(
				List.of("youtube", "tiktok"), "2026-12-18", "18:00", "Asia/Yangon");
		service.schedule(5L, req);

		ZoneId yangon = ZoneId.of("Asia/Yangon");
		assertEquals(ZonedDateTime.of(LocalDate.of(2026, 12, 18), LocalTime.of(18, 0), yangon).toInstant(),
				v0.getScheduledFor());
		assertEquals(ZonedDateTime.of(LocalDate.of(2026, 12, 19), LocalTime.of(18, 0), yangon).toInstant(),
				v1.getScheduledFor());
		assertEquals(ZonedDateTime.of(LocalDate.of(2026, 12, 20), LocalTime.of(18, 0), yangon).toInstant(),
				v2.getScheduledFor());

		assertEquals("youtube,tiktok", v0.getSchedulePlatforms());
		assertEquals("youtube,tiktok", v1.getSchedulePlatforms());
		assertEquals("youtube,tiktok", v2.getSchedulePlatforms());

		assertNotEquals("3 things inside", v0.getTitle());
		assertTrue(v0.getTitle().contains("Loose-Leash Playbook"));
		assertTrue(v0.getTitle().length() <= 90);
		assertNotNull(v0.getCaption());
		assertFalse(v0.getCaption().isBlank());

		assertNotEquals("The one decision first", v1.getTitle());
		assertTrue(v1.getTitle().contains("Loose-Leash Playbook"));
		assertNotNull(v1.getCaption());

		// User-edited title and caption are preserved
		assertEquals("My Custom Hook Title", v2.getTitle());
		assertEquals("User custom caption.", v2.getCaption());
	}

	@Test
	void scheduleRejectsUnconnectedPlatformAndInstagram() {
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				eq(7L), eq("youtube"), eq(RelayServiceStatus.CONNECTED)))
				.thenReturn(Optional.of(mock(RelayServiceConnection.class)));
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				eq(7L), eq("instagram"), eq(RelayServiceStatus.CONNECTED)))
				.thenReturn(Optional.of(mock(RelayServiceConnection.class)));

		storedVideos.add(doneVideo(1, "https://cdn.example.com/v1.mp4"));

		// Unconnected TikTok rejected
		BusinessRuleException exTt = assertThrows(BusinessRuleException.class,
				() -> service.schedule(5L, new SchedulePromoteRequest(List.of("tiktok"), null, null, null)));
		assertTrue(exTt.getMessage().contains("TikTok"));

		// Instagram rejected even if connected
		BusinessRuleException exIg = assertThrows(BusinessRuleException.class,
				() -> service.schedule(5L, new SchedulePromoteRequest(List.of("instagram"), null, null, null)));
		assertTrue(exIg.getMessage().toLowerCase().contains("youtube")
				|| exIg.getMessage().toLowerCase().contains("unsupported"));

		// If ONLY Instagram is connected and no body passed -> rejected
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				eq(7L), eq("youtube"), eq(RelayServiceStatus.CONNECTED)))
				.thenReturn(Optional.empty());
		BusinessRuleException exNone = assertThrows(BusinessRuleException.class, () -> service.schedule(5L));
		assertTrue(exNone.getMessage().contains("YouTube or TikTok"));
	}

	@Test
	void scheduleNoBodyUsesTomorrow1800UtcAndAllConnectedYoutubeTiktok() {
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				eq(7L), eq("youtube"), eq(RelayServiceStatus.CONNECTED)))
				.thenReturn(Optional.of(mock(RelayServiceConnection.class)));
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				eq(7L), eq("tiktok"), eq(RelayServiceStatus.CONNECTED)))
				.thenReturn(Optional.of(mock(RelayServiceConnection.class)));

		RelayPromoAsset v0 = doneVideo(0, "https://cdn.example.com/v0.mp4");
		storedVideos.add(v0);

		service.schedule(5L);

		LocalDate tomorrowUtc = LocalDate.now(ZoneOffset.UTC).plusDays(1);
		Instant expected = ZonedDateTime.of(tomorrowUtc, LocalTime.of(18, 0), ZoneOffset.UTC).toInstant();
		assertEquals(expected, v0.getScheduledFor());
		assertEquals("youtube,tiktok", v0.getSchedulePlatforms());
	}

	@Test
	void cancelScheduleResetsUnpostedFinalizesPartialAndLeavesPostedUntouched() {
		// 1. Scheduled with no successful post -> reset to DONE
		RelayPromoAsset pending = doneVideo(1, "https://cdn.example.com/v1.mp4");
		pending.setStatus(RelayPromoAssetStatus.SCHEDULED);
		pending.setScheduledFor(Instant.now().plusSeconds(3600));
		pending.setSchedulePlatforms("youtube,tiktok");
		pending.setPostResultsJson("{\"tiktok\":{\"status\":\"failed\",\"error\":\"temp\",\"attempts\":1}}");

		// 2. Scheduled with partial success (YouTube posted, TikTok pending/failed) -> keep YT, cancel TT, set postedAt
		RelayPromoAsset partial = doneVideo(2, "https://cdn.example.com/v2.mp4");
		partial.setStatus(RelayPromoAssetStatus.SCHEDULED);
		partial.setScheduledFor(Instant.now().minusSeconds(60));
		partial.setSchedulePlatforms("youtube,tiktok");
		partial.setPostResultsJson("{\"youtube\":{\"status\":\"posted\",\"id\":\"yt_123\"}}");

		// 3. Already posted -> untouched
		Instant originalPostedAt = Instant.now().minusSeconds(7200);
		RelayPromoAsset posted = doneVideo(3, "https://cdn.example.com/v3.mp4");
		posted.setStatus(RelayPromoAssetStatus.SCHEDULED);
		posted.setScheduledFor(Instant.now().minusSeconds(7300));
		posted.setSchedulePlatforms("youtube");
		posted.setPostedAt(originalPostedAt);
		posted.setPostResultsJson("{\"youtube\":{\"status\":\"posted\",\"id\":\"yt_999\"}}");

		storedVideos.addAll(List.of(pending, partial, posted));

		service.cancelSchedule(5L);

		assertEquals(RelayPromoAssetStatus.DONE, pending.getStatus());
		assertNull(pending.getScheduledFor());
		assertNull(pending.getSchedulePlatforms());
		assertNull(pending.getPostResultsJson());

		assertEquals(RelayPromoAssetStatus.SCHEDULED, partial.getStatus());
		assertNotNull(partial.getPostedAt());
		Map<String, PlatformPostResult> partialResults = PromoPostResults.read(objectMapper, partial.getPostResultsJson());
		assertEquals("posted", partialResults.get("youtube").status());
		assertEquals("cancelled", partialResults.get("tiktok").status());

		assertEquals(originalPostedAt, posted.getPostedAt());
		assertEquals("{\"youtube\":{\"status\":\"posted\",\"id\":\"yt_999\"}}", posted.getPostResultsJson());
	}

	@Test
	void retryPostResetsFailedAndReconnectEntriesAndReschedulesNow() {
		RelayPromoAsset asset = doneVideo(1, "https://cdn.example.com/v1.mp4");
		asset.setStatus(RelayPromoAssetStatus.SCHEDULED);
		asset.setScheduledFor(Instant.now().minusSeconds(3600));
		asset.setSchedulePlatforms("youtube,tiktok");
		asset.setPostedAt(Instant.now().minusSeconds(1800));
		asset.setErrorMessage("TikTok: Reconnect TikTok in Connections.");
		asset.setPostResultsJson(
				"{\"youtube\":{\"status\":\"posted\",\"id\":\"yt_ok\"},\"tiktok\":{\"status\":\"reconnect\",\"error\":\"Reconnect TikTok in Connections.\",\"attempts\":1}}");
		storedVideos.add(asset);

		Instant before = Instant.now();
		service.retryPost(5L, asset.getId());

		assertEquals(RelayPromoAssetStatus.SCHEDULED, asset.getStatus());
		assertNull(asset.getPostedAt());
		assertNull(asset.getErrorMessage());
		assertFalse(asset.getScheduledFor().isBefore(before));

		Map<String, PlatformPostResult> results = PromoPostResults.read(objectMapper, asset.getPostResultsJson());
		assertEquals("posted", results.get("youtube").status());
		assertEquals("yt_ok", results.get("youtube").id());
		assertEquals("scheduled", results.get("tiktok").status());
		assertEquals(0, results.get("tiktok").attempts());
		assertNull(results.get("tiktok").error());

		// Calling retryPost when nothing is failed/reconnect throws BusinessRuleException
		assertThrows(BusinessRuleException.class, () -> service.retryPost(5L, asset.getId()));
	}

	@Test
	void updateVideoValidatesAndEditsUnpostedVideosOnly() {
		RelayPromoAsset done = doneVideo(1, "https://cdn.example.com/v1.mp4");
		RelayPromoAsset scheduledUnposted = doneVideo(2, "https://cdn.example.com/v2.mp4");
		scheduledUnposted.setStatus(RelayPromoAssetStatus.SCHEDULED);
		RelayPromoAsset posted = doneVideo(3, "https://cdn.example.com/v3.mp4");
		posted.setStatus(RelayPromoAssetStatus.SCHEDULED);
		posted.setPostedAt(Instant.now());
		storedVideos.addAll(List.of(done, scheduledUnposted, posted));

		// Valid edit on DONE
		service.updateVideo(5L, done.getId(), new UpdatePromoVideoRequest("Fresh title", "Fresh caption"));
		assertEquals("Fresh title", done.getTitle());
		assertEquals("Fresh caption", done.getCaption());

		// Valid edit on SCHEDULED with postedAt == null
		service.updateVideo(5L, scheduledUnposted.getId(), new UpdatePromoVideoRequest("Scheduled title", "Hook line"));
		assertEquals("Scheduled title", scheduledUnposted.getTitle());
		assertEquals("Hook line", scheduledUnposted.getCaption());

		// Validation: blank title or > 90 chars rejected
		assertThrows(BusinessRuleException.class,
				() -> service.updateVideo(5L, done.getId(), new UpdatePromoVideoRequest("   ", "ok")));
		assertThrows(BusinessRuleException.class,
				() -> service.updateVideo(5L, done.getId(), new UpdatePromoVideoRequest("x".repeat(91), "ok")));

		// Validation: caption > 1500 rejected
		assertThrows(BusinessRuleException.class,
				() -> service.updateVideo(5L, done.getId(), new UpdatePromoVideoRequest("ok", "c".repeat(1501))));

		// Already posted -> rejected
		assertThrows(BusinessRuleException.class,
				() -> service.updateVideo(5L, posted.getId(), new UpdatePromoVideoRequest("Too late", "Too late")));
	}

	@Test
	void listPinsReturnsAll40InOrderStrippingOldUtmAndExcludingMarkerAndBlankUrl() {
		when(products.findByIdAndUserId(5L, 7L)).thenReturn(Optional.of(product));

		RelayPromoAsset runningMarker = new RelayPromoAsset();
		runningMarker.setId(1L);
		runningMarker.setProduct(product);
		runningMarker.setAssetType(RelayPromoAssetType.IMAGE);
		runningMarker.setStatus(RelayPromoAssetStatus.RUNNING);
		runningMarker.setTitle("Generating pin graphics…");
		runningMarker.setUrl(null);
		storedPins.add(runningMarker);

		RelayPromoAsset blankUrl = new RelayPromoAsset();
		blankUrl.setId(2L);
		blankUrl.setProduct(product);
		blankUrl.setAssetType(RelayPromoAssetType.IMAGE);
		blankUrl.setStatus(RelayPromoAssetStatus.DONE);
		blankUrl.setTitle("Blank URL pin");
		blankUrl.setUrl("   ");
		storedPins.add(blankUrl);

		for (int i = 1; i <= 40; i++) {
			RelayPromoAsset pin = new RelayPromoAsset();
			pin.setId(100L + i);
			pin.setProduct(product);
			pin.setAssetType(RelayPromoAssetType.IMAGE);
			pin.setStatus(i % 5 == 0 ? RelayPromoAssetStatus.SCHEDULED : RelayPromoAssetStatus.DONE);
			pin.setTitle("Pin #" + i);
			pin.setUrl("products/5/pins/pin-" + i + ".png");
			pin.setCaption("Step " + i + " #utm_source=relay&utm_medium=pinterest");
			storedPins.add(pin);
		}

		ApiResponse<List<PromoPinDto>> response = service.listPins(5L);
		List<PromoPinDto> list = response.getData();

		assertEquals(40, list.size());
		for (int i = 0; i < 40; i++) {
			PromoPinDto dto = list.get(i);
			long expectedId = 101L + i;
			assertEquals(String.valueOf(expectedId), dto.id());
			assertEquals("Pin #" + (i + 1), dto.title());
			assertEquals("/api/products/5/promote/pins/" + expectedId, dto.url());
			assertEquals("Step " + (i + 1), dto.caption());
			assertFalse(dto.caption().contains("utm_source"));
			assertEquals((i + 1) % 5 == 0 ? "scheduled" : "done", dto.status());
		}

		// Empty list when none ready
		storedPins.clear();
		storedPins.add(runningMarker);
		assertTrue(service.listPins(5L).getData().isEmpty());
	}

	@Test
	void listPinsRefusesAnotherUsersProduct() {
		when(products.findByIdAndUserId(99L, 7L)).thenReturn(Optional.empty());

		ResourceNotFoundException ex = assertThrows(ResourceNotFoundException.class, () -> service.listPins(99L));
		assertEquals("Product not found", ex.getMessage());
	}

	private RelayPromoAsset gateVideo() {
		RelayPromoAsset v = new RelayPromoAsset();
		v.setId(1L);
		v.setProduct(product);
		v.setAssetType(RelayPromoAssetType.VIDEO);
		v.setStatus(RelayPromoAssetStatus.GATE);
		v.setTitle("3 things inside");
		v.setDuration("0:20");
		v.setUrl("https://cdn.example.com/v1.mp4");
		assertNotNull(v.getUrl());
		return v;
	}

	private RelayPromoAsset doneVideo(int idx, String url) {
		return doneVideoWithTitle(idx, "Clip " + idx, url);
	}

	private RelayPromoAsset doneVideoWithTitle(int idx, String title, String url) {
		RelayPromoAsset v = new RelayPromoAsset();
		v.setId(10L + idx);
		v.setProduct(product);
		v.setAssetType(RelayPromoAssetType.VIDEO);
		v.setStatus(RelayPromoAssetStatus.DONE);
		v.setTitle(title);
		v.setDuration("0:20");
		v.setUrl(url);
		return v;
	}
}
