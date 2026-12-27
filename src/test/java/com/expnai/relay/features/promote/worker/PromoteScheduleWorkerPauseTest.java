package com.expnai.relay.features.promote.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayPromoAsset;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelayPromoAssetStatus;
import com.expnai.relay.domain.repository.RelayPromoAssetRepository;
import com.expnai.relay.features.subscription.service.SubscriptionAccessService;
import com.fasterxml.jackson.databind.ObjectMapper;

class PromoteScheduleWorkerPauseTest {

	private final RelayPromoAssetRepository promoAssets = mock(RelayPromoAssetRepository.class);
	private final SubscriptionAccessService access = mock(SubscriptionAccessService.class);
	private final TransactionTemplate tx = syncTx();
	private final PromoteScheduleWorker worker = new PromoteScheduleWorker(
			promoAssets, mock(com.expnai.relay.domain.repository.RelayServiceConnectionRepository.class),
			mock(com.expnai.relay.domain.repository.RelayBrandRepository.class),
			mock(com.expnai.relay.domain.repository.RelayWhopProductRepository.class),
			mock(com.expnai.relay.domain.repository.RelayThreadMessageRepository.class),
			mock(com.expnai.relay.features.reach.ReachTokenStore.class),
			mock(com.expnai.relay.features.reach.ReachPublishClient.class),
			new ObjectMapper(), tx, mock(com.expnai.relay.features.promote.service.PromoPromiseResolver.class), access);

	private static TransactionTemplate syncTx() {
		TransactionTemplate tx = mock(TransactionTemplate.class);
		when(tx.execute(any())).thenAnswer(inv -> ((org.springframework.transaction.support.TransactionCallback) inv.getArgument(0))
				.doInTransaction(null));
		org.mockito.Mockito.doAnswer(inv -> {
			((java.util.function.Consumer<org.springframework.transaction.TransactionStatus>) inv.getArgument(0))
					.accept(null);
			return null;
		}).when(tx).executeWithoutResult(any());
		return tx;
	}

	private static RelayPromoAsset asset(Long id, RelayProduct product, Instant scheduledFor) {
		RelayPromoAsset asset = new RelayPromoAsset();
		asset.setId(id);
		asset.setProduct(product);
		asset.setStatus(RelayPromoAssetStatus.SCHEDULED);
		asset.setScheduledFor(scheduledFor);
		return asset;
	}

	private static RelayProduct product(Long userId) {
		RelayUser user = new RelayUser();
		user.setId(userId);
		RelayProduct product = new RelayProduct();
		product.setId(5L);
		product.setUser(user);
		return product;
	}

	@Test
	void noPlanMovesAllScheduledAssetsOneDayLaterAndPostsNothing() {
		Instant due = Instant.now().minusSeconds(60);
		RelayPromoAsset first = asset(1L, product(7L), due);
		RelayPromoAsset second = asset(2L, product(7L), due.plus(Duration.ofDays(1)));
		when(promoAssets.findDueScheduledPosts(any(), any())).thenReturn(List.of(first));
		when(promoAssets.findById(1L)).thenReturn(Optional.of(first));
		when(promoAssets.findScheduledForProduct(5L, RelayPromoAssetStatus.SCHEDULED))
				.thenReturn(List.of(first, second));
		when(access.hasActivePlan(7L)).thenReturn(false);

		worker.tick();

		assertEquals(due.plus(Duration.ofDays(1)), first.getScheduledFor());
		assertEquals(due.plus(Duration.ofDays(2)), second.getScheduledFor());
		verify(promoAssets, org.mockito.Mockito.times(2)).save(any());
	}

	@Test
	void threeDueAssetsOfOneProductMoveExactlyOneDay() {
		Instant due = Instant.now().minusSeconds(60);
		RelayPromoAsset first = asset(1L, product(7L), due);
		RelayPromoAsset second = asset(2L, product(7L), due.plus(Duration.ofDays(1)));
		RelayPromoAsset third = asset(3L, product(7L), due.plus(Duration.ofDays(2)));
		// Same objects everywhere: the due list, the re-reads and the series query all see the
		// shifted dates, so the second and third items are no longer due and must be skipped.
		when(promoAssets.findDueScheduledPosts(any(), any())).thenReturn(List.of(first, second, third));
		when(promoAssets.findById(1L)).thenReturn(Optional.of(first));
		when(promoAssets.findById(2L)).thenReturn(Optional.of(second));
		when(promoAssets.findById(3L)).thenReturn(Optional.of(third));
		when(promoAssets.findScheduledForProduct(5L, RelayPromoAssetStatus.SCHEDULED))
				.thenReturn(List.of(first, second, third));
		when(access.hasActivePlan(7L)).thenReturn(false);

		worker.tick();

		assertEquals(due.plus(Duration.ofDays(1)), first.getScheduledFor());
		assertEquals(due.plus(Duration.ofDays(2)), second.getScheduledFor());
		assertEquals(due.plus(Duration.ofDays(3)), third.getScheduledFor());
		verify(promoAssets, org.mockito.Mockito.times(3)).save(any());
		verify(promoAssets, org.mockito.Mockito.times(1)).findById(2L);
		verify(promoAssets, org.mockito.Mockito.times(1)).findById(3L);
	}

	@Test
	void assetThreeAndHalfDaysLateMovesFourDays() {
		Instant due = Instant.now().minus(Duration.ofHours(84));
		RelayPromoAsset first = asset(1L, product(7L), due);
		RelayPromoAsset second = asset(2L, product(7L), due.plus(Duration.ofDays(1)));
		when(promoAssets.findDueScheduledPosts(any(), any())).thenReturn(List.of(first));
		when(promoAssets.findById(1L)).thenReturn(Optional.of(first));
		when(promoAssets.findScheduledForProduct(5L, RelayPromoAssetStatus.SCHEDULED))
				.thenReturn(List.of(first, second));
		when(access.hasActivePlan(7L)).thenReturn(false);

		worker.tick();

		assertEquals(due.plus(Duration.ofDays(4)), first.getScheduledFor());
		assertEquals(due.plus(Duration.ofDays(5)), second.getScheduledFor());
	}

	@Test
	void failingPauseDoesNotStopAnotherUsersAsset() {
		Instant due = Instant.now().minusSeconds(60);
		RelayPromoAsset first = asset(1L, product(7L), due);
		RelayPromoAsset second = asset(2L, product(8L), due);
		when(promoAssets.findDueScheduledPosts(any(), any())).thenReturn(List.of(first, second));
		when(promoAssets.findById(1L)).thenReturn(Optional.of(first));
		when(promoAssets.findById(2L)).thenReturn(Optional.of(second));
		when(promoAssets.findScheduledForProduct(5L, RelayPromoAssetStatus.SCHEDULED))
				.thenReturn(List.of(first));
		when(access.hasActivePlan(7L)).thenThrow(new RuntimeException("plan lookup down"));
		when(access.hasActivePlan(8L)).thenReturn(true);

		worker.tick();

		verify(promoAssets, org.mockito.Mockito.times(2)).findById(2L);
		assertEquals(due, first.getScheduledFor());
	}

	@Test
	void planPostsFirstDueAsset() {
		RelayPromoAsset first = asset(1L, product(7L), Instant.now().minusSeconds(60));
		when(promoAssets.findDueScheduledPosts(any(), any())).thenReturn(List.of(first));
		when(access.hasActivePlan(7L)).thenReturn(true);
		when(promoAssets.findById(1L)).thenReturn(Optional.of(first));

		worker.tick();

		verify(promoAssets, org.mockito.Mockito.times(2)).findById(1L);
	}
}
