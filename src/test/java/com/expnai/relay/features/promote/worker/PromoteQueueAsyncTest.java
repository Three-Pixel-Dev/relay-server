package com.expnai.relay.features.promote.worker;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.config.AsyncConfig;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayPromoAsset;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelayPromoAssetStatus;
import com.expnai.relay.domain.enums.RelayPromoAssetType;
import com.expnai.relay.domain.repository.*;
import com.expnai.relay.features.distribute.affiliate.AffiliateCreatorSearch;
import com.expnai.relay.features.distribute.affiliate.AffiliateRecoveryService;
import com.expnai.relay.features.partners.scout.RelayCreatorScoutService;
import com.expnai.relay.features.product.sse.ProductSseHub;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.promote.render.PromoteRenderEngine;
import com.expnai.relay.features.promote.render.PromoteRenderEngineSelector;
import com.expnai.relay.features.promote.service.PromoteMediaSelector;
import com.fasterxml.jackson.databind.ObjectMapper;

class PromoteQueueAsyncTest {

	static TransactionTemplate syncTx() {
		TransactionTemplate tx = mock(TransactionTemplate.class);
		when(tx.execute(any())).thenAnswer(inv -> ((TransactionCallback) inv.getArgument(0)).doInTransaction(null));
		doAnswer(inv -> {
			((java.util.function.Consumer<TransactionStatus>) inv.getArgument(0)).accept(null);
			return null;
		}).when(tx).executeWithoutResult(any());
		return tx;
	}

	@Configuration
	@EnableAsync
	static class Cfg {
		@Bean RelayProductRepository products() { return mock(RelayProductRepository.class); }
		@Bean RelayPromoAssetRepository assets() { return mock(RelayPromoAssetRepository.class); }
		@Bean RelayThreadMessageRepository threads() { return mock(RelayThreadMessageRepository.class); }
		@Bean PromoteMediaSelector media() { return mock(PromoteMediaSelector.class); }
		@Bean PromoteRenderEngineSelector selector() { return mock(PromoteRenderEngineSelector.class); }
		@Bean ProductSseHub sse() { return mock(ProductSseHub.class); }
		@Bean TransactionTemplate tx() { return syncTx(); }
		@Bean RelayProductFileRepository files() { return mock(RelayProductFileRepository.class); }
		@Bean RelayListingRepository listings() { return mock(RelayListingRepository.class); }
		@Bean PromoteVideoWorker videoWorker(RelayProductRepository p, RelayPromoAssetRepository a,
				RelayThreadMessageRepository t, PromoteMediaSelector m, PromoteRenderEngineSelector s,
				ProductSseHub h, TransactionTemplate tx) {
			return new PromoteVideoWorker(p, a, t, m, s, h, tx);
		}
		@Bean RelayBrandRepository brands() { return mock(RelayBrandRepository.class); }
		@Bean RelaySectionRepository sections() { return mock(RelaySectionRepository.class); }
		@Bean FileStorageService storage() { return mock(FileStorageService.class); }
		@Bean ObjectMapper om() { return new ObjectMapper(); }
		@Bean PromotePinWorker pinWorker(RelayProductRepository p, RelayBrandRepository b,
				RelaySectionRepository s, RelayPromoAssetRepository a, RelayThreadMessageRepository t,
				FileStorageService f, ProductSseHub h, TransactionTemplate tx, RelayProductFileRepository pf,
				ObjectMapper om) {
			return new PromotePinWorker(p, b, s, a, t, f, h, tx, pf, om);
		}
		@Bean PromoteQueue queue(PromoteVideoWorker v, PromotePinWorker p) { return new PromoteQueue(v, p); }
		@Bean RelayAffiliateCreatorRepository creators() { return mock(RelayAffiliateCreatorRepository.class); }
		@Bean RelayChannelRepository channels() { return mock(RelayChannelRepository.class); }
		@Bean RelayProspectRepository prospects() { return mock(RelayProspectRepository.class); }
		@Bean RelayCreatorScoutService scout() { return mock(RelayCreatorScoutService.class); }
		@Bean AffiliateCreatorSearch search(RelayAffiliateCreatorRepository c, RelayChannelRepository ch,
				RelayProspectRepository pr, RelayCreatorScoutService s, TransactionTemplate tx, ObjectMapper om) {
			return new AffiliateCreatorSearch(c, ch, pr, s, tx, om);
		}
		@Bean AffiliateRecoveryService affiliateRecovery(RelayChannelRepository ch, AffiliateCreatorSearch s) {
			return new AffiliateRecoveryService(ch, s);
		}
	}

