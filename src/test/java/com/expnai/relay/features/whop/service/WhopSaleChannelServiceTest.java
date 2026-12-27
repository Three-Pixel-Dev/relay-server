package com.expnai.relay.features.whop.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.domain.entity.RelayAffiliateCreator;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayOrder;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.repository.RelayAffiliateCreatorRepository;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayOrderRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.whop.client.WhopApiClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

class WhopSaleChannelServiceTest {

	private RelayOrderRepository orders;
	private RelayChannelRepository channels;
	private final RelayAffiliateCreatorRepository creators = mock(RelayAffiliateCreatorRepository.class);
	private WhopApiClient whop;
	private WhopSaleChannelService service;
	private RelayOrder sale;

	@BeforeEach
	void setUp() {
		orders = mock(RelayOrderRepository.class);
		channels = mock(RelayChannelRepository.class);
		whop = mock(WhopApiClient.class);
		RelayWhopProductRepository whopProducts = mock(RelayWhopProductRepository.class);
		RelayServiceConnectionRepository connections = mock(RelayServiceConnectionRepository.class);
		CredentialEncryptionService encryption = mock(CredentialEncryptionService.class);
		service = new WhopSaleChannelService(orders, channels, whopProducts, connections, encryption, whop,
				new TransactionTemplate(mock(PlatformTransactionManager.class)), Runnable::run,
				creators);

		RelayUser user = new RelayUser();
		user.setId(3L);
		RelayProduct product = new RelayProduct();
		product.setId(5L);
		product.setUser(user);
		RelayWhopProduct listing = new RelayWhopProduct();
		listing.setProduct(product);
		listing.setExternalCompanyId("biz_1");
		when(whopProducts.findByProductId(5L)).thenReturn(Optional.of(listing));
		RelayServiceConnection connection = new RelayServiceConnection();
		connection.setEncryptedCredential("enc");
		when(encryption.decrypt("enc")).thenReturn("key");
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(any(), any(), any()))
				.thenReturn(Optional.of(connection));
		sale = new RelayOrder();
		sale.setId(11L);
		sale.setSource("whop");
		sale.setExternalId("pay_1");
		when(orders.findAllById(any())).thenReturn(List.of(sale));
		when(whop.canReadAffiliates("key", "biz_1")).thenReturn(true);
	}

	private static JsonNode json(String text) {
		try {
			return new ObjectMapper().readTree(text);
		}
		catch (Exception ex) {
			throw new IllegalStateException(ex);
		}
	}

	private void paid(String payment, String membership) {
		when(whop.retrievePayment("key", "pay_1")).thenReturn(json(payment));
		when(whop.retrieveMembership("key", "mem_1")).thenReturn(json(membership));
		service.resolveLater(5L, List.of(sale));
	}

	@Test
	void theLinksOwnNameSaysTheChannel() {
		assertEquals("relay", service.linkChannel(5L, json("{\"metadata\":{\"relay_channel\":\"relay\"}}")));
		assertEquals(null, service.linkChannel(5L, json("{\"metadata\":{\"relay_channel\":\"other\"}}")));
		assertEquals(null, service.linkChannel(5L, json("{\"metadata\":null}")));
	}

	@Test
	void theLinksIdSaysTheChannelWhenTheNameIsMissing() {
		RelayChannel pinterest = new RelayChannel();
		pinterest.setChannelType("pinterest");
		pinterest.setWhopCheckoutId("ch_9");
		when(channels.findByProductIdOrderByIdAsc(5L)).thenReturn(List.of(new RelayChannel(), pinterest));

		assertEquals("pinterest", service.linkChannel(5L, json("{\"checkout_configuration_id\":\"ch_9\"}")));
		assertEquals(null, service.linkChannel(5L, json("{\"checkout_configuration_id\":\"ch_0\"}")));
	}

	@Test
	void aCreatorsLinkGivesTheSaleToThatCreator() {
		RelayAffiliateCreator anna = new RelayAffiliateCreator();
		anna.setId(8L);
		when(creators.findByIdAndProductId(8L, 5L)).thenReturn(Optional.of(anna));
		String payment = "{\"metadata\":{\"relay_channel\":\"affiliates\",\"relay_creator\":\"8\"}}";

		assertEquals("affiliates", service.linkChannel(5L, json(payment)));
		assertEquals(8L, service.linkCreator(5L, json(payment)));
		paid(payment, "{}");
		verify(orders).saveSaleChannel(11L, "affiliates");
		verify(orders).saveAffiliateCreator(11L, 8L);
	}

	@Test
	void aCreatorIsFoundByTheCheckoutWhenTheNameIsMissing() {
		RelayAffiliateCreator anna = new RelayAffiliateCreator();
		anna.setId(8L);
		when(creators.findFirstByProductIdAndWhopCheckoutId(5L, "ch_8")).thenReturn(Optional.of(anna));

		assertEquals(8L, service.linkCreator(5L, json("{\"checkout_configuration_id\":\"ch_8\"}")));
	}

	@Test
	void anotherProductsCreatorOrARubbishIdIsNotCredited() {
		assertEquals(null, service.linkCreator(5L, json("{\"metadata\":{\"relay_creator\":\"8\"}}")));
		assertEquals(null, service.linkCreator(5L, json("{\"metadata\":{\"relay_creator\":\"x\"}}")));
		assertEquals(null, service.linkChannel(5L,
				json("{\"metadata\":{\"relay_channel\":\"affiliates\",\"relay_creator\":\"8\"}}")));
	}

	@Test
	void anAffiliatesSaleGoesToAffiliates() {
		paid("{\"membership_id\":\"mem_1\"}", "{\"affiliate\":{\"commission_source\":\"global\"}}");
		verify(orders).saveSaleChannel(11L, "affiliates");
	}

	@Test
	void whopsOwnMarketplaceAndPlainSalesGoToMarketplaceSearch() {
		paid("{\"membership_id\":\"mem_1\"}", "{\"affiliate\":{\"commission_source\":\"marketplace\"}}");
		verify(orders).saveSaleChannel(11L, "seo");
	}

	@Test
	void aSaleWithoutAnAffiliateGoesToMarketplaceSearch() {
		paid("{\"membership_id\":\"mem_1\"}", "{\"affiliate\":null}");
		verify(orders).saveSaleChannel(11L, "seo");
	}

	@Test
	void aKeyThatCannotSeeAffiliatesLeavesTheSaleOpenAndIsNotAskedAgainAtOnce() {
		when(whop.canReadAffiliates("key", "biz_1")).thenReturn(false);
		paid("{\"membership_id\":\"mem_1\"}", "{\"affiliate\":null}");
		service.resolveLater(5L, List.of(sale));

		verify(orders, never()).saveSaleChannel(anyLong(), anyString());
		verify(whop).retrievePayment("key", "pay_1");
	}
}
