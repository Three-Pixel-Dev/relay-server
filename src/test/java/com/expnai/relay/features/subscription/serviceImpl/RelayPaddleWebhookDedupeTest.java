package com.expnai.relay.features.subscription.serviceImpl;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.expnai.relay.domain.repository.RelaySubscriptionRepository;
import com.expnai.relay.features.subscription.payment.RelayPaddleCheckoutService;
import com.fasterxml.jackson.databind.ObjectMapper;

@ExtendWith(MockitoExtension.class)
class RelayPaddleWebhookDedupeTest {

	@Mock
	private RelaySubscriptionRepository subscriptions;

	@Mock
	private RelayPaddleCheckoutService paddle;

	@InjectMocks
	private RelaySubscriptionServiceImpl service;

	@Test
	void subscriptionActivatedDoesNotStoreThePurchaseAgain() throws Exception {
		var mapper = new ObjectMapper();
		var event = mapper.readTree("{\"event_type\":\"subscription.activated\",\"data\":{\"id\":\"sub_01abc\"}}");
		when(paddle.parseAndVerifyWebhook("body", "signature")).thenReturn(event);

		service.handlePaddleWebhook("body", "signature");

		verifyNoInteractions(subscriptions);
	}
}
