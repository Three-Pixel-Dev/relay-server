package com.expnai.relay.features.distribute.click;

import java.net.URI;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.distribute.growth.DistributeEventService;
import com.expnai.relay.features.distribute.growth.DistributeLinks;
import com.expnai.relay.features.whop.service.WhopChannelCheckoutService;

/**
 * Public hop for Marketplace SEO A/B: {@code GET /api/go/{channelId}} increments
 * {@link RelayChannel#getClicks()} then 302s to the product's Whop checkout URL.
 */
@Service
public class MarketplaceClickRedirectService {

	private static final Logger log = LoggerFactory.getLogger(MarketplaceClickRedirectService.class);

	private final RelayChannelRepository channelRepository;
	private final RelayWhopProductRepository whopProductRepository;
	private final String publicApiUrl;

	@Autowired(required = false)
	private DistributeEventService events;

	@Autowired(required = false)
	private DistributeLinks links;

	@Autowired(required = false)
	private WhopChannelCheckoutService channelCheckouts;

	public MarketplaceClickRedirectService(
			RelayChannelRepository channelRepository,
			RelayWhopProductRepository whopProductRepository,
			@Value("${relay.public-api-url:}") String publicApiUrl) {
		this.channelRepository = channelRepository;
		this.whopProductRepository = whopProductRepository;
		this.publicApiUrl = publicApiUrl;
	}

	/**
	 * Absolute tracked URL for a channel, e.g. {@code https://portal.relayguy.com/api/go/42}.
	 * Null when {@code RELAY_PUBLIC_API_URL} is unset.
	 */
	public String publicTrackUrl(Long channelId) {
		if (channelId == null) {
			return null;
		}
		String base = normalizeBase(publicApiUrl);
		if (base == null) {
			return null;
		}
		return base + "/api/go/" + channelId;
	}

	/** Relative path always available for local/manual checks. */
	public static String relativeTrackPath(Long channelId) {
		if (channelId == null) {
			return null;
		}
		return "/api/go/" + channelId;
	}

	@Transactional
	public ResponseEntity<Void> redirect(Long channelId) {
		if (channelId == null) {
			return ResponseEntity.notFound().build();
		}

		RelayChannel channel = channelRepository.findById(channelId).orElse(null);
		if (channel == null) {
			return ResponseEntity.notFound().build();
		}

		if (!channel.isEnabled()) {
			return ResponseEntity.status(HttpStatus.GONE).build();
		}

		// Other channels land on the product's own page; only the title test goes straight to checkout.
		if (!isSeo(channel)) {
			return toProductPage(channel);
		}

		String checkout = resolveCheckoutUrl(channel);
		if (!StringUtils.hasText(checkout) || !isSafeHttpUrl(checkout)) {
			log.warn("Marketplace click redirect missing checkout channelId={}", channelId);
			return ResponseEntity.notFound().build();
		}

		int updated = channelRepository.incrementClicks(channelId);
		if (updated == 0) {
			return ResponseEntity.status(HttpStatus.GONE).build();
		}

		count(channel, "click");
		log.info("Marketplace click tracked channelId={} → {}", channelId, checkout);
		return ResponseEntity.status(HttpStatus.FOUND)
				.header(HttpHeaders.LOCATION, checkout.trim())
				.build();
	}

	/** Emails keep this link after a channel is turned off, so it still reaches the ordinary checkout. */
	@Transactional
	public ResponseEntity<Void> buy(Long channelId) {
		RelayChannel channel = channelRepository.findById(channelId).orElse(null);
		if (channel == null || channel.getProduct() == null) {
			return ResponseEntity.notFound().build();
		}
		String checkout = channelCheckouts != null
				? channelCheckouts.checkoutUrl(channel)
				: resolveCheckoutUrl(channel);
		if (!StringUtils.hasText(checkout) || !isSafeHttpUrl(checkout)) {
			return ResponseEntity.notFound().build();
		}
		return ResponseEntity.status(HttpStatus.FOUND)
				.header(HttpHeaders.LOCATION, checkout.trim())
				.header(HttpHeaders.CACHE_CONTROL, "no-store")
				.build();
	}

