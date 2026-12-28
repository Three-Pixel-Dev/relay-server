package com.expnai.relay.features.jobs;

import java.time.Duration;
import java.time.Instant;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.expnai.relay.domain.repository.RelayScheduledJobRunRepository;
import com.expnai.relay.features.distribute.growth.DiscoveryIssueService;
import com.expnai.relay.features.distribute.growth.DistributeJobService;
import com.expnai.relay.features.distribute.growth.PaidAdsService;
import com.expnai.relay.features.distribute.growth.PinScheduleService;
import com.expnai.relay.features.distribute.seo.SeoTitleAbTestService;
import com.expnai.relay.features.gmail.followup.PartnerFollowUpSender;
import com.expnai.relay.features.gmail.sync.GmailHistorySyncService;
import com.expnai.relay.features.partners.mail.SmtpReplySyncService;
import com.expnai.relay.features.product.sse.ProductSseHub;
import com.expnai.relay.features.subscription.service.SubscriptionExpiryService;
import com.expnai.relay.features.promote.music.MusicFetchJob;
import com.expnai.relay.features.promote.render.runtime.LocalCinematicRenderer;
import com.expnai.relay.features.promote.worker.PromoteRecoveryService;
import com.expnai.relay.features.promote.worker.PromoteScheduleWorker;
import com.expnai.relay.features.promote.worker.TikTokPostLinkService;
import com.expnai.relay.features.trending.TrendingIdeaService;

/** Every background job and its default time. */
@Configuration
public class ScheduledJobsConfig {

	/** These read and save the same channel rows, so they take turns. */
	private static final String DISTRIBUTE = "distribute";
	private static final String MAIL = "mail";
	private static final String MEDIA = "media";
	private static final String SYSTEM = "system";

	private static final Duration KEEP_RUNS = Duration.ofDays(7);

	@Bean
	ScheduledJob distributeQueueJob(DistributeJobService queue) {
		return new ScheduledJob("distribute-queue", "Send due Distribute emails, pins and checks", DISTRIBUTE,
				"0 * * * * ?", queue::tick);
	}

	@Bean
	@ConditionalOnProperty(prefix = "relay.distribute.seo", name = "scheduling-enabled", havingValue = "true",
			matchIfMissing = true)
	ScheduledJob titleTestJob(SeoTitleAbTestService titleTests) {
		return new ScheduledJob("title-test", "Move Marketplace search title tests forward", DISTRIBUTE,
				"0/30 * * * * ?", titleTests::processDue);
	}

	@Bean
	ScheduledJob discoveryIssueJob(DiscoveryIssueService discovery) {
		return new ScheduledJob("discovery-issue", "Queue the weekly discovery email", DISTRIBUTE,
				"0 0 * * * ?", discovery::queueIssue);
	}

	@Bean
	ScheduledJob paidSpendJob(PaidAdsService paidAds) {
		return new ScheduledJob("paid-spend", "Check paid test spend and stop at the cap", DISTRIBUTE,
				"0 5/30 * * * ?", paidAds::checkSpend);
	}

	@Bean
	ScheduledJob pinStatsJob(PinScheduleService pins) {
		return new ScheduledJob("pin-stats", "Read Pinterest pin numbers", DISTRIBUTE,
				"0 10 0/6 * * ?", pins::refreshStats);
	}

	@Bean
	@ConditionalOnProperty(prefix = "relay.gmail", name = "scheduling-enabled", havingValue = "true",
			matchIfMissing = true)
	ScheduledJob gmailSyncJob(GmailHistorySyncService gmail) {
		return new ScheduledJob("gmail-sync", "Read new Gmail replies", MAIL,
				"0 * * * * ?", gmail::syncDueMailboxes);
	}

	@Bean
	@ConditionalOnProperty(prefix = "relay.gmail", name = "scheduling-enabled", havingValue = "true",
			matchIfMissing = true)
	ScheduledJob gmailFollowUpJob(PartnerFollowUpSender followUps) {
		return new ScheduledJob("gmail-follow-up", "Send due partner follow-ups", MAIL,
				"20 * * * * ?", followUps::sendDue);
	}

	@Bean
	@ConditionalOnProperty(prefix = "relay.mail", name = "reply-sync-enabled", havingValue = "true",
			matchIfMissing = true)
	ScheduledJob smtpReplySyncJob(SmtpReplySyncService smtp) {
		return new ScheduledJob("smtp-reply-sync", "Read creator replies from the mailbox", MAIL,
				"40 * * * * ?", smtp::sync);
	}

	@Bean
	ScheduledJob promoRecoveryJob(PromoteRecoveryService recovery) {
		// Own group: MEDIA jobs (scheduled-shorts, music) can run long and would delay recovery.
		return new ScheduledJob("promo-recovery", "Resume interrupted promo Shorts and pins", "recovery",
				"0 0/2 * * * ?", recovery::recover);
	}

	@Bean
	ScheduledJob scheduledShortsJob(PromoteScheduleWorker shorts) {
		return new ScheduledJob("scheduled-shorts", "Post due promo Shorts", MEDIA,
				"0 * * * * ?", shorts::tick);
	}

	@Bean
	ScheduledJob tiktokPostLinkJob(TikTokPostLinkService tiktokLinks) {
		return new ScheduledJob("tiktok-post-links", "Check TikTok post status and public links", MEDIA,
				"0 0/5 * * * ?", tiktokLinks::checkPending);
	}

	@Bean
	ScheduledJob musicLibraryJob(MusicFetchJob music) {
		return new ScheduledJob("music-library", "Fill the promo music library", MEDIA,
				"0 15 * * * ?", music::run);
	}

	@Bean
	ScheduledJob renderCleanupJob(LocalCinematicRenderer renderer) {
		return new ScheduledJob("render-cleanup", "Delete leftover video render folders", MEDIA,
				"0 45 * * * ?", renderer::cleanupStaleWorkDirs);
	}

	/** Keeps open progress streams alive. Own thread: they drop when another job makes this late. */
	@Bean
	ScheduledJob progressHeartbeatJob(ProductSseHub hub) {
		return new ScheduledJob("progress-heartbeat", "Keep open build progress streams alive", "live",
				"0/15 * * * * ?", false, hub::sendKeepaliveHeartbeats);
	}

	@Bean
	ScheduledJob subscriptionExpiryJob(SubscriptionExpiryService expiry) {
		return new ScheduledJob("subscription-expiry", "Expire plans whose period has ended", SYSTEM,
				"0 0 * * * ?", expiry::expireDue);
	}

	@Bean
	ScheduledJob jobRunCleanupJob(RelayScheduledJobRunRepository runs) {
		return new ScheduledJob("job-run-cleanup", "Delete job history older than 7 days", SYSTEM,
				"0 40 3 * * ?", () -> runs.deleteStartedBefore(Instant.now().minus(KEEP_RUNS)));
	}

	@Bean
	ScheduledJob trendingIdeasJob(TrendingIdeaService trending) {
		return new ScheduledJob("trending-ideas", "Refresh Trending ideas once a week", "trending",
				"0 20 3 * * ?", trending::refreshIfDue);
	}
}
