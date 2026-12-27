package com.expnai.relay.features.distribute.affiliate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.LongStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.exception.BadGatewayException;
import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.exception.ResourceNotFoundException;
import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.domain.entity.RelayAffiliateCreator;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelaySubscription;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.enums.AffiliateLinkStatus;
import com.expnai.relay.domain.repository.RelayAffiliateCreatorRepository;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayOrderRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelaySubscriptionRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.distribute.growth.DistributeEventService;
import com.expnai.relay.features.distribute.growth.DistributeLinks;
import com.expnai.relay.features.whop.client.WhopApiClient;
import com.expnai.relay.features.whop.client.WhopApiClient.WhopAffiliate;
import com.expnai.relay.features.whop.client.WhopApiClient.WhopCheckout;
import com.expnai.relay.features.whop.service.WhopChannelCheckoutService;

class AffiliateCreatorServiceTest {

	private final RelayProductRepository products = mock(RelayProductRepository.class);
	private final RelayChannelRepository channels = mock(RelayChannelRepository.class);
	private final RelayAffiliateCreatorRepository creators = mock(RelayAffiliateCreatorRepository.class);
	private final RelayOrderRepository orders = mock(RelayOrderRepository.class);
	private final RelayWhopProductRepository whopProducts = mock(RelayWhopProductRepository.class);
	private final RelayServiceConnectionRepository connections = mock(RelayServiceConnectionRepository.class);
	private final CredentialEncryptionService encryption = mock(CredentialEncryptionService.class);
	private final WhopApiClient whop = mock(WhopApiClient.class);
	private final DistributeEventService events = mock(DistributeEventService.class);
	private final AffiliateCreatorSearch search = mock(AffiliateCreatorSearch.class);
	private final RelaySubscriptionRepository subscriptions = mock(RelaySubscriptionRepository.class);
	private final AffiliateCreatorService service = new AffiliateCreatorService(products, channels, creators, orders,
			whopProducts, connections, encryption, whop, mock(WhopChannelCheckoutService.class),
			search, events, new DistributeLinks("https://web.test", "https://api.test"),
			new TransactionTemplate(mock(PlatformTransactionManager.class)),
			new com.expnai.relay.features.subscription.service.SubscriptionAccessService(subscriptions));

	private final RelayChannel channel = new RelayChannel();
	private final RelayWhopProduct listing = new RelayWhopProduct();
	private final RelayAffiliateCreator anna = creator(8L);

	private static RelayAffiliateCreator creator(Long id) {
		RelayAffiliateCreator creator = new RelayAffiliateCreator();
		creator.setId(id);
		creator.setProductId(5L);
		creator.setName("Anna");
		creator.setHandle("@anna");
		creator.setEmail("anna@mail.com");
		creator.setLinkToken("tok" + id);
		return creator;
	}

