package com.expnai.relay.features.distribute.click;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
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

	@GetMapping("/api/go/{channelId}/buy")
	@Operation(summary = "Go to the channel's own Whop checkout, so the sale is counted for that channel")
	public ResponseEntity<Void> buy(@PathVariable Long channelId) {
		return redirectService.buy(channelId);
	}

	@GetMapping("/api/go/{channelId}/view")
	@Operation(summary = "Count one Marketplace SEO page view for the title that is live")
	public ResponseEntity<Void> view(@PathVariable Long channelId) {
		return redirectService.recordPageView(channelId);
	}

	@GetMapping(value = "/api/go/{channelId}/pixel", produces = "image/gif")
	@Operation(summary = "Invisible image the Whop page loads so an open listing counts as a visit")
	public ResponseEntity<byte[]> pixel(@PathVariable Long channelId) {
		redirectService.recordPageView(channelId);
		return ResponseEntity.ok()
				.header(HttpHeaders.CACHE_CONTROL, "no-store")
				.contentType(MediaType.IMAGE_GIF)
				.body(PIXEL_GIF);
	}

	private static final byte[] PIXEL_GIF = new byte[] {
			0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 0x01, 0x00, 0x01, 0x00, (byte) 0x80, 0x00, 0x00,
			0x00, 0x00, 0x00, (byte) 0xff, (byte) 0xff, (byte) 0xff, 0x21, (byte) 0xf9, 0x04, 0x01,
			0x00, 0x00, 0x00, 0x00, 0x2c, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
			0x02, 0x02, 0x44, 0x01, 0x00, 0x3b
	};
}
