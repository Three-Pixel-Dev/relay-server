package com.expnai.relay.features.subscription;

import static org.assertj.core.api.Assertions.assertThat;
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
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.domain.entity.RelayDistributeJob;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayPromoAsset;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelayPromoAssetStatus;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayDistributeJobRepository;
import com.expnai.relay.domain.repository.RelayOutreachMessageRepository;
import com.expnai.relay.domain.repository.RelayOutreachTemplateRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayPromoAssetRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelaySubscriptionRepository;
import com.expnai.relay.domain.repository.RelayThreadMessageRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.distribute.growth.DistributeJobService;
import com.expnai.relay.features.gmail.followup.GmailFollowUpService;
import com.expnai.relay.features.gmail.followup.PartnerFollowUpSender;
import com.expnai.relay.features.gmail.service.GmailSendService;
import com.expnai.relay.features.gmail.service.GmailTokenService;
import com.expnai.relay.features.gmail.sync.GmailHistorySyncService;
import com.expnai.relay.features.partners.mail.RelayOutreachMailService;
import com.expnai.relay.features.promote.service.PromoPromiseResolver;
import com.expnai.relay.features.promote.worker.PromoteScheduleWorker;
import com.expnai.relay.features.reach.ReachPublishClient;
import com.expnai.relay.features.reach.ReachTokenStore;
import com.expnai.relay.features.subscription.payment.RelayPaddleCheckoutService;
import com.expnai.relay.features.subscription.service.SubscriptionAccessService;
import com.expnai.relay.features.subscription.service.SubscriptionExpiryService;
import com.expnai.relay.features.subscription.web.RequiresPlanInterceptor;
import com.expnai.relay.features.subscription.web.RequiresPlanWebConfig;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.mockito.Mockito;

/** Spring must build every subscription bean itself, with no Clock bean registered. */
class SubscriptionWiringTest {

	private static TransactionTemplate syncTx() {
		TransactionTemplate tx = mock(TransactionTemplate.class);
		when(tx.execute(any())).thenAnswer(inv -> ((org.springframework.transaction.support.TransactionCallback) inv.getArgument(0))
				.doInTransaction(null));
		Mockito.doAnswer(inv -> {
			((java.util.function.Consumer<org.springframework.transaction.TransactionStatus>) inv.getArgument(0))
					.accept(null);
			return null;
		}).when(tx).executeWithoutResult(any());
		return tx;
	}

