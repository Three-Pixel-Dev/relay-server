package com.expnai.relay.features.whop.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.domain.entity.RelayOrder;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayListingRepository;
import com.expnai.relay.domain.repository.RelayOrderRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.product.dto.response.RelayProductResponse;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.MetricsDto;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.OrderDto;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PromoteStateDto;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PublishStateDto;
import com.expnai.relay.features.whop.client.WhopApiClient;
import com.fasterxml.jackson.databind.ObjectMapper;

class RelayWhopCommerceReaderTest {

	@Test
	void netRevenueSumsRecordedPayouts() {
		assertEquals(1.14, RelayWhopCommerceReader.netRevenue(List.of(order("1.00", "0.57"), order("1.00", "0.57"))));
	}

	@Test
	void netRevenueStaysUnknownWhenAnyPayoutIsMissing() {
		assertNull(RelayWhopCommerceReader.netRevenue(List.of(order("1.00", "0.57"), order("1.00", null))));
	}

	@Test
	void enrichExposesGrossAndNet() {
		RelayWhopProductRepository whopProducts = mock(RelayWhopProductRepository.class);
		RelayOrderRepository orders = mock(RelayOrderRepository.class);
		when(whopProducts.findByProductId(9L)).thenReturn(Optional.empty());
		when(orders.findByProductIdOrderByOrderedAtDesc(9L)).thenReturn(List.of(order("1.00", "0.57")));
		RelayWhopCommerceReader reader = new RelayWhopCommerceReader(whopProducts, mock(RelayListingRepository.class), orders);

		RelayProductResponse out = reader.enrich(baseResponse(), 9L);

		assertEquals(1, out.metrics().sales());
		assertEquals(1.0, out.metrics().revenue());
		assertEquals(0.57, out.metrics().netRevenue());
		OrderDto order = (OrderDto) out.orders().get(0);
		assertEquals(1.0, order.amt());
		assertEquals(0.57, order.net());
	}

	@Test
	void backfillProductRouteDecryptsCredentialWithCredentialEncryptionService() throws Exception {
		CredentialEncryptionService crypto = new CredentialEncryptionService("test-credential-secret");
		RelayWhopProductRepository whopRepo = mock(RelayWhopProductRepository.class);
		RelayServiceConnectionRepository connRepo = mock(RelayServiceConnectionRepository.class);
		WhopApiClient api = mock(WhopApiClient.class);
		PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);

		RelayUser user = new RelayUser();
		user.setId(7L);
		RelayProduct product = new RelayProduct();
		product.setUser(user);
		RelayWhopProduct whop = new RelayWhopProduct();
		whop.setId(3L);
		whop.setProduct(product);
		whop.setExternalProductId("prod_1");
		whop.setDeliveryToken("tok123");
		when(whopRepo.findById(3L)).thenReturn(Optional.of(whop));
		RelayServiceConnection conn = new RelayServiceConnection();
		conn.setEncryptedCredential(crypto.encrypt("whop-key"));
		when(connRepo.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "whop", RelayServiceStatus.CONNECTED)).thenReturn(Optional.of(conn));
		when(api.findProductById("whop-key", "prod_1"))
				.thenReturn(Optional.of(new WhopApiClient.WhopProduct("prod_1",
						"vinn-s-shop/the-borderless-wedding-gift-guide")));

		RelayWhopCommerceReader reader = new RelayWhopCommerceReader(
				whopRepo, mock(RelayListingRepository.class), mock(RelayOrderRepository.class));
		ReflectionTestUtils.setField(reader, "connectionRepository", connRepo);
		ReflectionTestUtils.setField(reader, "credentialEncryptionService", crypto);
		ReflectionTestUtils.setField(reader, "whopApiClient", api);
		ReflectionTestUtils.setField(reader, "transactionTemplate", new TransactionTemplate(txManager));

		java.lang.reflect.Method backfill = RelayWhopCommerceReader.class
				.getDeclaredMethod("backfillProductRoute", Long.class);
		backfill.setAccessible(true);
		backfill.invoke(reader, 3L);

		verify(api).findProductById(eq("whop-key"), eq("prod_1"));
		assertEquals("vinn-s-shop/the-borderless-wedding-gift-guide", whop.getProductRoute());
		verify(whopRepo).save(whop);
	}

	private static RelayOrder order(String gross, String net) {
		RelayOrder order = new RelayOrder();
		order.setAmount(new BigDecimal(gross));
		order.setNetAmount(net == null ? null : new BigDecimal(net));
		order.setSource("whop");
		order.setOrderedAt(Instant.parse("2026-12-17T10:00:00Z"));
		return order;
	}

	private static RelayProductResponse baseResponse() {
		return new RelayProductResponse(
				"9", "n", "", "guided", false, "", "", null, List.of(), null, null, List.of(), List.of(), null, null, null, java.util.Map.of(),
				List.of(), 0, null, null, null, List.of(), "distribute", 7, List.of(), List.of(),
				new PublishStateDto(List.of(), java.util.Map.of(), java.util.Map.of(), null, "todo", null),
				java.util.Map.of(),
				new PromoteStateDto(List.of(), "todo", false),
				new MetricsDto(0, 0.0, 0, 0),
				BigDecimal.ZERO, null, true, null, null, null, false, "t", "t");
	}
}
