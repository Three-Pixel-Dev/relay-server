package com.expnai.relay.features.distribute.affiliate;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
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
public class AffiliateCreatorController {

	private final AffiliateCreatorService service;

	@GetMapping("/api/products/{productId}/distribute/affiliates/creators")
	@Operation(summary = "Affiliate creators, newest first, optionally searched by name or email")
	public ApiResponse<AffiliateCreatorPage> list(
			@AuthenticationPrincipal RelayUserPrincipal user,
			@PathVariable Long productId,
			@RequestParam(required = false) String query,
			@RequestParam(required = false) Long before,
			@RequestParam(defaultValue = "20") int size) {
		return ApiResponse.ok("OK", service.list(user.getId(), productId, query, before, size));
	}

	@PostMapping("/api/products/{productId}/distribute/affiliates/creators")
	@Operation(summary = "Add creators the seller already knows")
	public ApiResponse<AddedAffiliateCreators> add(
			@AuthenticationPrincipal RelayUserPrincipal user,
			@PathVariable Long productId,
			@Valid @RequestBody AddAffiliateCreatorsRequest request) {
		return ApiResponse.ok("OK", service.add(user.getId(), productId, request.creators()));
	}

	@PostMapping("/api/products/{productId}/distribute/affiliates/creators/find")
	@Operation(summary = "Look for more affiliate creators, until the list has 20")
	public ApiResponse<AffiliateCreatorPage> findMore(
			@AuthenticationPrincipal RelayUserPrincipal user,
			@PathVariable Long productId) {
		service.findMore(user.getId(), productId);
		return ApiResponse.ok("OK", service.list(user.getId(), productId, null, null, 20));
	}

	@PostMapping("/api/products/{productId}/distribute/affiliates/creators/{creatorId}/link")
	@Operation(summary = "Make the creator's affiliate link")
	public ApiResponse<AffiliateCreatorDto> createLink(
			@AuthenticationPrincipal RelayUserPrincipal user,
			@PathVariable Long productId,
			@PathVariable Long creatorId) {
		return ApiResponse.ok("OK", service.createLink(user.getId(), productId, creatorId));
	}

	@GetMapping("/api/go/a/{token}")
	@Operation(summary = "Count a click on a creator's link and open the Whop checkout")
	public ResponseEntity<Void> open(@PathVariable String token) {
		return service.open(token);
	}
}
