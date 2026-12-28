package com.expnai.relay.features.distribute.serviceImpl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.exception.ResourceNotFoundException;
import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.common.web.ApiResponse;
import com.expnai.relay.domain.entity.RelayBatch;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelayProductStage;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayAuditEventRepository;
import com.expnai.relay.domain.repository.RelayBatchRepository;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayUserRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.auth.security.RelayUserPrincipal;
import com.expnai.relay.features.beehiiv.BeehiivClient;
import com.expnai.relay.features.distribute.setup.DistributeChannelSetupStub;
import com.expnai.relay.features.distribute.worker.DistributeOutboundWorker;
import com.expnai.relay.features.pinterest.PinterestApiClient;
import com.expnai.relay.features.pinterest.PinterestTokenService;
import com.expnai.relay.features.pinterest.config.PinterestProperties;
import com.expnai.relay.features.product.service.RelayProductService;
import com.fasterxml.jackson.databind.ObjectMapper;

class RelayDistributeServiceImplTest {

	private RelayProductRepository products;
	private RelayUserRepository users;
	private RelayChannelRepository channels;
	private RelayBatchRepository batches;
	private RelayServiceConnectionRepository connections;
	private RelayWhopProductRepository whopProducts;
	private RelayAuditEventRepository audits;
	private DistributeChannelSetupStub setupStub;
	private DistributeOutboundWorker outboundWorker;
	private RelayProductService productService;
	private RelayDistributeServiceImpl service;
	private final com.expnai.relay.domain.repository.RelaySubscriptionRepository subscriptions =
			mock(com.expnai.relay.domain.repository.RelaySubscriptionRepository.class);

	private RelayUser user;
	private RelayProduct product;
	private AtomicLong batchIds;

	@BeforeEach
	void setUp() {
		products = mock(RelayProductRepository.class);
		users = mock(RelayUserRepository.class);
		channels = mock(RelayChannelRepository.class);
		batches = mock(RelayBatchRepository.class);
		connections = mock(RelayServiceConnectionRepository.class);
		whopProducts = mock(RelayWhopProductRepository.class);
		audits = mock(RelayAuditEventRepository.class);
		setupStub = new DistributeChannelSetupStub(
				mock(com.expnai.relay.domain.repository.RelayBrandRepository.class),
				mock(com.expnai.relay.domain.repository.RelayListingRepository.class),
				mock(com.expnai.relay.domain.repository.RelayPocketRepository.class),
				whopProducts,
				connections,
				mock(CredentialEncryptionService.class),
				mock(PinterestTokenService.class),
				mock(PinterestApiClient.class),
				new PinterestProperties(),
				mock(BeehiivClient.class),
				new com.expnai.relay.features.distribute.config.DistributeSeoProperties(),
				mock(com.expnai.relay.features.distribute.click.MarketplaceClickRedirectService.class),
				new ObjectMapper());
		outboundWorker = mock(DistributeOutboundWorker.class);
		doNothing().when(outboundWorker).processBatchAsync(anyLong(), anyLong());
		productService = mock(RelayProductService.class);
		var seoTitleAbTestService = mock(com.expnai.relay.features.distribute.seo.SeoTitleAbTestService.class);
		service = new RelayDistributeServiceImpl(
				products, users, channels, batches, connections, whopProducts, audits, setupStub,
				seoTitleAbTestService, outboundWorker, productService,
				mock(com.expnai.relay.features.distribute.remote.DistributeRemoteStopService.class),
				new ObjectMapper(),
				new com.expnai.relay.features.subscription.service.SubscriptionAccessService(subscriptions),
				mock(com.expnai.relay.features.distribute.growth.WeekPlanService.class),
				mock(com.expnai.relay.features.distribute.growth.PinScheduleService.class));
		var active = new com.expnai.relay.domain.entity.RelaySubscription();
		active.setStatus(com.expnai.relay.domain.enums.RelaySubscriptionStatus.ACTIVE);
		when(subscriptions.findByUserIdOrderByCreatedAtDesc(7L)).thenReturn(List.of(active));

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
		when(product.getName()).thenReturn("Guide");
		when(products.findByIdAndUserIdForUpdate(5L, 7L)).thenReturn(Optional.of(product));
		when(productService.getProduct(5L)).thenReturn(ApiResponse.ok("OK", null));
		when(channels.save(any())).thenAnswer(inv -> inv.getArgument(0));
		when(channels.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
		batchIds = new AtomicLong(50);
		when(batches.save(any())).thenAnswer(inv -> {
			RelayBatch b = inv.getArgument(0);
			if (b.getId() == null) {
				b.setId(batchIds.getAndIncrement());
			}
			return b;
		});
		when(audits.save(any())).thenAnswer(inv -> inv.getArgument(0));
	}

	@AfterEach
	void clear() {
		SecurityContextHolder.clearContext();
	}

	@Test
	void turnOnSeoCreatesEnabledChannel() {
		when(channels.findByProductIdAndChannelTypeIgnoreCase(5L, "seo")).thenReturn(Optional.empty());

		service.turnOn(5L, "seo");

		ArgumentCaptor<RelayChannel> captor = ArgumentCaptor.forClass(RelayChannel.class);
		verify(channels).saveAndFlush(captor.capture());
		verify(channels).save(any());
		RelayChannel saved = captor.getValue();
		assertEquals("seo", saved.getChannelType());
		verify(audits).save(any());
	}

	private com.expnai.relay.features.distribute.affiliate.AffiliateCreatorSearch creatorSearch() {
		var search = mock(com.expnai.relay.features.distribute.affiliate.AffiliateCreatorSearch.class);
		org.springframework.test.util.ReflectionTestUtils.setField(service, "creatorSearch", search);
		return search;
	}

	@Test
	void turningAffiliatesOnLooksForCreatorsOnlyTheFirstTime() {
		var search = creatorSearch();
		RelayChannel channel = new RelayChannel();
		channel.setId(9L);
		channel.setProduct(product);
		channel.setChannelType("affiliates");
		when(channels.findByProductIdAndChannelTypeIgnoreCase(5L, "affiliates")).thenReturn(Optional.of(channel));
		when(search.startFirst(channel)).thenReturn(true, false);
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "whop", RelayServiceStatus.CONNECTED))
				.thenReturn(Optional.of(new com.expnai.relay.domain.entity.RelayServiceConnection()));

