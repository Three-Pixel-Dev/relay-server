package com.expnai.relay.features.admin.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.expnai.relay.domain.entity.RelayDiscoveryDigest;
import com.expnai.relay.domain.enums.RelayListingStatus;
import com.expnai.relay.domain.enums.RelayProductStage;
import com.expnai.relay.domain.enums.RelaySourceKind;
import com.expnai.relay.domain.enums.RelaySubscriptionStatus;
import com.expnai.relay.domain.repository.RelayDiscoveryDigestRepository;
import com.expnai.relay.domain.repository.RelayListingRepository;
import com.expnai.relay.domain.repository.RelayOrderRepository;
import com.expnai.relay.domain.repository.RelayOutreachMessageRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayReplyRepository;
import com.expnai.relay.domain.repository.RelaySourceRepository;
import com.expnai.relay.domain.repository.RelaySubscriptionRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.admin.dto.RelayAdminMetricsResponse;
import com.expnai.relay.features.admin.dto.RelayAdminMetricsResponse.DigestRow;
import com.expnai.relay.features.admin.dto.RelayAdminMetricsResponse.YoutubeContext;
import com.expnai.relay.features.whop.service.RelayWhopNetBackfill;

@Service
public class RelayAdminMetricsService {

	private static final String YOUTUBE_NOTE =
			"Internal: public YouTube data is scanned to feed Trending ideas and pocket research. "
					+ "Not a user-facing product.";

	private final RelaySubscriptionRepository subscriptionRepository;
	private final RelayProductRepository productRepository;
	private final RelaySourceRepository sourceRepository;
	private final RelayListingRepository listingRepository;
	private final RelayOrderRepository orderRepository;
	private final RelayOutreachMessageRepository outreachMessageRepository;
	private final RelayReplyRepository replyRepository;
	private final RelayWhopProductRepository whopProductRepository;
	private final RelayDiscoveryDigestRepository discoveryDigestRepository;

	@Autowired(required = false)
	private RelayWhopNetBackfill netBackfill;

	public RelayAdminMetricsService(
			RelaySubscriptionRepository subscriptionRepository,
			RelayProductRepository productRepository,
			RelaySourceRepository sourceRepository,
			RelayListingRepository listingRepository,
			RelayOrderRepository orderRepository,
			RelayOutreachMessageRepository outreachMessageRepository,
			RelayReplyRepository replyRepository,
			RelayWhopProductRepository whopProductRepository,
			RelayDiscoveryDigestRepository discoveryDigestRepository) {
		this.subscriptionRepository = subscriptionRepository;
		this.productRepository = productRepository;
		this.sourceRepository = sourceRepository;
		this.listingRepository = listingRepository;
		this.orderRepository = orderRepository;
		this.outreachMessageRepository = outreachMessageRepository;
		this.replyRepository = replyRepository;
		this.whopProductRepository = whopProductRepository;
		this.discoveryDigestRepository = discoveryDigestRepository;
	}

	@Transactional(readOnly = true)
	public RelayAdminMetricsResponse load() {
		if (netBackfill != null) {
			netBackfill.fillRecentMissing();
		}
		Instant since30d = Instant.now().minus(30, ChronoUnit.DAYS);

		long subscribers = subscriptionRepository.countDistinctActiveSubscribers(
				List.of(RelaySubscriptionStatus.ACTIVE, RelaySubscriptionStatus.TRIALING));

		long productsBuilt = productRepository.countBuiltSince(since30d, RelayProductStage.BUILD);
		long productsWithSources = productRepository.countWithSources();
		long productsEligibleForSources = productRepository.countNonCancelled();
		String fromSourcesRate = rate(productsWithSources, productsEligibleForSources);

		long listedProducts = listingRepository.countDistinctProductsByStatus(RelayListingStatus.LIVE);
		long listableProducts = productRepository.countPastBuild(RelayProductStage.BUILD);
		String listedRate = rate(listedProducts, listableProducts > 0 ? listableProducts : productsEligibleForSources);

		long firstSaleByDay30 = orderRepository.countProductsWithFirstSaleWithinDays(30);
		long listedOrBuilt = Math.max(listedProducts, productsBuilt);
		String firstSaleRate = rate(firstSaleByDay30, listedOrBuilt > 0 ? listedOrBuilt : productsEligibleForSources);

		long outreachSent = outreachMessageRepository.countSentSinceGlobal(since30d);
		long prospectsContacted = outreachMessageRepository.countDistinctProspectsContacted();
		long prospectsReplied = replyRepository.countDistinctProspectsWithReply();
		String replyRate = rate(prospectsReplied, prospectsContacted);

		long partnerLive = whopProductRepository.countPartnerProductsLive();
		BigDecimal revenue = subscriptionRepository.sumPaidRevenueUsd();
		String subscriptionRevenue = "$" + (revenue == null
				? "0.00"
				: revenue.setScale(2, RoundingMode.HALF_UP).toPlainString());
		BigDecimal whop = orderRepository.sumAmount();
		long whopSales = orderRepository.count();
		String whopRevenue = "$" + (whop == null
				? "0.00"
				: whop.setScale(2, RoundingMode.HALF_UP).toPlainString());
		String whopNetRevenue = null;
		if (orderRepository.countMissingNetAmount() == 0) {
			BigDecimal net = orderRepository.sumNetAmount();
			whopNetRevenue = "$" + (net == null
					? "0.00"
					: net.setScale(2, RoundingMode.HALF_UP).toPlainString());
		}

		long youtubeSources = sourceRepository.countByKind(RelaySourceKind.YOUTUBE);
		long productsWithYoutube = sourceRepository.countDistinctProductsByKind(RelaySourceKind.YOUTUBE);

		List<RelayDiscoveryDigest> digests = discoveryDigestRepository.findTop5ByOrderByCreatedAtDesc();
		RelayDiscoveryDigest latest = digests.isEmpty() ? null : digests.get(0);
		List<DigestRow> digestRows = digests.stream()
				.map(d -> new DigestRow(
						d.getId(),
						d.getWeekKey(),
						d.getStatus(),
						d.getFeatureCount(),
						d.getSentAt() != null ? d.getSentAt().toString() : null))
				.toList();

		YoutubeContext youtube = new YoutubeContext(
				YOUTUBE_NOTE,
				youtubeSources,
				productsWithYoutube,
				latest != null ? latest.getId() : null,
				latest != null ? latest.getWeekKey() : null,
				latest != null ? latest.getStatus() : null,
				latest != null ? latest.getFeatureCount() : null,
				digestRows);

		return new RelayAdminMetricsResponse(
				subscribers,
				productsBuilt,
				fromSourcesRate,
				listedRate,
				firstSaleRate,
				outreachSent,
				replyRate,
				partnerLive,
				subscriptionRevenue,
				whopSales,
				whopRevenue,
				whopNetRevenue,
				youtube);
	}

	private static String rate(long numerator, long denominator) {
		if (denominator <= 0) {
			return "—";
		}
		long pct = Math.round(100.0 * numerator / denominator);
		return pct + "%";
	}
}
