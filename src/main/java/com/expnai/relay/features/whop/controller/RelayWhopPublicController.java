package com.expnai.relay.features.whop.controller;

import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.expnai.relay.features.whop.service.RelayWhopDeliveryService;
import com.expnai.relay.features.whop.service.RelayWhopWebhookService;
import com.expnai.relay.features.whop.service.WhopBuyerSessionService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/** Unauthenticated endpoints called by Whop (webhooks) and followed by buyers (OAuth-verified downloads). */
@RestController
@RequiredArgsConstructor
@Tag(name = "Whop")
@RequestMapping("/api")
public class RelayWhopPublicController {

	private final RelayWhopWebhookService webhookService;
	private final RelayWhopDeliveryService deliveryService;

	@PostMapping("/webhooks/whop/{token}")
	@Operation(summary = "Whop webhook receiver (signature verified per connection)")
	public ResponseEntity<Void> webhook(
			@PathVariable String token,
			@RequestHeader(value = "webhook-id", required = false) String webhookId,
			@RequestHeader(value = "webhook-timestamp", required = false) String timestamp,
			@RequestHeader(value = "webhook-signature", required = false) String signature,
			@RequestBody String body) {
		webhookService.handle(token, webhookId, timestamp, signature, body);
		return ResponseEntity.ok().build();
	}

	@GetMapping("/public/deliveries/oauth/callback")
	@Operation(summary = "Whop OAuth 2.1 callback for standalone buyer identity verification")
	public ResponseEntity<String> buyerOAuthCallback(
			@RequestParam(value = "code", required = false) String code,
			@RequestParam(value = "state", required = false) String state,
			@RequestParam(value = "error", required = false) String error,
			@CookieValue(value = WhopBuyerSessionService.OAUTH_COOKIE_NAME, required = false) String oauthStateCookie) {
		return deliveryService.completeBuyerAuth(code, state, error, oauthStateCookie);
	}

	@GetMapping("/public/deliveries/{token}")
	@Operation(summary = "Buyer verification and download page shown after Whop checkout (supports legacy links)")
	public ResponseEntity<String> deliveryPage(
			@PathVariable String token,
			@CookieValue(value = WhopBuyerSessionService.SESSION_COOKIE_NAME, required = false) String buyerSessionCookie) {
		return deliveryService.page(token, buyerSessionCookie);
	}

	@GetMapping("/public/deliveries/{token}/auth/start")
	@Operation(summary = "Start Whop OAuth 2.1 PKCE sign-in for a buyer delivery link")
	public ResponseEntity<String> startBuyerAuth(@PathVariable String token) {
		return deliveryService.startBuyerAuth(token);
	}

	@GetMapping("/public/deliveries/{token}/logout")
	@Operation(summary = "Clear the verified Whop buyer session cookie to switch accounts")
	public ResponseEntity<Void> logoutBuyer(@PathVariable String token) {
		return deliveryService.logout(token);
	}

	@GetMapping("/public/deliveries/{token}/files/{fileId}")
	@Operation(summary = "Download one purchased file after verifying Whop buyer identity and active entitlement")
	public ResponseEntity<Resource> deliveryFile(
			@PathVariable String token,
			@PathVariable Long fileId,
			@CookieValue(value = WhopBuyerSessionService.SESSION_COOKIE_NAME, required = false) String buyerSessionCookie) {
		return deliveryService.file(token, fileId, buyerSessionCookie);
	}
}
