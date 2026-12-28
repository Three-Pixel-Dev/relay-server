package com.expnai.relay.features.promote.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayPromoAsset;
import com.expnai.relay.domain.enums.RelayPromoAssetStatus;
import com.expnai.relay.domain.enums.RelayPromoAssetType;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayProductFileRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayPromoAssetRepository;
import com.expnai.relay.domain.repository.RelaySectionRepository;
import com.expnai.relay.domain.repository.RelayThreadMessageRepository;
import com.expnai.relay.features.product.sse.ProductSseHub;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.fasterxml.jackson.databind.ObjectMapper;

class PromotePinWorkerRecoveryTest {

	@SuppressWarnings("unchecked")
	static TransactionTemplate syncTx() {
		TransactionTemplate tx = mock(TransactionTemplate.class);
		when(tx.execute(any())).thenAnswer(inv -> ((TransactionCallback<?>) inv.getArgument(0)).doInTransaction(null));
		doAnswer(inv -> {
			((java.util.function.Consumer<TransactionStatus>) inv.getArgument(0)).accept(null);
			return null;
		}).when(tx).executeWithoutResult(any());
		return tx;
	}

	private static PromotePinWorker worker(
			RelayProductRepository products,
			RelayPromoAssetRepository assets,
			RelayThreadMessageRepository threads,
			FileStorageService storage) {
		RelayBrandRepository brands = mock(RelayBrandRepository.class);
		RelaySectionRepository sections = mock(RelaySectionRepository.class);
		RelayProductFileRepository files = mock(RelayProductFileRepository.class);
		when(brands.findByProductId(anyLong())).thenReturn(Optional.empty());
		when(sections.findByProductIdOrderBySortOrderAscIdAsc(anyLong())).thenReturn(List.of());
		when(files.findByProductIdOrderByIdAsc(anyLong())).thenReturn(List.of());
		return new PromotePinWorker(
				products, brands, sections, assets, threads, storage,
				mock(ProductSseHub.class), syncTx(), files, new ObjectMapper());
	}

	private static RelayPromoAsset runningMarker(RelayProduct product) {
		RelayPromoAsset marker = new RelayPromoAsset();
		marker.setId(50L);
		marker.setProduct(product);
		marker.setAssetType(RelayPromoAssetType.IMAGE);
		marker.setStatus(RelayPromoAssetStatus.RUNNING);
		return marker;
	}

	@Test
	void threePinStartsAllowedAndFourthFails() {
		RelayProductRepository products = mock(RelayProductRepository.class);
		RelayPromoAssetRepository assets = mock(RelayPromoAssetRepository.class);
		RelayThreadMessageRepository threads = mock(RelayThreadMessageRepository.class);
		FileStorageService storage = mock(FileStorageService.class);

		RelayProduct product = new RelayProduct();
		product.setId(5L);
		product.setName("Guide");
		RelayPromoAsset marker = runningMarker(product);

		when(products.findById(5L)).thenReturn(Optional.of(product));
		when(assets.findByProductIdAndAssetTypeOrderByIdAsc(5L, RelayPromoAssetType.IMAGE))
				.thenReturn(List.of(marker));
		when(assets.save(any())).thenAnswer(inv -> inv.getArgument(0));

		// Simulate 3 interrupted runs (shutdown triggered during first pin store)
		for (int attempt = 1; attempt <= 3; attempt++) {
			PromotePinWorker w = worker(products, assets, threads, storage);
			doAnswer(inv -> {
				w.onContextClosed(new ContextClosedEvent(mock(ApplicationContext.class)));
				throw new RuntimeException("interrupted");
			}).when(storage).storeGraphicBytes(anyLong(), anyString(), any());
			assertTrue(w.tryMarkInFlight(5L));
			assertEquals(0, w.generatePinsSync(5L, 7L, false));
			assertEquals(attempt, marker.getRenderAttempts());
			assertTrue(marker.isEnable());
			assertFalse(w.isInFlight(5L));
		}
		verify(storage, times(3)).storeGraphicBytes(anyLong(), anyString(), any());

		// 4th start fails via failPins without rendering
		PromotePinWorker w4 = worker(products, assets, threads, storage);
		assertTrue(w4.tryMarkInFlight(5L));
		assertEquals(0, w4.generatePinsSync(5L, 7L, false));
		verify(storage, times(3)).storeGraphicBytes(anyLong(), anyString(), any());
		assertEquals(4, marker.getRenderAttempts());
		assertFalse(marker.isEnable());
		assertFalse(w4.isInFlight(5L));
		verify(threads).save(any());
	}

