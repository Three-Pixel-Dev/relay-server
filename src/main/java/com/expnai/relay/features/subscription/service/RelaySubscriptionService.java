package com.expnai.relay.features.subscription.service;

import java.util.List;
import java.util.Map;

import com.expnai.relay.common.service.BaseService;
import com.expnai.relay.common.web.ApiResponse;
import com.expnai.relay.features.subscription.dto.request.RelayConfirmCheckoutRequest;
import com.expnai.relay.features.subscription.dto.request.RelaySubscribeRequest;
import com.expnai.relay.features.subscription.dto.response.RelayBillingMessageResponse;
import com.expnai.relay.features.subscription.dto.response.RelayCheckoutSessionResponse;
import com.expnai.relay.features.subscription.dto.response.RelayPaymentProvidersResponse;
import com.expnai.relay.features.subscription.dto.response.RelayPlanResponse;
import com.expnai.relay.features.subscription.dto.response.RelaySubscriptionResponse;

public interface RelaySubscriptionService
		extends BaseService<RelaySubscriptionResponse, RelaySubscribeRequest, RelaySubscribeRequest> {

	ApiResponse<List<RelayPlanResponse>> listPlans();

	ApiResponse<RelayPaymentProvidersResponse> listPaymentProviders();

	ApiResponse<RelaySubscriptionResponse> current();

	/** Dev fallback when no payment provider is configured — activates immediately. */
	ApiResponse<RelaySubscriptionResponse> subscribe(RelaySubscribeRequest request);

	/** Create checkout via Stripe or Paddle (strategy factory; client may override provider). */
	ApiResponse<RelayCheckoutSessionResponse> createCheckout(RelaySubscribeRequest request);

	/** Confirm a paid checkout (Stripe session or Paddle transaction). */
	ApiResponse<RelaySubscriptionResponse> confirmCheckout(RelayConfirmCheckoutRequest request);

	/** Stripe webhook handler (checkout.session.completed). */
	ApiResponse<Map<String, Object>> handleStripeWebhook(String rawBody, String stripeSignature);

	/** Paddle webhook handler (transaction.completed / subscription.activated). */
	ApiResponse<Map<String, Object>> handlePaddleWebhook(String rawBody, String paddleSignature);

	ApiResponse<RelaySubscriptionResponse> cancelAtPeriodEnd();

	ApiResponse<RelaySubscriptionResponse> resume();

	ApiResponse<List<RelaySubscriptionResponse>> history();

	ApiResponse<RelayBillingMessageResponse> billingPortal();
}
