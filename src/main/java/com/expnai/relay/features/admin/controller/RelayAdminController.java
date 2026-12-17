package com.expnai.relay.features.admin.controller;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.expnai.relay.common.web.ApiResponse;
import com.expnai.relay.features.admin.dto.RelayAdminMetricsResponse;
import com.expnai.relay.features.admin.dto.RelayAdminSubscriberActionRequest;
import com.expnai.relay.features.admin.dto.RelayAdminSubscriberDetailResponse;
import com.expnai.relay.features.admin.service.RelayAdminSubscribersService.ActionOutcome;
import com.expnai.relay.features.admin.dto.RelayAdminSubscribersResponse;
import com.expnai.relay.features.admin.dto.RelayAdminSalesResponse;
import com.expnai.relay.features.admin.service.RelayAdminMetricsService;
import com.expnai.relay.features.admin.service.RelayAdminSalesService;
import com.expnai.relay.features.admin.service.RelayAdminSubscribersService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
@Tag(name = "Admin")
public class RelayAdminController {

	private final RelayAdminMetricsService adminMetricsService;
	private final RelayAdminSubscribersService adminSubscribersService;
	private final RelayAdminSalesService adminSalesService;

	@GetMapping("/metrics")
	@PreAuthorize("hasRole('ADMIN')")
	@Operation(summary = "Platform admin KPIs (PRD §12)")
	public ApiResponse<RelayAdminMetricsResponse> metrics() {
		adminSubscribersService.fillMissingPaddleAmounts();
		return ApiResponse.ok("Admin metrics", adminMetricsService.load());
	}

	@GetMapping("/sales")
	@PreAuthorize("hasRole('ADMIN')")
	@Operation(summary = "Whop product sales recorded from payment webhooks")
	public ApiResponse<RelayAdminSalesResponse> sales() {
		return ApiResponse.ok("Whop sales", adminSalesService.list());
	}

	@GetMapping("/subscribers")
	@PreAuthorize("hasRole('ADMIN')")
	@Operation(summary = "All users, with latest subscription when they have one")
	public ApiResponse<RelayAdminSubscribersResponse> subscribers(
			@RequestParam(required = false) String q,
			@RequestParam(required = false) String status,
			@RequestParam(required = false) String plan,
			@RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "25") int size) {
		return ApiResponse.ok(
				"Subscribers",
				adminSubscribersService.list(q, status, plan, page, size));
	}

	@GetMapping("/subscribers/{userId}")
	@PreAuthorize("hasRole('ADMIN')")
	@Operation(summary = "Subscriber user detail and subscription history")
	public ApiResponse<RelayAdminSubscriberDetailResponse> subscriberDetail(@PathVariable Long userId) {
		return ApiResponse.ok("Subscriber", adminSubscribersService.detail(userId));
	}

	@PostMapping("/subscribers/{userId}/actions")
	@PreAuthorize("hasRole('ADMIN')")
	@Operation(summary = "Cancel at period end, cancel now and refund, extend, refund, block, unblock, or grant free access")
	public ApiResponse<RelayAdminSubscriberDetailResponse> subscriberAction(
			@PathVariable Long userId,
			@RequestBody RelayAdminSubscriberActionRequest request) {
		ActionOutcome outcome = adminSubscribersService.apply(userId, request);
		return ApiResponse.ok(outcome.message(), outcome.detail());
	}
}
