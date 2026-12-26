package com.expnai.relay.features.whop.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.whop.client.WhopApiClient;
import com.expnai.relay.features.whop.client.WhopApiClient.WhopCheckout;

class WhopChannelCheckoutServiceTest {

	private static final String ORDINARY = "https://whop.com/checkout/plan_1";
	private static final String OWN = "https://whop.com/checkout/ch_1";

	private RelayChannelRepository channels;
	private WhopApiClient whop;
	private WhopChannelCheckoutService service;
	private RelayChannel channel;
	private RelayWhopProduct listing;

	@BeforeEach
	void setUp() {
		channels = mock(RelayChannelRepository.class);
		whop = mock(WhopApiClient.class);
		RelayWhopProductRepository whopProducts = mock(RelayWhopProductRepository.class);
		RelayServiceConnectionRepository connections = mock(RelayServiceConnectionRepository.class);
		CredentialEncryptionService encryption = mock(CredentialEncryptionService.class);
		service = new WhopChannelCheckoutService(channels, whopProducts, connections, encryption, whop);
		ReflectionTestUtils.setField(service, "publicApiUrl", "https://api.test/");

		RelayUser user = new RelayUser();
		user.setId(3L);
		RelayProduct product = new RelayProduct();
		product.setId(5L);
		product.setUser(user);
		channel = new RelayChannel();
		channel.setId(8L);
		channel.setChannelType("relay");
		channel.setEnabled(true);
		channel.setProduct(product);
		listing = new RelayWhopProduct();
		listing.setProduct(product);
		listing.setCheckoutUrl(ORDINARY);
		listing.setExternalPlanId("plan_1");
		listing.setExternalCompanyId("biz_1");
		listing.setDeliveryToken("tok");
		when(whopProducts.findByProductId(5L)).thenReturn(Optional.of(listing));
		RelayServiceConnection connection = new RelayServiceConnection();
		connection.setEncryptedCredential("enc");
		when(encryption.decrypt("enc")).thenReturn("key");
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(any(), any(), any()))
				.thenReturn(Optional.of(connection));
	}

	@Test
	void makesTheChannelsOwnLinkAndKeepsIt() {
		when(whop.createCheckout("key", "biz_1", "plan_1", "https://api.test/api/public/deliveries/tok",
				Map.of("relay_channel", "relay"))).thenReturn(new WhopCheckout("ch_1", OWN));

		assertEquals(OWN, service.checkoutUrl(channel));
		verify(channels).saveWhopCheckout(8L, OWN, "ch_1", "plan_1");
	}

	@Test
	void usesTheSavedLinkUntilTheProductGetsANewPlan() {
		channel.setWhopCheckoutUrl(OWN);
		channel.setWhopCheckoutPlanId("plan_1");
		assertEquals(OWN, service.checkoutUrl(channel));
		verify(whop, never()).createCheckout(any(), any(), any(), any(), any());

		listing.setExternalPlanId("plan_2");
		when(whop.createCheckout(any(), any(), any(), any(), any()))
				.thenReturn(new WhopCheckout("ch_2", "https://whop.com/checkout/ch_2"));
		assertEquals("https://whop.com/checkout/ch_2", service.checkoutUrl(channel));
	}

	@Test
	void whenWhopRefusesTheBuyerStillReachesTheCheckout() {
		when(whop.createCheckout(any(), any(), any(), any(), any())).thenThrow(new BusinessRuleException("no"));

		assertEquals(ORDINARY, service.checkoutUrl(channel));
		assertEquals(ORDINARY, service.checkoutUrl(channel));
		verify(whop, times(1)).createCheckout(any(), any(), any(), any(), any());
	}

	@Test
	void marketplaceAndTurnedOffChannelsUseTheOrdinaryCheckout() {
		channel.setChannelType("seo");
		assertEquals(ORDINARY, service.checkoutUrl(channel));
		channel.setChannelType("relay");
		channel.setEnabled(false);
		assertEquals(ORDINARY, service.checkoutUrl(channel));
		verify(whop, never()).createCheckout(any(), any(), any(), any(), any());
	}
}
