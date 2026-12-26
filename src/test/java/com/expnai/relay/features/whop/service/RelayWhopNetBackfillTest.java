package com.expnai.relay.features.whop.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.domain.entity.RelayOrder;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayOrderRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.features.whop.client.WhopApiClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

class RelayWhopNetBackfillTest {

	@Test
	void fillDecryptsCredentialWithCredentialEncryptionService() throws Exception {
		CredentialEncryptionService crypto = new CredentialEncryptionService("test-credential-secret");
		RelayOrderRepository orderRepo = mock(RelayOrderRepository.class);
		RelayServiceConnectionRepository connRepo = mock(RelayServiceConnectionRepository.class);
		WhopApiClient api = mock(WhopApiClient.class);
		PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);

		RelayUser user = new RelayUser();
		user.setId(7L);
		RelayProduct product = new RelayProduct();
		product.setUser(user);
		RelayOrder order = new RelayOrder();
		order.setId(42L);
		order.setProduct(product);
		order.setExternalId("pay_1");
		order.setSource("whop");
		order.setAmount(new BigDecimal("10.00"));
		RelayServiceConnection conn = new RelayServiceConnection();
		conn.setEncryptedCredential(crypto.encrypt("whop-key"));
		when(connRepo.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "whop", RelayServiceStatus.CONNECTED)).thenReturn(Optional.of(conn));
		JsonNode payment = new ObjectMapper().readTree(
				"{\"amount_after_fees\":{\"amount\":\"8.57\",\"currency\":\"usd\"}}");
		when(api.retrievePayment("whop-key", "pay_1")).thenReturn(payment);
		RelayOrder stored = new RelayOrder();
		stored.setId(42L);
		when(orderRepo.findById(42L)).thenReturn(Optional.of(stored));

		RelayWhopNetBackfill backfill = new RelayWhopNetBackfill(
				orderRepo, connRepo, crypto, api, txManager);
		backfill.fill(List.of(order));

		verify(api).retrievePayment(eq("whop-key"), eq("pay_1"));
		assertEquals(new BigDecimal("8.57"), order.getNetAmount());
		assertEquals(new BigDecimal("8.57"), stored.getNetAmount());
		verify(orderRepo).save(stored);
	}
}
