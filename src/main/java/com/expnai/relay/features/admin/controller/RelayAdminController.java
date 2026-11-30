package com.expnai.relay.features.admin.controller;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.expnai.relay.common.web.ApiResponse;
import com.expnai.relay.features.admin.dto.RelayAdminMetricsResponse;
import com.expnai.relay.features.admin.service.RelayAdminMetricsService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
@Tag(name = "Admin")
public class RelayAdminController {

	private final RelayAdminMetricsService adminMetricsService;

	@GetMapping("/metrics")
	@PreAuthorize("hasRole('ADMIN')")
	@Operation(summary = "Platform admin KPIs (PRD §12)")
	public ApiResponse<RelayAdminMetricsResponse> metrics() {
		return ApiResponse.ok("Admin metrics", adminMetricsService.load());
	}
}