	@Test
	void queueVideoReturnsWhileRenderBlockedOnPromoThread() throws Exception {
		CountDownLatch started = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		AtomicReference<String> thread = new AtomicReference<>();
		new ApplicationContextRunner().withUserConfiguration(AsyncConfig.class, Cfg.class).run(ctx -> {
			RelayProductRepository products = ctx.getBean(RelayProductRepository.class);
			RelayPromoAssetRepository assets = ctx.getBean(RelayPromoAssetRepository.class);
			PromoteMediaSelector media = ctx.getBean(PromoteMediaSelector.class);
			PromoteRenderEngineSelector selector = ctx.getBean(PromoteRenderEngineSelector.class);
			RelayProduct product = new RelayProduct(); product.setId(5L);
			RelayPromoAsset asset = new RelayPromoAsset(); asset.setId(11L);
			asset.setAssetType(RelayPromoAssetType.VIDEO); asset.setStatus(RelayPromoAssetStatus.RUNNING);
			asset.setProduct(product);
			when(products.findById(5L)).thenReturn(Optional.of(product));
			when(assets.findById(11L)).thenReturn(Optional.of(asset));
			when(assets.findByProductIdAndAssetTypeOrderByIdAsc(5L, RelayPromoAssetType.VIDEO)).thenReturn(List.of(asset));
			when(assets.save(any())).thenAnswer(inv -> inv.getArgument(0));
			when(selector.engineIdFor(anyBoolean())).thenReturn("flipthrough");
			PromoteMediaSelector.GroundedMedia gm = new PromoteMediaSelector.GroundedMedia(
					"T", "topic", "k", "/p", "https://x", List.of(), "s", "{}");
			when(media.selectForProduct(anyLong(), anyInt())).thenReturn(gm);
			when(media.selectForProduct(anyLong())).thenReturn(gm);
			when(selector.execute(any(), any())).thenAnswer(inv -> {
				thread.set(Thread.currentThread().getName());
				started.countDown();
				release.await(10, TimeUnit.SECONDS);
				return new PromoteRenderEngine.RenderResult("flipthrough", null,
						"https://cdn.example.com/v.mp4", java.math.BigDecimal.ZERO, null);
			});
			long t0 = System.nanoTime();
			ctx.getBean(PromoteQueue.class).queueVideo(5L, 7L, 11L, false);
			assertTrue(started.await(5, TimeUnit.SECONDS));
			assertTrue(System.nanoTime() - t0 < 5_000_000_000L);
			assertTrue(thread.get().startsWith("promo-render-"), thread.get());
			release.countDown();
		});
	}
	@Test
	void queuePinsReturnsWhileBlockedOnIngestThreadAndSavesOnceThenCanRunAgain() throws Exception {
		CountDownLatch started = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		AtomicReference<String> thread = new AtomicReference<>();
		AtomicInteger calls = new AtomicInteger();
		java.util.List<RelayPromoAsset> saved = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
		new ApplicationContextRunner().withUserConfiguration(AsyncConfig.class, Cfg.class).run(ctx -> {
			RelayProductRepository products = ctx.getBean(RelayProductRepository.class);
			RelayPromoAssetRepository assets = ctx.getBean(RelayPromoAssetRepository.class);
			RelayBrandRepository brands = ctx.getBean(RelayBrandRepository.class);
			RelaySectionRepository sections = ctx.getBean(RelaySectionRepository.class);
			RelayProductFileRepository files = ctx.getBean(RelayProductFileRepository.class);
			FileStorageService storage = ctx.getBean(FileStorageService.class);
			PromoteQueue queue = ctx.getBean(PromoteQueue.class);
			PromotePinWorker pinWorker = ctx.getBean(PromotePinWorker.class);
			RelayProduct product = new RelayProduct(); product.setId(5L); product.setName("Calm Walk Guide");
			when(products.findById(5L)).thenReturn(Optional.of(product));
			when(brands.findByProductId(5L)).thenReturn(Optional.empty());
			when(sections.findByProductIdOrderBySortOrderAscIdAsc(5L)).thenReturn(List.of());
			when(files.findByProductIdOrderByIdAsc(5L)).thenReturn(List.of());
			when(assets.findByProductIdAndAssetTypeOrderByIdAsc(5L, RelayPromoAssetType.IMAGE)).thenReturn(List.of());
			when(assets.save(any())).thenAnswer(inv -> { saved.add(inv.getArgument(0)); return inv.getArgument(0); });
			when(storage.storeGraphicBytes(anyLong(), anyString(), any())).thenAnswer(inv -> {
				if (calls.incrementAndGet() == 1) {
					thread.set(Thread.currentThread().getName());
					started.countDown();
					release.await(10, TimeUnit.SECONDS);
				}
				return "products/5/graphics/" + inv.getArgument(1);
			});
			long t0 = System.nanoTime();
			queue.queuePins(5L, 7L, false);
			assertTrue(started.await(5, TimeUnit.SECONDS));
			assertTrue(System.nanoTime() - t0 < 5_000_000_000L);
			assertTrue(thread.get().startsWith("relay-ingest-"), thread.get());
			// Second queue while in progress is refused and keeps the in-flight mark intact.
			queue.queuePins(5L, 7L, false);
			assertTrue(pinWorker.isInFlight(5L));
			release.countDown();
			long deadline = System.currentTimeMillis() + 15000;
			while ((saved.size() < 40 || pinWorker.isInFlight(5L)) && System.currentTimeMillis() < deadline) {
				Thread.sleep(50);
			}
			assertEquals(40, saved.size());
			assertFalse(pinWorker.isInFlight(5L));

			// Generating pins again afterwards must succeed (inFlightProducts mark was cleared).
			queue.queuePins(5L, 7L, true);
			long deadline2 = System.currentTimeMillis() + 15000;
			while ((saved.size() < 80 || pinWorker.isInFlight(5L)) && System.currentTimeMillis() < deadline2) {
				Thread.sleep(50);
			}
			assertEquals(80, saved.size());
			assertFalse(pinWorker.isInFlight(5L));
		});
	}

