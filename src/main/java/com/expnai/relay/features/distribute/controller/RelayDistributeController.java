package com.expnai.relay.features.distribute.controller;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.expnai.relay.common.web.ApiResponse;
import com.expnai.relay.features.distribute.dto.ApproveWeekRequest;
import com.expnai.relay.features.distribute.dto.DistributeChannelOnRequest;
import com.expnai.relay.features.distribute.dto.PostedPinResponse;
import com.expnai.relay.features.distribute.dto.WeekPlanResponse;
import com.expnai.relay.features.distribute.service.RelayDistributeService;
import com.expnai.relay.features.product.dto.response.RelayProductResponse;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/products/{productId}/distribute")
@RequiredArgsConstructor
@Tag(name = "Distribute")
public class RelayDistributeController {

	private final RelayDistributeService distributeService;

	@PostMapping("/{channel}/on")
	@Operation(summary = "Turn on a distribute channel (validates Connections needs; Phase A stubs for seo/relay/affiliates)")
	public ApiResponse<RelayProductResponse> turnOn(
			@PathVariable Long productId,
			@PathVariable String channel,
			@RequestBody(required = false) DistributeChannelOnRequest request) {
		return distributeService.turnOn(productId, channel, request);
	}

	@PostMapping("/{channel}/off")
	@Operation(summary = "Turn off a distribute channel (stops future weekly batches; keeps remote assets)")
	public ApiResponse<RelayProductResponse> turnOff(
			@PathVariable Long productId,
			@PathVariable String channel) {
		return distributeService.turnOff(productId, channel);
	}

	@GetMapping("/week")
	@Operation(summary = "What approving each enabled channel would start this week")
	public ApiResponse<List<WeekPlanResponse>> weekPlan(@PathVariable Long productId) {
		return distributeService.weekPlan(productId);
	}

	@GetMapping("/pins")
	@Operation(summary = "Pins already posted to Pinterest for this product, newest first")
	public ApiResponse<List<PostedPinResponse>> pins(@PathVariable Long productId) {
		return distributeService.pins(productId);
	}

	@PostMapping("/week")
	@Operation(summary = "Approve this week's batch for the chosen channels, or all enabled ones without a body (creates RelayBatch; nothing posts without this)")
	public ApiResponse<RelayProductResponse> approveWeek(
			@PathVariable Long productId,
			@RequestBody(required = false) ApproveWeekRequest request) {
		return distributeService.approveWeek(productId, request != null ? request.channels() : null);
	}
}
