package com.expnai.relay.features.admin.dto;

import java.util.List;

/**
 * Platform admin KPIs from PRD §12 plus admin-only YouTube / discovery context.
 */
public record RelayAdminMetricsResponse(
		long subscribers,
		long productsBuilt,
		String fromSourcesRate,
		String listedRate,
		String firstSaleRate,
		long outreachSent,
		String replyRate,
		long partnerLive,
		/** Paid Paddle and Stripe totals, refunds excluded. */
		String subscriptionRevenue,
		YoutubeContext youtube) {

	public record YoutubeContext(
			String note,
			long youtubeSources,
			long productsWithYoutubeSources,
			Long latestDigestId,
			String latestDigestWeekKey,
			String latestDigestStatus,
			Integer latestDigestFeatureCount,
			List<DigestRow> recentDigests) {
	}

	public record DigestRow(
			Long id,
			String weekKey,
			String status,
			int featureCount,
			String sentAt) {
	}
}
