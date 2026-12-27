package com.expnai.relay.features.whop.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.expnai.relay.common.web.ApiResponse;
import com.expnai.relay.features.subscription.web.RequiresPlan;
import com.expnai.relay.features.product.dto.response.RelayProductResponse;
import com.expnai.relay.features.whop.dto.request.RelayWhopDraftRequest;
import com.expnai.relay.features.whop.dto.request.RelayWhopPublishRequest;
import com.expnai.relay.features.whop.dto.response.RelayWhopAccessLinkSyncResponse;
import com.expnai.relay.features.whop.dto.response.RelayWhopDraftResponse;
import com.expnai.relay.features.whop.service.RelayWhopService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/whop")
@RequiredArgsConstructor
@Tag(name = "Whop")
public class RelayWhopController {

	private final RelayWhopService whopService;

	@GetMapping("/products/{productId}/draft")
	@Operation(
			summary = "Load persisted pre-publish Whop draft and preview data",
			description = "Returns the saved Whop listing draft or deterministic product defaults, plus derived sections and partial sample preview. Never triggers an AI request.")
	public ApiResponse<RelayWhopDraftResponse> getDraft(@PathVariable Long productId) {
		return whopService.getDraft(productId);
	}

	@PutMapping("/products/{productId}/draft")
	@Operation(
			summary = "Save pre-publish Whop listing draft edits",
			description = "Persists editable pre-publish listing fields for an owned product before approval and publication. Rejected once the product is live on Whop.")
	public ApiResponse<RelayWhopDraftResponse> saveDraft(
			@PathVariable Long productId,
			@RequestBody @Valid RelayWhopDraftRequest request) {
		return whopService.saveDraft(productId, request);
	}

	@PostMapping("/products/{productId}/publish")
	@Operation(
			summary = "Publish a finished product to the user's Whop account",
			description = "Uploads cover/sample gallery media, creates or updates the Whop product and one-time plan, wires authenticated file delivery, and returns the product with its checkout link.")
	@RequiresPlan(message = "Choose a plan to publish on Whop.")
	public ApiResponse<RelayProductResponse> publish(
			@PathVariable Long productId,
			@RequestBody @Valid RelayWhopPublishRequest request) {
		return whopService.publish(productId, request);
	}

	@PostMapping("/products/{productId}/access-link/sync")
	@Operation(
			summary = "Sync the buyer access link footer onto a live Whop listing",
			description = "Reads the live Whop product description and appends or updates the buyer access link footer if needed.")
	public ApiResponse<RelayWhopAccessLinkSyncResponse> syncAccessLink(@PathVariable Long productId) {
		return whopService.syncAccessLink(productId);
	}
}
