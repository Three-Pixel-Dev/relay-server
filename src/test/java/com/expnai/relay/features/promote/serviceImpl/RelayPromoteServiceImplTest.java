package com.expnai.relay.features.promote.serviceImpl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.web.ApiResponse;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayPromoAsset;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelayProductStage;
import com.expnai.relay.domain.enums.RelayPromoAssetStatus;
import com.expnai.relay.domain.enums.RelayPromoAssetType;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayAuditEventRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayPromoAssetRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayUserRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.auth.security.RelayUserPrincipal;
import com.expnai.relay.features.product.service.RelayProductService;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.promote.higgsfield.RelayHiggsfieldCredentialService;
import com.expnai.relay.features.promote.service.PromoteMediaSelector;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia;
import com.expnai.relay.features.promote.render.PromoteRenderEngineSelector;
import com.expnai.relay.features.promote.worker.PromotePinWorker;
import com.expnai.relay.features.promote.worker.PromoteVideoWorker;

class RelayPromoteServiceImplTest {

	private RelayProductRepository products;
	private RelayUserRepository users;
	private RelayPromoAssetRepository promoAssets;
	private RelayServiceConnectionRepository connections;
	private RelayWhopProductRepository whopProducts;
	private RelayAuditEventRepository audits;
	private RelayProductService productService;
	private RelayHiggsfieldCredentialService higgsfieldCredentials;
	private PromoteMediaSelector mediaSelector;
	private PromoteVideoWorker worker;
	private PromotePinWorker pinWorker;
	private FileStorageService fileStorage;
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
		audits = mock(RelayAuditEventRepository.class);
		productService = mock(RelayProductService.class);
		higgsfieldCredentials = mock(RelayHiggsfieldCredentialService.class);
		mediaSelector = mock(PromoteMediaSelector.class);
		worker = mock(PromoteVideoWorker.class);
		pinWorker = mock(PromotePinWorker.class);
		fileStorage = mock(FileStorageService.class);

		service = new RelayPromoteServiceImpl(
				products, users, promoAssets, connections, whopProducts, audits, productService,
				higgsfieldCredentials, mediaSelector, worker, pinWorker, fileStorage);

		user = mock(RelayUser.class);
		when(user.getId()).thenReturn(7L);
		RelayUserPrincipal principal = new RelayUserPrincipal(user);
		SecurityContextHolder.getContext().setAuthentication(
				new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
		when(users.findById(7L)).thenReturn(Optional.of(user));

		product = mock(RelayProduct.class);
		when(product.getId()).thenReturn(5L);
		when(product.getUser()).thenReturn(user);
		when(product.getStage()).thenReturn(RelayProductStage.DISTRIBUTE);
		when(product.getSpend()).thenReturn(BigDecimal.ZERO);
		when(products.findByIdAndUserIdForUpdate(5L, 7L)).thenReturn(Optional.of(product));
		when(products.save(any())).thenAnswer(inv -> inv.getArgument(0));
		when(productService.getProduct(5L)).thenReturn(ApiResponse.ok("OK", null));
		when(audits.save(any())).thenAnswer(inv -> inv.getArgument(0));
		doNothing().when(worker).generateAsync(anyLong(), anyLong(), anyLong(), anyBoolean());
		doNothing().when(pinWorker).generatePinsAsync(anyLong(), anyLong());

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
		verify(worker).generateAsync(5L, 7L, storedVideos.get(0).getId(), true);
		verify(product, never()).setSpend(any());
	}

	@Test
	void startFailsWhenActiveAssetsAlreadyExist() {
		storedVideos.add(gateVideo());

		assertThrows(BusinessRuleException.class, () -> service.start(5L));
		verify(worker, never()).generateAsync(anyLong(), anyLong(), anyLong(), anyBoolean());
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
		verify(worker).generateAsync(5L, 7L, storedVideos.get(0).getId(), true);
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
		verify(worker, org.mockito.Mockito.times(9)).generateAsync(eq(5L), eq(7L), anyLong(), eq(false));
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
		verify(worker, org.mockito.Mockito.times(4)).generateAsync(eq(5L), eq(7L), anyLong(), eq(false));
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
		verify(worker, never()).generateAsync(anyLong(), anyLong(), anyLong(), anyBoolean());
	}

	@Test
	void generatePinsTriggersPinWorkerOnceIdempotently() {
		when(pinWorker.reserveGenerationSlot(product)).thenReturn(true, false);

		service.generatePins(5L);
		service.generatePins(5L);

		verify(pinWorker, org.mockito.Mockito.times(1)).generatePinsAsync(5L, 7L);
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
