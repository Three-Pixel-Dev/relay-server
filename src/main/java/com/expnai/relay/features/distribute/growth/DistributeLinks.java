package com.expnai.relay.features.distribute.growth;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import com.expnai.relay.domain.entity.RelayChannel;

/** Public addresses used in emails, pins and ads. */
@Component
public class DistributeLinks {

	private final String web;
	private final String api;

	public DistributeLinks(
			@Value("${relay.app.frontend-base-url:}") String web,
			@Value("${relay.public-api-url:}") String api) {
		this.web = trim(web);
		this.api = trim(api);
	}

	/** False when a link would point at a developer machine and must not be sent to anyone. */
	public boolean isPublic() {
		return web.startsWith("https://");
	}

	public String productPage(Long productId, String channel) {
		return web + "/p/" + productId + (channel != null ? "?src=" + channel : "");
	}

	/** Paid ad link: keeps src=paid for lead attribution and adds Pinterest paid UTM tags. */
	public String paidProductPage(Long productId) {
		return productPage(productId, "paid")
				+ "&utm_source=pinterest&utm_medium=paid&utm_campaign=paid-test";
	}

	public String storefront() {
		return web + "/discover";
	}

	public String confirm(String token) {
		return web + "/email/confirm/" + token;
	}

	public String unsubscribe(String token) {
		return web + "/email/unsubscribe/" + token;
	}

	/** Counted link to a product page; falls back to the page itself without a public API address. */
	public String tracked(Long channelId, Long productId, String channel) {
		return api.startsWith("http") ? api + "/api/go/" + channelId : productPage(productId, channel);
	}

	/** A creator's own affiliate link; null without a public API address. */
	public String affiliate(String token) {
		return api.startsWith("http") ? api + "/api/go/a/" + token : null;
	}

	/** The channel's own way to the Whop checkout, so a sale is counted for that channel. */
	public String buy(RelayChannel channel, String checkoutUrl) {
		return channel != null && checkoutUrl != null && api.startsWith("http")
				? api + "/api/go/" + channel.getId() + "/buy"
				: checkoutUrl;
	}

	public String sample(Long productId) {
		return api + "/api/public/distribute/products/" + productId + "/sample.pdf";
	}

	public String cover(Long productId) {
		return api + "/api/public/distribute/products/" + productId + "/cover";
	}

	private static String trim(String value) {
		if (!StringUtils.hasText(value)) {
			return "";
		}
		String v = value.trim();
		return v.endsWith("/") ? v.substring(0, v.length() - 1) : v;
	}
}
