package com.expnai.relay.features.distribute.growth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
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
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.domain.entity.RelayDistributeJob;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.repository.RelayDistributeJobRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.features.subscription.service.SubscriptionAccessService;

class DistributeJobPauseTest {

	private final RelayDistributeJobRepository jobs = mock(RelayDistributeJobRepository.class);
	private final RelayProductRepository products = mock(RelayProductRepository.class);
	private final SubscriptionAccessService access = mock(SubscriptionAccessService.class);
	private final TransactionTemplate transactions = syncTx();
	private final DistributeJobService service = new DistributeJobService(
			jobs, mock(ObjectProvider.class), transactions, products, access);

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

	@org.junit.jupiter.api.BeforeEach
	void enable() {
		org.springframework.test.util.ReflectionTestUtils.setField(service, "enabled", true);
	}

	private static RelayDistributeJob job(Long id, Long subscriberId, Instant dueAt) {
		RelayDistributeJob job = new RelayDistributeJob();
		job.setId(id);
		job.setProductId(5L);
		job.setJobType("pin");
		job.setSubscriberId(subscriberId);
		job.setDueAt(dueAt);
		job.setStatus("PENDING");
		return job;
	}

	@Test
	void noPlanPausesAllPendingKeepingSpacingAndAttempts() {
		Instant first = Instant.now().minus(Duration.ofHours(2));
		RelayDistributeJob due = job(1L, 9L, first);
		RelayDistributeJob later = job(2L, 9L, first.plus(Duration.ofHours(8)));
		RelayDistributeJob otherSubscriber = job(3L, 10L, first.plus(Duration.ofHours(1)));
		RelayUser user = new RelayUser();
		user.setId(7L);
		RelayProduct product = new RelayProduct();
		product.setId(5L);
		product.setUser(user);
		when(products.findById(5L)).thenReturn(Optional.of(product));
		when(access.hasActivePlan(7L)).thenReturn(false);
		when(jobs.findTop25ByStatusAndDueAtBeforeOrderByDueAtAsc(any(), any())).thenReturn(List.of(due));
		when(jobs.findById(1L)).thenReturn(Optional.of(due));
		when(jobs.findByProductIdAndJobTypeAndStatus(5L, "pin", "PENDING"))
				.thenReturn(List.of(due, later, otherSubscriber));

		service.tick();

		assertEquals(first.plus(Duration.ofDays(1)), due.getDueAt());
		assertEquals(first.plus(Duration.ofHours(8)).plus(Duration.ofDays(1)), later.getDueAt());
		assertEquals(first.plus(Duration.ofHours(1)), otherSubscriber.getDueAt());
		assertEquals(0, due.getAttempts());
		verify(jobs, never()).claim(any(), any());
	}

	@Test
	void threeDueItemsOfOneSeriesMoveExactlyOneDay() {
		Instant first = Instant.now().minus(Duration.ofHours(2));
		RelayDistributeJob firstJob = job(1L, 9L, first);
		RelayDistributeJob secondJob = job(2L, 9L, first.plus(Duration.ofHours(8)));
		RelayDistributeJob thirdJob = job(3L, 9L, first.plus(Duration.ofHours(16)));
		RelayUser user = new RelayUser();
		user.setId(7L);
		RelayProduct product = new RelayProduct();
		product.setId(5L);
		product.setUser(user);
		when(products.findById(5L)).thenReturn(Optional.of(product));
		when(access.hasActivePlan(7L)).thenReturn(false);
		// Same objects everywhere: the due list, the re-reads and the series query all see the
		// shifted dates, so the second and third items are no longer due and must be skipped.
		when(jobs.findTop25ByStatusAndDueAtBeforeOrderByDueAtAsc(any(), any()))
				.thenReturn(List.of(firstJob, secondJob, thirdJob));
		when(jobs.findById(1L)).thenReturn(Optional.of(firstJob));
		when(jobs.findById(2L)).thenReturn(Optional.of(secondJob));
		when(jobs.findById(3L)).thenReturn(Optional.of(thirdJob));
		when(jobs.findByProductIdAndJobTypeAndStatus(5L, "pin", "PENDING"))
				.thenReturn(List.of(firstJob, secondJob, thirdJob));

		service.tick();

		assertEquals(first.plus(Duration.ofDays(1)), firstJob.getDueAt());
		assertEquals(first.plus(Duration.ofHours(8)).plus(Duration.ofDays(1)), secondJob.getDueAt());
		assertEquals(first.plus(Duration.ofHours(16)).plus(Duration.ofDays(1)), thirdJob.getDueAt());
		verify(jobs, never()).claim(any(), any());
		verify(jobs, org.mockito.Mockito.times(1)).findById(2L);
		verify(jobs, org.mockito.Mockito.times(1)).findById(3L);
	}

