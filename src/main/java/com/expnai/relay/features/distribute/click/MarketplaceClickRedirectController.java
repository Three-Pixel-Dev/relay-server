package com.expnai.relay.features.distribute.click;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * Unauthenticated click tracker for Marketplace SEO title A/B.
 * Hits increment {@code RelayChannel.clicks} then 302 to Whop checkout.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Marketplace")
public class MarketplaceClickRedirectController {

	private final MarketplaceClickRedirectService redirectService;

	@GetMapping("/api/go/{channelId}")
	@Operation(summary = "Track a Marketplace SEO click and redirect to Whop checkout")
	public ResponseEntity<Void> go(@PathVariable Long channelId) {
		return redirectService.redirect(channelId);
	}

	@GetMapping("/api/go/{channelId}/view")
	@Operation(summary = "Count one Marketplace SEO page view for the title that is live")
	public ResponseEntity<Void> view(@PathVariable Long channelId) {
		return redirectService.recordPageView(channelId);
	}
}
