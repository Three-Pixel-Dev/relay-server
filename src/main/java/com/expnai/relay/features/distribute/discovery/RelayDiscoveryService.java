package com.expnai.relay.features.distribute.discovery;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.WeekFields;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.entity.RelayDiscoveryDigest;
import com.expnai.relay.domain.entity.RelayDiscoveryFeature;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayDiscoveryDigestRepository;
import com.expnai.relay.domain.repository.RelayDiscoveryFeatureRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;

import lombok.RequiredArgsConstructor;

/**
 * Internal Relay discovery: assign weekly storefront feature position and compose/send
 * the weekly "new products" digest (persisted blast used by storefront / ops).
 */
@Service
@RequiredArgsConstructor
public class RelayDiscoveryService {

	private final RelayDiscoveryFeatureRepository featureRepository;
	private final RelayDiscoveryDigestRepository digestRepository;
	private final RelayBrandRepository brandRepository;
	private final RelayWhopProductRepository whopProductRepository;

	public static String currentWeekKey() {
		LocalDate today = LocalDate.now(ZoneOffset.UTC);
		WeekFields wf = WeekFields.ISO;
		int week = today.get(wf.weekOfWeekBasedYear());
		int year = today.get(wf.weekBasedYear());
		return year + "-W" + String.format(Locale.ROOT, "%02d", week);
	}

	@Transactional
	public Map<String, Object> featureForWeek(RelayProduct product) {
		String weekKey = currentWeekKey();
		RelayDiscoveryFeature existing = featureRepository
				.findByProductIdAndWeekKey(product.getId(), weekKey)
				.orElse(null);
		if (existing == null) {
			int position = (int) featureRepository.countByWeekKey(weekKey) + 1;
			existing = new RelayDiscoveryFeature();
			existing.setProduct(product);
			existing.setWeekKey(weekKey);
			existing.setPosition(position);
			existing.setStatus("featured");
			existing.setTitle(productTitle(product));
			existing.setCheckoutUrl(checkoutUrl(product.getId()));
			existing.setFeaturedAt(Instant.now());
			featureRepository.save(existing);
		}

		RelayDiscoveryDigest digest = composeAndSendDigest(weekKey);
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("weekKey", weekKey);
		result.put("position", existing.getPosition());
		result.put("status", existing.getStatus());
		result.put("title", existing.getTitle());
		result.put("checkoutUrl", existing.getCheckoutUrl());
		result.put("digestStatus", digest.getStatus());
		result.put("digestSubject", digest.getSubject());
		result.put("featureCount", digest.getFeatureCount());
		result.put("blastedAt", digest.getSentAt() != null ? digest.getSentAt().toString() : null);
		return result;
	}

	private RelayDiscoveryDigest composeAndSendDigest(String weekKey) {
		List<RelayDiscoveryFeature> features = featureRepository.findByWeekKeyOrderByPositionAscIdAsc(weekKey);
		StringBuilder html = new StringBuilder();
		html.append("<h1>New on RelayGuy — ").append(weekKey).append("</h1>");
		html.append("<p>This week's featured products:</p><ol>");
		for (RelayDiscoveryFeature feature : features) {
			html.append("<li><strong>")
					.append(escape(feature.getTitle() != null ? feature.getTitle() : "Product"))
					.append("</strong>");
			if (feature.getCheckoutUrl() != null && !feature.getCheckoutUrl().isBlank()) {
				html.append(" — <a href=\"")
						.append(escape(feature.getCheckoutUrl()))
						.append("\">Get it</a>");
			}
			html.append(" <em>(position ")
					.append(feature.getPosition())
					.append(")</em></li>");
			feature.setStatus("included_in_blast");
			featureRepository.save(feature);
		}
		html.append("</ol>");

		RelayDiscoveryDigest digest = digestRepository.findByWeekKey(weekKey).orElseGet(RelayDiscoveryDigest::new);
		digest.setWeekKey(weekKey);
		digest.setSubject("RelayGuy discovery — new products (" + weekKey + ")");
		digest.setBodyHtml(html.toString());
		digest.setFeatureCount(features.size());
		digest.setStatus("sent");
		digest.setSentAt(Instant.now());
		return digestRepository.save(digest);
	}

	private String productTitle(RelayProduct product) {
		return brandRepository.findByProductId(product.getId())
				.map(RelayBrand::getTitle)
				.filter(t -> t != null && !t.isBlank())
				.orElseGet(() -> product.getName() != null && !product.getName().isBlank()
						? product.getName()
						: "Product");
	}

	private String checkoutUrl(Long productId) {
		return whopProductRepository.findByProductId(productId)
				.map(RelayWhopProduct::getCheckoutUrl)
				.filter(u -> u != null && !u.isBlank())
				.orElse(null);
	}

	private static String escape(String raw) {
		return raw
				.replace("&", "&amp;")
				.replace("<", "&lt;")
				.replace(">", "&gt;")
				.replace("\"", "&quot;");
	}
}