	@Test
	void itemThreeAndHalfDaysLateMovesFourDays() {
		Instant first = Instant.now().minus(Duration.ofHours(84));
		RelayDistributeJob due = job(1L, 9L, first);
		RelayDistributeJob later = job(2L, 9L, first.plus(Duration.ofHours(8)));
		RelayUser user = new RelayUser();
		user.setId(7L);
		RelayProduct product = new RelayProduct();
		product.setId(5L);
		product.setUser(user);
		when(products.findById(5L)).thenReturn(Optional.of(product));
		when(access.hasActivePlan(7L)).thenReturn(false);
		when(jobs.findTop25ByStatusAndDueAtBeforeOrderByDueAtAsc(any(), any())).thenReturn(List.of(due));
		when(jobs.findById(1L)).thenReturn(Optional.of(due));
		when(jobs.findByProductIdAndJobTypeAndStatus(5L, "pin", "PENDING"))
				.thenReturn(List.of(due, later));

		service.tick();

		assertEquals(first.plus(Duration.ofDays(4)), due.getDueAt());
		assertEquals(first.plus(Duration.ofHours(8)).plus(Duration.ofDays(4)), later.getDueAt());
	}

	@Test
	void failingPauseDoesNotStopAnotherUsersJob() {
		Instant first = Instant.now().minus(Duration.ofHours(2));
		RelayDistributeJob failing = job(1L, 9L, first);
		RelayDistributeJob other = job(2L, 10L, first);
		other.setProductId(6L);
		RelayUser user = new RelayUser();
		user.setId(7L);
		RelayUser otherUser = new RelayUser();
		otherUser.setId(8L);
		RelayProduct product = new RelayProduct();
		product.setId(5L);
		product.setUser(user);
		RelayProduct otherProduct = new RelayProduct();
		otherProduct.setId(6L);
		otherProduct.setUser(otherUser);
		when(products.findById(5L)).thenReturn(Optional.of(product));
		when(products.findById(6L)).thenReturn(Optional.of(otherProduct));
		when(jobs.findTop25ByStatusAndDueAtBeforeOrderByDueAtAsc(any(), any()))
				.thenReturn(List.of(failing, other));
		when(jobs.findById(1L)).thenReturn(Optional.of(failing));
		when(jobs.findById(2L)).thenReturn(Optional.of(other));
		when(jobs.findByProductIdAndJobTypeAndStatus(5L, "pin", "PENDING"))
				.thenReturn(List.of(failing, other));
		when(access.hasActivePlan(7L)).thenThrow(new RuntimeException("plan lookup down"));
		when(access.hasActivePlan(8L)).thenReturn(true);
		when(jobs.claim(org.mockito.ArgumentMatchers.eq(2L), any())).thenReturn(1);

		service.tick();

		verify(jobs).claim(org.mockito.ArgumentMatchers.eq(2L), any());
		assertEquals(first, failing.getDueAt());
	}

	@Test
	void anotherUsersWorkStillRuns() {
		Instant first = Instant.now().minus(Duration.ofHours(2));
		RelayDistributeJob due = job(1L, 9L, first);
		RelayUser user = new RelayUser();
		user.setId(7L);
		RelayProduct product = new RelayProduct();
		product.setId(5L);
		product.setUser(user);
		when(products.findById(5L)).thenReturn(Optional.of(product));
		when(access.hasActivePlan(7L)).thenReturn(true);
		when(jobs.findTop25ByStatusAndDueAtBeforeOrderByDueAtAsc(any(), any())).thenReturn(List.of(due));
		when(jobs.findById(1L)).thenReturn(Optional.of(due));
		when(jobs.claim(org.mockito.ArgumentMatchers.eq(1L), any())).thenReturn(1);
		when(jobs.findById(1L)).thenReturn(Optional.of(due));

		service.tick();

		verify(jobs).claim(org.mockito.ArgumentMatchers.eq(1L), any());
		assertTrue(true);
	}
}