	@Test
	void contextStartsAndCreatesAllSubscriptionBeans() {
		new ApplicationContextRunner()
				.withInitializer(ctx -> ctx.getBeanFactory().setConversionService(org.springframework.boot.convert.ApplicationConversionService.getSharedInstance()))
				.withBean(RelaySubscriptionRepository.class, () -> mock(RelaySubscriptionRepository.class))
				.withBean(RelayPaddleCheckoutService.class, () -> mock(RelayPaddleCheckoutService.class))
				.withBean(TransactionTemplate.class, SubscriptionWiringTest::syncTx)
				.withBean(SubscriptionAccessService.class)
				.withBean(SubscriptionExpiryService.class)
				.withBean(RequiresPlanInterceptor.class)
				.withBean(RequiresPlanWebConfig.class)
				.withBean(RelayPromoAssetRepository.class, () -> mock(RelayPromoAssetRepository.class))
				.withBean(RelayServiceConnectionRepository.class, () -> mock(RelayServiceConnectionRepository.class))
				.withBean(RelayBrandRepository.class, () -> mock(RelayBrandRepository.class))
				.withBean(RelayWhopProductRepository.class, () -> mock(RelayWhopProductRepository.class))
				.withBean(RelayThreadMessageRepository.class, () -> mock(RelayThreadMessageRepository.class))
				.withBean(ReachTokenStore.class, () -> mock(ReachTokenStore.class))
				.withBean(ReachPublishClient.class, () -> mock(ReachPublishClient.class))
				.withBean(ObjectMapper.class, ObjectMapper::new)
				.withBean(PromoPromiseResolver.class, () -> mock(PromoPromiseResolver.class))
				.withBean(PromoteScheduleWorker.class)
				.withBean(RelayDistributeJobRepository.class, () -> mock(RelayDistributeJobRepository.class))
				.withBean(RelayProductRepository.class, () -> mock(RelayProductRepository.class))
				.withBean(ObjectProvider.class, () -> mock(ObjectProvider.class))
				.withBean(DistributeJobService.class)
				.withBean(RelayOutreachMessageRepository.class, () -> mock(RelayOutreachMessageRepository.class))
				.withBean(RelayOutreachTemplateRepository.class, () -> mock(RelayOutreachTemplateRepository.class))
				.withBean(GmailFollowUpService.class, () -> mock(GmailFollowUpService.class))
				.withBean(GmailTokenService.class, () -> mock(GmailTokenService.class))
				.withBean(GmailHistorySyncService.class, () -> mock(GmailHistorySyncService.class))
				.withBean(GmailSendService.class, () -> mock(GmailSendService.class))
				.withBean(RelayOutreachMailService.class, () -> mock(RelayOutreachMailService.class))
				.withBean(PartnerFollowUpSender.class)
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context).hasSingleBean(SubscriptionAccessService.class);
					assertThat(context).hasSingleBean(SubscriptionExpiryService.class);
					assertThat(context).hasSingleBean(RequiresPlanInterceptor.class);
					assertThat(context).hasSingleBean(RequiresPlanWebConfig.class);
					assertThat(context).hasSingleBean(PromoteScheduleWorker.class);
					assertThat(context).hasSingleBean(DistributeJobService.class);
					assertThat(context).hasSingleBean(PartnerFollowUpSender.class);
					assertThat(context).doesNotHaveBean(java.time.Clock.class);
				});
	}

	@Test
	void springBuiltWorkerPausesOwnerWithoutPlan() {
		RelayPromoAssetRepository promoAssets = mock(RelayPromoAssetRepository.class);
		SubscriptionAccessService access = mock(SubscriptionAccessService.class);
		TransactionTemplate tx = syncTx();
		Instant due = Instant.now().minusSeconds(60);
		RelayUser user = new RelayUser();
		user.setId(7L);
		RelayProduct product = new RelayProduct();
		product.setId(5L);
		product.setUser(user);
		RelayPromoAsset first = new RelayPromoAsset();
		first.setId(1L);
		first.setProduct(product);
		first.setStatus(RelayPromoAssetStatus.SCHEDULED);
		first.setScheduledFor(due);
		RelayPromoAsset second = new RelayPromoAsset();
		second.setId(2L);
		second.setProduct(product);
		second.setStatus(RelayPromoAssetStatus.SCHEDULED);
		second.setScheduledFor(due.plus(Duration.ofDays(1)));
		when(promoAssets.findDueScheduledPosts(any(), any())).thenReturn(List.of(first, second));
		when(promoAssets.findById(1L)).thenReturn(Optional.of(first));
		when(promoAssets.findById(2L)).thenReturn(Optional.of(second));
		when(promoAssets.findScheduledForProduct(5L, RelayPromoAssetStatus.SCHEDULED))
				.thenReturn(List.of(first, second));
		when(access.hasActivePlan(7L)).thenReturn(false);

		new ApplicationContextRunner()
				.withBean(RelayPromoAssetRepository.class, () -> promoAssets)
				.withBean(RelayServiceConnectionRepository.class, () -> mock(RelayServiceConnectionRepository.class))
				.withBean(RelayBrandRepository.class, () -> mock(RelayBrandRepository.class))
				.withBean(RelayWhopProductRepository.class, () -> mock(RelayWhopProductRepository.class))
				.withBean(RelayThreadMessageRepository.class, () -> mock(RelayThreadMessageRepository.class))
				.withBean(ReachTokenStore.class, () -> mock(ReachTokenStore.class))
				.withBean(ReachPublishClient.class, () -> mock(ReachPublishClient.class))
				.withBean(ObjectMapper.class, ObjectMapper::new)
				.withBean(TransactionTemplate.class, () -> tx)
				.withBean(PromoPromiseResolver.class, () -> mock(PromoPromiseResolver.class))
				.withBean(SubscriptionAccessService.class, () -> access)
				.withBean(PromoteScheduleWorker.class)
				.run(context -> {
					assertThat(context).hasNotFailed();
					context.getBean(PromoteScheduleWorker.class).tick();
					assertThat(first.getScheduledFor()).isEqualTo(due.plus(Duration.ofDays(1)));
					assertThat(second.getScheduledFor()).isEqualTo(due.plus(Duration.ofDays(2)));
					verify(promoAssets, org.mockito.Mockito.times(2)).save(any());
				});
	}

	@Test
	void springBuiltDistributeServicePausesOwnerWithoutPlan() {
		RelayDistributeJobRepository jobs = mock(RelayDistributeJobRepository.class);
		RelayProductRepository products = mock(RelayProductRepository.class);
		SubscriptionAccessService access = mock(SubscriptionAccessService.class);
		TransactionTemplate tx = syncTx();
		Instant firstDue = Instant.now().minus(Duration.ofHours(2));
		RelayDistributeJob firstJob = new RelayDistributeJob();
		firstJob.setId(1L);
		firstJob.setProductId(5L);
		firstJob.setJobType("pin");
		firstJob.setSubscriberId(9L);
		firstJob.setDueAt(firstDue);
		firstJob.setStatus("PENDING");
		RelayDistributeJob secondJob = new RelayDistributeJob();
		secondJob.setId(2L);
		secondJob.setProductId(5L);
		secondJob.setJobType("pin");
		secondJob.setSubscriberId(9L);
		secondJob.setDueAt(firstDue.plus(Duration.ofHours(8)));
		secondJob.setStatus("PENDING");
		RelayUser user = new RelayUser();
		user.setId(7L);
		RelayProduct product = new RelayProduct();
		product.setId(5L);
		product.setUser(user);
		when(products.findById(5L)).thenReturn(Optional.of(product));
		when(access.hasActivePlan(7L)).thenReturn(false);
		when(jobs.findTop25ByStatusAndDueAtBeforeOrderByDueAtAsc(any(), any()))
				.thenReturn(List.of(firstJob, secondJob));
		when(jobs.findById(1L)).thenReturn(Optional.of(firstJob));
		when(jobs.findById(2L)).thenReturn(Optional.of(secondJob));
		when(jobs.findByProductIdAndJobTypeAndStatus(5L, "pin", "PENDING"))
				.thenReturn(List.of(firstJob, secondJob));

		new ApplicationContextRunner()
				.withBean(RelayDistributeJobRepository.class, () -> jobs)
				.withBean(RelayProductRepository.class, () -> products)
				.withBean(ObjectProvider.class, () -> mock(ObjectProvider.class))
				.withBean(TransactionTemplate.class, () -> tx)
				.withBean(SubscriptionAccessService.class, () -> access)
				.withBean(DistributeJobService.class)
				.run(context -> {
					assertThat(context).hasNotFailed();
					DistributeJobService service = context.getBean(DistributeJobService.class);
					org.springframework.test.util.ReflectionTestUtils.setField(service, "enabled", true);
					service.tick();
					assertThat(firstJob.getDueAt()).isEqualTo(firstDue.plus(Duration.ofDays(1)));
					assertThat(secondJob.getDueAt())
							.isEqualTo(firstDue.plus(Duration.ofHours(8)).plus(Duration.ofDays(1)));
					verify(jobs, never()).claim(any(), any());
				});
	}
}
