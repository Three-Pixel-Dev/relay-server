package com.expnai.relay.features.distribute.discovery;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.time.temporal.WeekFields;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayDiscoveryDigest;
import com.expnai.relay.domain.entity.RelayDiscoveryFeature;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayDiscoveryDigestRepository;
import com.expnai.relay.domain.repository.RelayDiscoveryFeatureRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.subscription.service.SubscriptionAccessService;

import lombok.RequiredArgsConstructor;

/**
 * RelayGuy discovery. A product is on the storefront for as long as its channel is on; an approval adds it
 * to the next Thursday email.
 */
@Service
@RequiredArgsConstructor
public class RelayDiscoveryService {

	public static final String ON_STOREFRONT = "On the RelayGuy storefront every week until you turn this off.";

	private static final int ISSUE_HOUR = 14;
	private static final DateTimeFormatter ISSUE_DAY = DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.ENGLISH);

	private final RelayDiscoveryFeatureRepository featureRepository;
	private final RelayDiscoveryDigestRepository digestRepository;
	private final RelayBrandRepository brandRepository;
	private final RelayWhopProductRepository whopProductRepository;
	private final SubscriptionAccessService subscriptionAccess;

	public static String currentWeekKey() {
		return weekKey(LocalDate.now(ZoneOffset.UTC));
	}

	public static String weekKey(LocalDate day) {
		WeekFields wf = WeekFields.ISO;
		int week = day.get(wf.weekOfWeekBasedYear());
		int year = day.get(wf.weekBasedYear());
		return year + "-W" + String.format(Locale.ROOT, "%02d", week);
	}

	/** When the next email goes out: Thursday 14:00 UTC. From that moment on it is next week's. */
	public static ZonedDateTime nextIssue(ZonedDateTime now) {
		ZonedDateTime thursday = now.withZoneSameInstant(ZoneOffset.UTC).with(DayOfWeek.THURSDAY)
				.truncatedTo(ChronoUnit.DAYS).withHour(ISSUE_HOUR);
		return now.isBefore(thursday) ? thursday : thursday.plusWeeks(1);
	}

	public static String nextIssueWeek(ZonedDateTime now) {
		return weekKey(nextIssue(now).toLocalDate());
	}

	/** "Thursday, December 31" */
	public static String nextIssueDay(ZonedDateTime now) {
		return ISSUE_DAY.format(nextIssue(now));
	}

	/** What the card says while the channel is on. */
	@Transactional(readOnly = true)
	public String cardNote(RelayChannel channel, ZonedDateTime now) {
		RelayProduct product = channel.getProduct();
		if (!subscriptionAccess.hasActivePlan(product.getUser().getId())) {
			return "Off the storefront while you have no plan.";
		}
		boolean inNextIssue = featureRepository.findByProductIdAndWeekKey(product.getId(), nextIssueWeek(now))
				.isPresent();
		return ON_STOREFRONT + (inNextIssue ? " Also in the email on " : " Approve to add it to the email on ")
				+ nextIssueDay(now) + ".";
	}

	/** Puts the product in the first email that goes out after the approval. */
	@Transactional
	public Map<String, Object> featureInNextIssue(RelayProduct product, Instant approvedAt) {
		String weekKey = nextIssueWeek(approvedAt.atZone(ZoneOffset.UTC));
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
		digest.setStatus("composed");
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