	@BeforeEach
	void setUp() {
		RelayUser user = new RelayUser();
		user.setId(3L);
		RelayProduct product = new RelayProduct();
		product.setId(5L);
		product.setUser(user);
		channel.setId(9L);
		channel.setProduct(product);
		channel.setEnabled(true);
		listing.setProduct(product);
		listing.setExternalCompanyId("biz_1");
		listing.setExternalPlanId("plan_1");
		listing.setCheckoutUrl("https://whop.com/checkout/plan_1");
		RelayServiceConnection connection = new RelayServiceConnection();
		connection.setEncryptedCredential("enc");
		when(encryption.decrypt("enc")).thenReturn("key");
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(any(), any(), any()))
				.thenReturn(Optional.of(connection));
		when(products.findByIdAndUserId(5L, 3L)).thenReturn(Optional.of(product));
		when(products.findByIdAndUserIdForUpdate(5L, 3L)).thenReturn(Optional.of(product));
		var active = new RelaySubscription();
		active.setStatus(com.expnai.relay.domain.enums.RelaySubscriptionStatus.ACTIVE);
		when(subscriptions.findByUserIdOrderByCreatedAtDesc(3L)).thenReturn(List.of(active));
		when(search.start(channel)).thenReturn(true);
		when(channels.findByProductIdAndChannelTypeIgnoreCase(5L, "affiliates")).thenReturn(Optional.of(channel));
		when(whopProducts.findByProductId(5L)).thenReturn(Optional.of(listing));
		when(creators.findByIdAndProductId(8L, 5L)).thenReturn(Optional.of(anna));
		when(creators.findByLinkToken("tok8")).thenReturn(Optional.of(anna));
		when(whop.createCheckout(any(), any(), any(), any(), any(), any()))
				.thenReturn(new WhopCheckout("ch_8", "https://whop.com/c/8"));
	}

	private void ready() {
		anna.setLinkStatus(AffiliateLinkStatus.READY);
		anna.setWhopUsername("annaw");
		anna.setWhopCheckoutUrl("https://whop.com/c/8");
		anna.setWhopCheckoutPlanId("plan_1");
	}

	@Test
	void aCreatorWithAWhopAccountGetsALinkThatNamesThem() {
		when(whop.createAffiliate("key", "biz_1", "anna@mail.com"))
				.thenReturn(Optional.of(new WhopAffiliate("aff_1", "annaw")));

		service.createLink(3L, 5L, 8L);

		verify(whop).createCheckout("key", "biz_1", "plan_1", null,
				Map.of("relay_channel", "affiliates", "relay_creator", "8"), "annaw");
		verify(creators).saveLink(8L, "annaw", "https://whop.com/c/8", "ch_8", "plan_1");
	}

	@Test
	void aCreatorWithoutAWhopAccountStillGetsACountedLink() {
		anna.setLinkStatus(AffiliateLinkStatus.NO_ACCOUNT);
		when(whop.createAffiliate(any(), any(), any())).thenReturn(Optional.empty());

		service.createLink(3L, 5L, 8L);

		verify(whop).createCheckout("key", "biz_1", "plan_1", null,
				Map.of("relay_channel", "affiliates", "relay_creator", "8"), null);
		verify(creators).saveLink(8L, null, "https://whop.com/c/8", "ch_8", "plan_1");
	}

	@Test
	void theListSaysWhoWhopPays() {
		ready();
		assertTrue(service.createLink(3L, 5L, 8L).whopPays());
		anna.setWhopUsername(null);
		assertEquals(false, service.createLink(3L, 5L, 8L).whopPays());
	}

	@Test
	void withoutAWhopNameAFailedRenewalOpensTheOrdinaryCheckout() {
		ready();
		anna.setWhopUsername(null);
		listing.setExternalPlanId("plan_2");
		when(whop.createCheckout(any(), any(), eq("plan_2"), any(), any(), any()))
				.thenThrow(new BadGatewayException("down"));
		assertEquals("https://whop.com/checkout/plan_1", service.open("tok8").getHeaders().getLocation().toString());
	}

	@Test
	void aRefusedKeyOrAFaultMakesNoLink() {
		when(whop.createAffiliate(any(), any(), any())).thenThrow(new BusinessRuleException("rejected"));
		assertTrue(assertThrows(BusinessRuleException.class, () -> service.createLink(3L, 5L, 8L))
				.getMessage().contains("affiliate:create"));

		WhopApiClient down = whop;
		org.mockito.Mockito.doThrow(new BadGatewayException("down")).when(down).createAffiliate(any(), any(), any());
		assertThrows(BadGatewayException.class, () -> service.createLink(3L, 5L, 8L));

		verify(creators, never()).saveLink(anyLong(), any(), any(), any(), any());
	}

	@Test
	void anAccountWithoutAUsernameGetsALinkTheSellerPaysFor() {
		when(whop.createAffiliate(any(), any(), any())).thenReturn(Optional.of(new WhopAffiliate("aff_1", null)));
		service.createLink(3L, 5L, 8L);
		verify(creators).saveLink(8L, null, "https://whop.com/c/8", "ch_8", "plan_1");
	}

	@Test
	void aReadyLinkIsNotMadeTwice() {
		ready();
		anna.setClicks(4);
		assertEquals(4, service.createLink(3L, 5L, 8L).clicks());
		assertEquals("https://api.test/api/go/a/tok8", service.createLink(3L, 5L, 8L).link());
		verify(whop, never()).createAffiliate(any(), any(), any());
	}

	@Test
	void onlyTheOwnerWithTheChannelOnMayMakeALink() {
		assertThrows(ResourceNotFoundException.class, () -> service.createLink(4L, 5L, 8L));
		channel.setEnabled(false);
		assertThrows(BusinessRuleException.class, () -> service.createLink(3L, 5L, 8L));
		verify(whop, never()).createAffiliate(any(), any(), any());
	}

	@Test
	void openingTheLinkCountsTheClickAndGoesToTheCreatorsCheckout() {
		ready();
		var response = service.open("tok8");

		assertEquals(HttpStatus.FOUND, response.getStatusCode());
		assertEquals("https://whop.com/c/8", response.getHeaders().getLocation().toString());
		verify(creators).incrementClicks(8L);
		verify(channels).incrementClicks(9L);
		verify(events).record(5L, "affiliates", "click");
	}

	@Test
	void whenAffiliatesIsOffTheLinkOpensTheOrdinaryCheckoutWithoutCounting() {
		ready();
		channel.setEnabled(false);

		assertEquals("https://whop.com/checkout/plan_1", service.open("tok8").getHeaders().getLocation().toString());

		verify(creators, never()).incrementClicks(anyLong());
		verify(events, never()).record(any(), any(), any());
	}

	@Test
	void aNewPricePlanGetsANewCheckoutAndAFailureStillNamesTheCreator() {
		ready();
		listing.setExternalPlanId("plan_2");
		when(whop.createCheckout(any(), any(), eq("plan_2"), any(), any(), eq("annaw")))
				.thenThrow(new BadGatewayException("down"));
		assertEquals("https://whop.com/checkout/plan_1?a=annaw",
				service.open("tok8").getHeaders().getLocation().toString());
		service.open("tok8");
		verify(whop).createCheckout(any(), any(), eq("plan_2"), any(), any(), eq("annaw"));
	}

	@Test
	void anUnknownOrUnfinishedLinkIsNotFound() {
		assertEquals(HttpStatus.NOT_FOUND, service.open("nope").getStatusCode());
		assertEquals(HttpStatus.NOT_FOUND, service.open("tok8").getStatusCode());
	}

	@Test
	void findMoreStartsOneSearch() {
		service.findMore(3L, 5L);
		verify(channels).save(channel);
		verify(search).fillAsync(9L);
	}

	@Test
	void findMoreIsRefusedWhileSearchingWhenFullOffWithoutAPlanOrForAnotherUser() {
		assertThrows(ResourceNotFoundException.class, () -> service.findMore(4L, 5L));

		when(search.isRunning(channel)).thenReturn(true);
		assertThrows(BusinessRuleException.class, () -> service.findMore(3L, 5L));
		when(search.isRunning(channel)).thenReturn(false);

		when(search.isFull(5L)).thenReturn(true);
		assertThrows(BusinessRuleException.class, () -> service.findMore(3L, 5L));
		when(search.isFull(5L)).thenReturn(false);

		when(search.start(channel)).thenReturn(false);
		assertThrows(BusinessRuleException.class, () -> service.findMore(3L, 5L));
		when(search.start(channel)).thenReturn(true);

		channel.setEnabled(false);
		assertThrows(BusinessRuleException.class, () -> service.findMore(3L, 5L));
		channel.setEnabled(true);

		when(subscriptions.findByUserIdOrderByCreatedAtDesc(any())).thenReturn(List.of());
		assertThrows(BusinessRuleException.class, () -> service.findMore(3L, 5L));

		verify(search, never()).fillAsync(any());
	}

	@Test
	void ownCreatorsAreAddedOnceInTheOrderTyped() {
		anna.setPlatform("instagram");
		when(creators.findByProductId(5L)).thenReturn(List.of(anna));

		AddedAffiliateCreators result = service.add(3L, 5L, List.of(
				entry("Sara Lim", " Sara@Mail.com ", "instagram.com/saracooks/"),
				entry("Again", "sara@mail.com", null),
				entry("Known email", "ANNA@mail.com", ""),
				entry("Known page", "other@mail.com", "https://www.instagram.com/Anna?hl=en"),
				entry("", "ben@mail.com", null)));

		assertEquals(new AddedAffiliateCreators(2, 3), result);
		@SuppressWarnings("unchecked")
		ArgumentCaptor<List<RelayAffiliateCreator>> saved = ArgumentCaptor.forClass(List.class);
		verify(creators).saveAll(saved.capture());
		RelayAffiliateCreator ben = saved.getValue().get(0);
		RelayAffiliateCreator sara = saved.getValue().get(1);
		assertEquals("ben@mail.com", ben.getName());
		assertEquals("", ben.getHandle());
		assertNull(ben.getUrl());
		assertEquals("sara@mail.com", sara.getEmail());
		assertEquals("@saracooks", sara.getHandle());
		assertEquals("https://instagram.com/saracooks/", sara.getUrl());
		assertEquals(12, sara.getLinkToken().length());
	}

	@Test
	void aLinkNamesACreatorOnlyWhenItIsTheirPage() {
		assertEquals("@annacooks", CreatorLink.of("https://youtube.com/@annacooks/videos").handle());
		assertEquals("@UC123", CreatorLink.of("youtube.com/channel/UC123").handle());
		assertEquals("", CreatorLink.of("https://youtu.be/abc").handle());
		assertEquals("youtube", CreatorLink.of("https://youtu.be/abc").platform());
		assertEquals("", CreatorLink.of("instagram.com/p/abc").handle());
		assertEquals("@pat", CreatorLink.of("instagram.com/pat").handle());
	}

	@Test
	void ownCreatorsNeedThePlanTheChannelAndTheOwner() {
		List<AddAffiliateCreatorsRequest.Entry> sara = List.of(entry("Sara", "sara@mail.com", null));
		assertThrows(ResourceNotFoundException.class, () -> service.add(4L, 5L, sara));
		channel.setEnabled(false);
		assertThrows(BusinessRuleException.class, () -> service.add(3L, 5L, sara));
		channel.setEnabled(true);
		when(subscriptions.findByUserIdOrderByCreatedAtDesc(any())).thenReturn(List.of());
		assertThrows(BusinessRuleException.class, () -> service.add(3L, 5L, sara));
		verify(creators, never()).saveAll(any());
	}

	private static AddAffiliateCreatorsRequest.Entry entry(String name, String email, String link) {
		return new AddAffiliateCreatorsRequest.Entry(name, email, link);
	}

	@Test
	void theListPagesAndEscapesTheSearch() {
		when(creators.search(eq(5L), anyString(), eq(Long.MAX_VALUE), any()))
				.thenReturn(LongStream.of(12, 11, 10).mapToObj(AffiliateCreatorServiceTest::creator).toList());
		RelayOrderRepository.CreatorSales sales = mock(RelayOrderRepository.CreatorSales.class);
		when(sales.getCreatorId()).thenReturn(11L);
		when(sales.getSales()).thenReturn(2L);
		when(orders.salesPerCreator(List.of(12L, 11L))).thenReturn(List.of(sales));

		AffiliateCreatorPage page = service.list(3L, 5L, " 50%_A! ", null, 2);

		verify(creators).search(eq(5L), eq("%50!%!_a!!%"), eq(Long.MAX_VALUE), any());
		assertEquals(2, page.items().size());
		assertEquals(11L, page.next());
		assertEquals(2, page.items().get(1).sales());
		assertNull(page.items().get(0).link());
		assertThrows(ResourceNotFoundException.class, () -> service.list(4L, 5L, null, null, 2));
	}
}
