package com.expnai.relay.features.promote.controller;

import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.expnai.relay.common.web.ApiResponse;
import com.expnai.relay.features.product.dto.response.RelayProductResponse;
import com.expnai.relay.features.promote.service.RelayPromoteService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/products/{productId}/promote")
@RequiredArgsConstructor
@Tag(name = "Promote")
public class RelayPromoteController {

	private final RelayPromoteService promoteService;

	@PostMapping("/start")
	@Operation(summary = "Start first grounded promo Short (spend estimate; requires Higgsfield; async render to GATE)")
	public ApiResponse<RelayProductResponse> start(@PathVariable Long productId) {
		return promoteService.start(productId);
	}

	@PostMapping("/approve")
	@Operation(summary = "Approve first-video gate; enqueue remaining 9 grounded Shorts via Higgsfield")
	public ApiResponse<RelayProductResponse> approve(@PathVariable Long productId) {
		return promoteService.approve(productId);
	}

	@PostMapping("/redo")
	@Operation(summary = "Regenerate the first promo video (gate only)")
	public ApiResponse<RelayProductResponse> redo(@PathVariable Long productId) {
		return promoteService.redo(productId);
	}

	@PostMapping("/retry-failed")
	@Operation(summary = "Retry failed promo Shorts to complete the batch of 10")
	public ApiResponse<RelayProductResponse> retryFailed(@PathVariable Long productId) {
		return promoteService.retryFailed(productId);
	}

	@PostMapping("/schedule")
	@Operation(summary = "Schedule completed Shorts one per day (requires reach account; nothing posts without this action)")
	public ApiResponse<RelayProductResponse> schedule(@PathVariable Long productId) {
		return promoteService.schedule(productId);
	}

	@PostMapping("/pins/generate")
	@Operation(summary = "Generate Pinterest pin graphics from product pages (idempotent when already generated)")
	public ApiResponse<RelayProductResponse> generatePins(@PathVariable Long productId) {
		return promoteService.generatePins(productId);
	}

	@GetMapping("/pins/{assetId}")
	@Operation(summary = "Stream a generated pin graphic image for an owned product")
	public ResponseEntity<Resource> getPinImage(@PathVariable Long productId, @PathVariable Long assetId) {
		return promoteService.getPinImage(productId, assetId);
	}
}