		service.turnOn(5L, "affiliates");
		verify(search).findAsync(9L);

		channel.setEnabled(false);
		service.turnOn(5L, "affiliates");
		verify(search).findAsync(9L);
	}

	@Test
	void turningAnotherChannelOnDoesNotLookForCreators() {
		var search = creatorSearch();
		when(channels.findByProductIdAndChannelTypeIgnoreCase(5L, "seo")).thenReturn(Optional.empty());
		service.turnOn(5L, "seo");
		verify(search, never()).startFirst(any());
	}

	@Test
	void turnOnPinterestRequiresConnection() {
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "pinterest", RelayServiceStatus.CONNECTED)).thenReturn(Optional.empty());

		BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> service.turnOn(5L, "pinterest"));
		assertTrue(ex.getMessage().toLowerCase().contains("pinterest")
				|| ex.getMessage().toLowerCase().contains("connect"));
		verify(channels, never()).saveAndFlush(any());
	}

	@Test
	void turnOnLeadsRequiresBeehiiv() {
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "beehiiv", RelayServiceStatus.CONNECTED)).thenReturn(Optional.empty());

		BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> service.turnOn(5L, "leads"));
		assertTrue(ex.getMessage().toLowerCase().contains("beehiiv")
				|| ex.getMessage().toLowerCase().contains("connect"));
	}

	@Test
	void turnOnAffiliatesRequiresWhop() {
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "whop", RelayServiceStatus.CONNECTED)).thenReturn(Optional.empty());

		BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> service.turnOn(5L, "affiliates"));
		assertTrue(ex.getMessage().contains("Whop"));
		verify(channels, never()).saveAndFlush(any());
	}

	@Test
	void approveWeekRequiresEnabledChannel() {
		when(channels.findByProductIdAndEnabledTrueOrderByIdAsc(5L)).thenReturn(List.of());
		BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> service.approveWeek(5L));
		assertTrue(ex.getMessage().toLowerCase().contains("turn on"));
	}

	@Test
	void approveWeekCreatesBatchAndEnqueuesWorker() {
		RelayChannel channel = new RelayChannel();
		channel.setId(9L);
		channel.setProduct(product);
		channel.setChannelType("seo");
		channel.setEnabled(true);
		channel.setWeekNumber(0);
		when(channels.findByProductIdAndEnabledTrueOrderByIdAsc(5L)).thenReturn(List.of(channel));

		service.approveWeek(5L);

		ArgumentCaptor<RelayBatch> captor = ArgumentCaptor.forClass(RelayBatch.class);
		verify(batches).save(captor.capture());
		RelayBatch batch = captor.getValue();
		assertFalse(batch.getItemsJson().isBlank());
		assertNull(batch.getPostedAt());
		assertEquals(1, channel.getWeekNumber());
		verify(outboundWorker).processBatchAsync(batch.getId(), 7L);
	}

	private RelayChannel on(long id, String type) {
		RelayChannel channel = new RelayChannel();
		channel.setId(id);
		channel.setProduct(product);
		channel.setChannelType(type);
		channel.setEnabled(true);
		channel.setWeekNumber(0);
		return channel;
	}

	@Test
	void onlyTheChosenChannelsAreApproved() {
		RelayChannel seo = on(9L, "seo");
		RelayChannel relay = on(10L, "relay");
		when(channels.findByProductIdAndEnabledTrueOrderByIdAsc(5L)).thenReturn(List.of(seo, relay));

		service.approveWeek(5L, List.of("relay"));

		ArgumentCaptor<RelayBatch> captor = ArgumentCaptor.forClass(RelayBatch.class);
		verify(batches).save(captor.capture());
		assertEquals("relay", captor.getValue().getChannel().getChannelType());
		assertEquals(0, seo.getWeekNumber());
		assertEquals(1, relay.getWeekNumber());
	}

	@Test
	void anEmptyChoiceOrAChannelThatIsOffApprovesNothing() {
		when(channels.findByProductIdAndEnabledTrueOrderByIdAsc(5L)).thenReturn(List.of(on(9L, "seo")));

		assertThrows(BusinessRuleException.class, () -> service.approveWeek(5L, List.of()));
		assertThrows(BusinessRuleException.class, () -> service.approveWeek(5L, List.of("seo", "paid")));
		verify(batches, never()).save(any());
	}

	@Test
	void approveWeekIsRefusedInsideSevenDays() {
		RelayChannel channel = new RelayChannel();
		channel.setId(9L);
		channel.setProduct(product);
		channel.setChannelType("seo");
		channel.setEnabled(true);
		channel.setWeekNumber(1);
		when(channels.findByProductIdAndEnabledTrueOrderByIdAsc(5L)).thenReturn(List.of(channel));
		RelayBatch last = new RelayBatch();
		last.setApprovedAt(java.time.Instant.now().minus(java.time.Duration.ofDays(2)));
		when(batches.findFirstByChannelIdOrderByApprovedAtDesc(9L)).thenReturn(Optional.of(last));

		BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> service.approveWeek(5L));

		assertTrue(ex.getMessage().contains("already approved"));
		assertEquals(1, channel.getWeekNumber());
		verify(batches, never()).save(any());
	}

	@Test
	void withoutAPlanNothingTurnsOnOrGetsApproved() {
		when(subscriptions.findByUserIdOrderByCreatedAtDesc(7L)).thenReturn(List.of());

		assertTrue(assertThrows(BusinessRuleException.class, () -> service.turnOn(5L, "seo"))
				.getMessage().contains("Choose a plan"));
		assertThrows(BusinessRuleException.class, () -> service.approveWeek(5L));
		verify(channels, never()).saveAndFlush(any());
		verify(batches, never()).save(any());
	}

	@Test
	void turnOnPaidRequiresPinterest() {
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "pinterest", RelayServiceStatus.CONNECTED)).thenReturn(Optional.empty());
		BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> service.turnOn(5L, "paid"));
		assertTrue(ex.getMessage().toLowerCase().contains("pinterest")
				|| ex.getMessage().toLowerCase().contains("connect"));
	}

	@Test
	void pinsRefusesAnotherUsersProduct() {
		when(products.findByIdAndUserId(5L, 7L)).thenReturn(Optional.empty());

		ResourceNotFoundException ex = assertThrows(ResourceNotFoundException.class, () -> service.pins(5L));

		assertEquals("Product not found", ex.getMessage());
	}

	@Test
	void paidCanBeReapprovedAfterFailureOrPausePendingButNotWhileActiveOrStarting() {
		RelayChannel paid = on(12L, "paid");
		paid.setWeekNumber(1);
		paid.setSettingsJson("{\"campaignId\":\"c-1\",\"campaignStatus\":\"FAILED\"}");
		when(channels.findByProductIdAndEnabledTrueOrderByIdAsc(5L)).thenReturn(List.of(paid));
		RelayBatch recent = new RelayBatch();
		recent.setApprovedAt(java.time.Instant.now().minus(java.time.Duration.ofMinutes(5)));
		when(batches.findFirstByChannelIdOrderByApprovedAtDesc(12L)).thenReturn(Optional.of(recent));

		// FAILED is approvable immediately (ignores 7-day window) and sets startingAt
		service.approveWeek(5L, List.of("paid"));
		assertTrue(paid.getSettingsJson().contains("\"startingAt\""));
		assertFalse(paid.getSettingsJson().contains("\"nextApproveAt\""));

		// Recent startingAt blocks a second quick approval
		assertThrows(BusinessRuleException.class, () -> service.approveWeek(5L, List.of("paid")));

		// ACTIVE without pausePending blocks approval
		paid.setSettingsJson("{\"campaignId\":\"c-1\",\"campaignStatus\":\"ACTIVE\"}");
		assertThrows(BusinessRuleException.class, () -> service.approveWeek(5L, List.of("paid")));

		// ACTIVE WITH pausePending IS approvable (A6)
		paid.setSettingsJson("{\"campaignId\":\"c-1\",\"campaignStatus\":\"ACTIVE\",\"pausePending\":true}");
		service.approveWeek(5L, List.of("paid"));

		// hardStopped blocks approval
		paid.setSettingsJson("{\"campaignId\":\"c-1\",\"hardStopped\":true}");
		assertThrows(BusinessRuleException.class, () -> service.approveWeek(5L, List.of("paid")));
	}

	@Test
	void weekPlanReturnsNullNextApproveAtForPaidEvenAfterRecentApproval() {
		RelayChannel paid = on(12L, "paid");
		when(products.findByIdAndUserId(5L, 7L)).thenReturn(Optional.of(product));
		when(channels.findByProductIdAndEnabledTrueOrderByIdAsc(5L)).thenReturn(List.of(paid));
		RelayBatch recent = new RelayBatch();
		recent.setApprovedAt(java.time.Instant.now().minus(java.time.Duration.ofHours(1)));
		when(batches.findFirstByChannelIdOrderByApprovedAtDesc(12L)).thenReturn(Optional.of(recent));
		var weekPlanService = (com.expnai.relay.features.distribute.growth.WeekPlanService)
				org.springframework.test.util.ReflectionTestUtils.getField(service, "weekPlanService");

		service.weekPlan(5L);

		verify(weekPlanService).plan(eq(paid), eq(null));
	}

	@Test
	void turnOffSetsPausePendingOnlyWhenCampaignMayBeRunning() {
		RelayChannel failed = on(12L, "paid");
		failed.setSettingsJson("{\"campaignId\":\"c-1\",\"campaignStatus\":\"FAILED\"}");
		when(channels.findByProductIdAndChannelTypeIgnoreCase(5L, "paid")).thenReturn(Optional.of(failed));

		service.turnOff(5L, "paid");
		assertFalse(failed.getSettingsJson().contains("\"pausePending\":true"));

		RelayChannel active = on(13L, "paid");
		active.setSettingsJson("{\"campaignId\":\"c-1\",\"campaignStatus\":\"ACTIVE\"}");
		when(channels.findByProductIdAndChannelTypeIgnoreCase(5L, "paid")).thenReturn(Optional.of(active));

		service.turnOff(5L, "paid");
		assertTrue(active.getSettingsJson().contains("\"pausePending\":true"));
	}

}