	@Test
	void affiliateRecoveryReturnsWhileSearchBlockedOnAffiliateThread() throws Exception {
		CountDownLatch started = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		AtomicReference<String> thread = new AtomicReference<>();
		new ApplicationContextRunner().withUserConfiguration(AsyncConfig.class, Cfg.class).run(ctx -> {
			RelayChannelRepository channels = ctx.getBean(RelayChannelRepository.class);
			RelayAffiliateCreatorRepository creators = ctx.getBean(RelayAffiliateCreatorRepository.class);
			RelayProspectRepository prospects = ctx.getBean(RelayProspectRepository.class);
			RelayCreatorScoutService scout = ctx.getBean(RelayCreatorScoutService.class);
			RelayUser user = new RelayUser(); user.setId(3L);
			RelayProduct product = new RelayProduct(); product.setId(5L); product.setName("budgeting"); product.setUser(user);
			RelayChannel channel = new RelayChannel(); channel.setId(9L); channel.setProduct(product);
			channel.setEnabled(true);
			channel.setSettingsJson("{\"programmeOn\":true,\"pitch\":\"Hi\",\"creatorSearchStartedAt\":\""
					+ Instant.now().toString() + "\"}");
			when(channels.findByChannelTypeIgnoreCaseAndEnabledTrue("affiliates")).thenReturn(List.of(channel));
			when(channels.findById(9L)).thenReturn(Optional.of(channel));
			when(creators.findByProductId(5L)).thenReturn(List.of());
			when(creators.countByProductId(5L)).thenReturn(0L);
			when(prospects.findByUserIdOrderByCreatedAtDesc(3L)).thenReturn(List.of());
			when(scout.scout(anyString(), anyList(), anyList())).thenAnswer(inv -> {
				thread.set(Thread.currentThread().getName());
				started.countDown();
				release.await(10, TimeUnit.SECONDS);
				return List.of();
			});
			long t0 = System.nanoTime();
			ctx.getBean(AffiliateRecoveryService.class).onApplicationReady();
			assertTrue(started.await(5, TimeUnit.SECONDS));
			assertTrue(System.nanoTime() - t0 < 5_000_000_000L);
			assertTrue(thread.get().startsWith("affiliate-search-"), thread.get());
			release.countDown();
		});
	}
}