	@Test
	void shutdownAtStartDoesNotCountOrTouchMarkerAndRemovesBothMarks() {
		RelayProductRepository products = mock(RelayProductRepository.class);
		RelayPromoAssetRepository assets = mock(RelayPromoAssetRepository.class);
		RelayThreadMessageRepository threads = mock(RelayThreadMessageRepository.class);
		FileStorageService storage = mock(FileStorageService.class);

		RelayProduct product = new RelayProduct();
		product.setId(5L);
		RelayPromoAsset marker = runningMarker(product);
		when(products.findById(5L)).thenReturn(Optional.of(product));
		when(assets.findByProductIdAndAssetTypeOrderByIdAsc(5L, RelayPromoAssetType.IMAGE))
				.thenReturn(List.of(marker));

		PromotePinWorker w = worker(products, assets, threads, storage);
		assertTrue(w.tryMarkInFlight(5L));
		w.onContextClosed(new ContextClosedEvent(mock(ApplicationContext.class)));

		assertEquals(0, w.generatePinsSync(5L, 7L, false));
		assertNull(marker.getRenderAttempts());
		assertTrue(marker.isEnable());
		assertFalse(w.isInFlight(5L));
	}

	@Test
	void earlyReturnAndExceptionRemoveBothMarks() {
		RelayProductRepository products = mock(RelayProductRepository.class);
		RelayPromoAssetRepository assets = mock(RelayPromoAssetRepository.class);
		RelayThreadMessageRepository threads = mock(RelayThreadMessageRepository.class);
		FileStorageService storage = mock(FileStorageService.class);

		// Early return: product missing (ctx == null)
		when(products.findById(5L)).thenReturn(Optional.empty());
		PromotePinWorker w = worker(products, assets, threads, storage);
		assertTrue(w.tryMarkInFlight(5L));
		assertEquals(0, w.generatePinsSync(5L, 7L, false));
		assertFalse(w.isInFlight(5L));
		// Can be queued again
		assertTrue(w.tryMarkInFlight(5L));
		w.unmarkInFlight(5L);

		// Exception path
		RelayProduct product = new RelayProduct();
		product.setId(6L);
		product.setName("Guide");
		when(products.findById(6L)).thenReturn(Optional.of(product));
		when(assets.findByProductIdAndAssetTypeOrderByIdAsc(6L, RelayPromoAssetType.IMAGE)).thenReturn(List.of());
		when(storage.storeGraphicBytes(anyLong(), anyString(), any())).thenThrow(new RuntimeException("disk full"));
		assertTrue(w.tryMarkInFlight(6L));
		assertEquals(0, w.generatePinsSync(6L, 7L, false));
		assertFalse(w.isInFlight(6L));
	}

	@Test
	void refusedSecondRunDoesNotRemoveInProgressMarks() throws Exception {
		RelayProductRepository products = mock(RelayProductRepository.class);
		RelayPromoAssetRepository assets = mock(RelayPromoAssetRepository.class);
		RelayThreadMessageRepository threads = mock(RelayThreadMessageRepository.class);
		FileStorageService storage = mock(FileStorageService.class);

		RelayProduct product = new RelayProduct();
		product.setId(5L);
		product.setName("Guide");
		when(products.findById(5L)).thenReturn(Optional.of(product));
		when(assets.findByProductIdAndAssetTypeOrderByIdAsc(5L, RelayPromoAssetType.IMAGE)).thenReturn(List.of());
		when(assets.save(any())).thenAnswer(inv -> inv.getArgument(0));

		CountDownLatch entered = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		when(storage.storeGraphicBytes(anyLong(), anyString(), any())).thenAnswer(inv -> {
			entered.countDown();
			release.await(10, TimeUnit.SECONDS);
			return "products/5/graphics/" + inv.getArgument(1);
		});

		PromotePinWorker w = worker(products, assets, threads, storage);
		assertTrue(w.tryMarkInFlight(5L));
		Thread t = new Thread(() -> w.generatePinsSync(5L, 7L, false));
		t.start();
		assertTrue(entered.await(5, TimeUnit.SECONDS));

		// Refused second run via both queue mark and direct call must not clear in-progress marks.
		assertFalse(w.tryMarkInFlight(5L));
		assertEquals(0, w.generatePinsSync(5L, 7L, false));
		assertTrue(w.isInFlight(5L));

		release.countDown();
		t.join(10_000);
		assertFalse(w.isInFlight(5L));
	}
}
