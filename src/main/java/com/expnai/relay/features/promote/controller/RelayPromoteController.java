package com.expnai.relay.features.promote.controller;

import java.util.List;

import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.expnai.relay.common.web.ApiResponse;
import com.expnai.relay.features.subscription.web.RequiresPlan;
import com.expnai.relay.features.product.dto.response.RelayProductResponse;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PromoPinDto;
import com.expnai.relay.features.promote.dto.SchedulePromoteRequest;
import com.expnai.relay.features.promote.dto.UpdatePromoVideoRequest;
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

	@RequiresPlan(message = "Choose a plan to promote your product.")
	@PostMapping("/start")
	@Operation(summary = "Start first grounded promo Short (spend estimate; requires Higgsfield; async render to GATE)")
	public ApiResponse<RelayProductResponse> start(@PathVariable Long productId) {
		return promoteService.start(productId);
	}

	@RequiresPlan(message = "Choose a plan to promote your product.")
	@PostMapping("/approve")
	@Operation(summary = "Approve first-video gate; enqueue remaining 9 grounded Shorts via Higgsfield")
	public ApiResponse<RelayProductResponse> approve(@PathVariable Long productId) {
		return promoteService.approve(productId);
	}

	@RequiresPlan(message = "Choose a plan to promote your product.")
	@PostMapping("/redo")
	@Operation(summary = "Regenerate the first promo video (gate only)")
	public ApiResponse<RelayProductResponse> redo(@PathVariable Long productId) {
		return promoteService.redo(productId);
	}

	@RequiresPlan(message = "Choose a plan to promote your product.")
	@PostMapping("/retry-failed")
	@Operation(summary = "Retry failed promo Shorts to complete the batch of 10")
	public ApiResponse<RelayProductResponse> retryFailed(@PathVariable Long productId) {
		return promoteService.retryFailed(productId);
	}

	@RequiresPlan(message = "Choose a plan to promote your product.")
	@PostMapping("/schedule")
	@Operation(summary = "Schedule completed Shorts one per day (requires YouTube or TikTok connected; optional options body)")
	public ApiResponse<RelayProductResponse> schedule(
			@PathVariable Long productId,
			@RequestBody(required = false) SchedulePromoteRequest request) {
		return promoteService.schedule(productId, request);
	}

	@PostMapping("/schedule/cancel")
	@Operation(summary = "Cancel pending scheduled Shorts (unposted reset to DONE; partial posts mark remaining platforms cancelled)")
	public ApiResponse<RelayProductResponse> cancelSchedule(@PathVariable Long productId) {
		return promoteService.cancelSchedule(productId);
	}

	@PatchMapping("/videos/{assetId}")
	@Operation(summary = "Edit a promo Short's title and/or caption while not yet posted")
	public ApiResponse<RelayProductResponse> updateVideo(
			@PathVariable Long productId,
			@PathVariable Long assetId,
			@RequestBody UpdatePromoVideoRequest request) {
		return promoteService.updateVideo(productId, assetId, request);
	}

	@RequiresPlan(message = "Choose a plan to promote your product.")
	@PostMapping("/videos/{assetId}/retry-post")
	@Operation(summary = "Retry failed or reconnect platform posts for a scheduled promo Short")
	public ApiResponse<RelayProductResponse> retryPost(
			@PathVariable Long productId,
			@PathVariable Long assetId) {
		return promoteService.retryPost(productId, assetId);
	}

	@RequiresPlan(message = "Choose a plan to promote your product.")
	@PostMapping("/pins/generate")
	@Operation(summary = "Generate Pinterest pin graphics from product pages (idempotent when already generated)")
	public ApiResponse<RelayProductResponse> generatePins(
			@PathVariable Long productId,
			@RequestParam(name = "regenerate", required = false, defaultValue = "false") boolean regenerate) {
		return promoteService.generatePins(productId, regenerate);
	}

	@GetMapping("/pins")
	@Operation(summary = "List generated pin graphics for an owned product")
	public ApiResponse<List<PromoPinDto>> listPins(@PathVariable Long productId) {
		return promoteService.listPins(productId);
	}

	@GetMapping("/pins/{assetId}")
	@Operation(summary = "Stream a generated pin graphic image for an owned product")
	public ResponseEntity<Resource> getPinImage(@PathVariable Long productId, @PathVariable Long assetId) {
		return promoteService.getPinImage(productId, assetId);
	}
}
