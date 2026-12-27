package com.expnai.relay.features.distribute.affiliate;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.expnai.relay.common.web.ApiResponse;
import com.expnai.relay.features.auth.security.RelayUserPrincipal;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@Tag(name = "Distribute affiliates")
public class AffiliateRateController {

	private final AffiliateRateService service;

	@PutMapping("/api/products/{productId}/distribute/affiliates/rate")
	@Operation(summary = "Change the affiliate commission, in RelayGuy and on Whop")
	public ApiResponse<AffiliateRateDto> change(
			@AuthenticationPrincipal RelayUserPrincipal user,
			@PathVariable Long productId,
			@Valid @RequestBody AffiliateRateRequest request) {
		return ApiResponse.ok("OK", new AffiliateRateDto(service.change(user.getId(), productId, request.percent())));
	}
}