	/**
	 * One page view of the product on RelayGuy. Same counter as the checkout hop,
	 * so the title that is live when the page is open gets the visit.
	 */
	@Transactional
	public ResponseEntity<Void> recordPageView(Long channelId) {
		RelayChannel channel = channelRepository.findById(channelId).orElse(null);
		if (channel == null || !isSeo(channel)) {
			return ResponseEntity.notFound().build();
		}
		if (!channel.isEnabled()) {
			return ResponseEntity.status(HttpStatus.GONE).build();
		}
		int updated = channelRepository.incrementClicks(channelId);
		if (updated == 0) {
			return ResponseEntity.status(HttpStatus.GONE).build();
		}
		count(channel, "view");
		log.info("Marketplace page view tracked channelId={}", channelId);
		return ResponseEntity.noContent().build();
	}

	private ResponseEntity<Void> toProductPage(RelayChannel channel) {
		if (links == null || channel.getProduct() == null) {
			return ResponseEntity.notFound().build();
		}
		String type = channel.getChannelType().toLowerCase(Locale.ROOT);
		String page = links.productPage(channel.getProduct().getId(), type);
		if (channelRepository.incrementClicks(channel.getId()) == 0) {
			return ResponseEntity.status(HttpStatus.GONE).build();
		}
		count(channel, "click");
		return ResponseEntity.status(HttpStatus.FOUND).header(HttpHeaders.LOCATION, page).build();
	}

	private void count(RelayChannel channel, String type) {
		if (events != null && channel.getProduct() != null) {
			events.record(channel.getProduct().getId(), channel.getChannelType().toLowerCase(Locale.ROOT), type);
		}
	}

	public String pixelUrl(Long channelId) {
		String track = publicTrackUrl(channelId);
		if (track == null) {
			return null;
		}
		return track + "/pixel";
	}

	/** Whop descriptions stop at 1,500 characters. A pixel that would pass that limit is left off. */
	static final int WHOP_DESCRIPTION_LIMIT = 1500;

	public static String withTrackingPixel(String description, String pixelUrl) {
		String base = stripTrackingPixel(description);
		if (!StringUtils.hasText(pixelUrl)) {
			return base;
		}
		String line = "![](" + pixelUrl.trim() + ")";
		if (base.isBlank()) {
			return line;
		}
		String next = base + "\n\n" + line;
		if (next.length() > WHOP_DESCRIPTION_LIMIT) {
			return base;
		}
		return next;
	}

	public static String stripTrackingPixel(String description) {
		if (description == null || description.isBlank()) {
			return "";
		}
		String stripped = description
				.replaceAll("(?m)^!\\[[^\\]]*\\]\\([^)]*/api/go/\\d+/pixel\\)\\s*$", "")
				.replaceAll("(?i)<img\\b[^>]*\\/api\\/go\\/\\d+\\/pixel[^>]*>", "");
		return stripped.replaceAll("(?:\\r?\\n){3,}", "\n\n").trim();
	}

	private static boolean isSeo(RelayChannel channel) {
		String type = channel.getChannelType() != null
				? channel.getChannelType().toLowerCase(Locale.ROOT)
				: "";
		return "seo".equals(type);
	}

	private String resolveCheckoutUrl(RelayChannel channel) {
		RelayProduct product = channel.getProduct();
		if (product == null || product.getId() == null) {
			return null;
		}
		return whopProductRepository.findByProductId(product.getId())
				.map(RelayWhopProduct::getCheckoutUrl)
				.filter(StringUtils::hasText)
				.map(String::trim)
				.orElse(null);
	}

	private static String normalizeBase(String raw) {
		if (raw == null) {
			return null;
		}
		String url = raw.trim();
		if (url.isEmpty() || !url.startsWith("http")) {
			return null;
		}
		return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
	}

	private static boolean isSafeHttpUrl(String url) {
		try {
			URI uri = URI.create(url.trim());
			String scheme = uri.getScheme();
			return "https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme);
		}
		catch (Exception ex) {
			return false;
		}
	}
}
