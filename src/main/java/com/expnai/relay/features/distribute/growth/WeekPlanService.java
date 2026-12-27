package com.expnai.relay.features.distribute.growth;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.features.distribute.affiliate.AffiliateCreatorSearch;
import com.expnai.relay.domain.enums.RelayPromoAssetStatus;
import com.expnai.relay.domain.enums.RelayPromoAssetType;
import com.expnai.relay.domain.repository.RelayDiscoveryFeatureRepository;
import com.expnai.relay.domain.repository.RelayPromoAssetRepository;
import com.expnai.relay.domain.repository.RelaySubscriberRepository;
import com.expnai.relay.features.distribute.config.DistributeSeoProperties;
import com.expnai.relay.features.distribute.discovery.RelayDiscoveryService;
import com.expnai.relay.features.distribute.dto.WeekPlanResponse;
import com.expnai.relay.features.pinterest.config.PinterestProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

/**
 * Says what an approval would start, before it is given. Mirrors {@code DistributeOutboundWorker}:
 * a change to a channel's weekly work belongs in both.
 */
@Service
@RequiredArgsConstructor
public class WeekPlanService {

	private static final String NOTHING_NEW = "Nothing new";

	private final RelaySubscriberRepository subscribers;
	private final RelayDiscoveryFeatureRepository features;
	private final RelayPromoAssetRepository assets;
	private final DistributeSeoProperties seoProperties;
	private final PinterestProperties pinterestProperties;
	private final ObjectMapper objectMapper;

	/** @param nextApproveAt when the channel opens again, or null when it is open now */
	public WeekPlanResponse plan(RelayChannel channel, Instant nextApproveAt) {
		String type = channel.getChannelType().toLowerCase(Locale.ROOT);
		Map<String, Object> settings = settings(channel);
		Work work = switch (type) {
			case "seo" -> seo(settings);
			case "pinterest" -> pinterest(channel);
			case "leads" -> leads(channel);
			case "relay" -> discovery(channel, ZonedDateTime.now(ZoneOffset.UTC));
			case "affiliates" -> affiliates(settings);
			case "paid" -> paid(settings);
			default -> Work.none("This channel has no weekly work.");
		};
		return new WeekPlanResponse(type, nextApproveAt != null ? nextApproveAt.toString() : null,
				work.isNew(), work.amount(), work.detail(), work.pins(), work.emails(), work.spendUsd());
	}

	private Work seo(Map<String, Object> settings) {
		Map<?, ?> test = settings.get("abTest") instanceof Map<?, ?> map ? map : Map.of();
		if ("complete".equals(test.get("status"))) {
			return Work.none("The title test is finished. Title " + test.get("winner") + " stays on your listing.");
		}
		if ("running".equals(test.get("status"))) {
			return Work.none("The title test is already running and finishes by itself.");
		}
		return Work.of("2 titles", "Starts the title test. Each title gets "
				+ length(seoProperties.getTitleTestWindow().dividedBy(2)) + " on your listing.");
	}

	private Work pinterest(RelayChannel channel) {
		int approved = channel.getWeekNumber() != null ? channel.getWeekNumber() : 0;
		int pins = PinScheduleService.weekSize(approved + 1);
		if (pins == 0) {
			return Work.none("All " + PinScheduleService.TOTAL + " pins of the 60-day plan are approved.");
		}
		boolean graphicsReady = assets.findByProductIdAndAssetTypeOrderByIdAsc(
				channel.getProduct().getId(), RelayPromoAssetType.IMAGE).stream()
				.anyMatch(a -> a.getStatus() == RelayPromoAssetStatus.DONE && a.getUrl() != null);
		return new Work(true, pins + " pins", graphicsReady
				? "Posts 2 a day to your Pinterest boards."
				: "Posts 2 a day once your pin graphics are ready in Promote.", pins, 0, 0);
	}

	private Work leads(RelayChannel channel) {
		boolean first = channel.getWeekNumber() == null || channel.getWeekNumber() == 0;
		long readers = subscribers.countActiveWithoutJob(channel.getProduct().getId(), LeadSequenceService.JOB);
		if (readers == 0) {
			String detail = "Each new reader gets " + LeadSequenceService.EMAILS + " emails, one a day.";
			return first ? Work.of("Sample page", detail) : Work.none("Already running. " + detail);
		}
		long emails = readers * LeadSequenceService.EMAILS;
		return new Work(true, count(emails, "email"), LeadSequenceService.EMAILS + " emails, one a day, to "
				+ count(readers, "reader") + " and to everyone who joins later.", 0, emails, 0);
	}

	Work discovery(RelayChannel channel, ZonedDateTime now) {
		String week = RelayDiscoveryService.currentWeekKey();
		long waiting = subscribers.countActiveWithoutJobData(
				SubscriberService.DISCOVERY, DiscoveryIssueService.JOB, week);
		if (waiting > 0) {
			return new Work(true, count(waiting, "email"), "Puts your product on the storefront and in the weekly email "
					+ (DiscoveryIssueService.isDue(now) ? "that goes out today." : "that goes out on Thursday."),
					0, waiting, 0);
		}
		if (features.findByProductIdAndWeekKey(channel.getProduct().getId(), week).isPresent()) {
			return Work.none("Your product is already on the storefront this week.");
		}
		boolean anyReaders = subscribers.countByProductIdAndConfirmedAtIsNotNullAndUnsubscribedAtIsNull(
				SubscriberService.DISCOVERY) > 0;
		return Work.of("Storefront", "Puts your product on the storefront. " + (anyReaders
				? "This week's email has already gone out."
				: "The weekly email has no readers yet."));
	}

	private static Work affiliates(Map<String, Object> settings) {
		if (Boolean.FALSE.equals(settings.get(AffiliateCreatorSearch.PROGRAMME_ON))) {
			return Work.none("Whop has not turned affiliates on. Publish to Whop, then turn this channel off and on.");
		}
		return Work.of("Up to " + AffiliateCreatorSearch.CREATORS + " new creators",
				"Looks for more creators in your niche on YouTube and Instagram. You send them the pitch.");
	}

	private Work paid(Map<String, Object> settings) {
		long capMicros = pinterestProperties.getPaidLifetimeBudgetMicros();
		if (Boolean.TRUE.equals(settings.get("hardStopped"))) {
			return Work.none("The $" + dollars(capMicros) + " test is finished. It will not spend again.");
		}
		if ("ACTIVE".equals(settings.get("campaignStatus"))) {
			return Work.none("The ad is already running and stops at $" + dollars(capMicros) + ".");
		}
		long spent = settings.get("spentMicros") instanceof Number n ? n.longValue() : 0;
		int left = dollars(Math.max(0, capMicros - spent));
		return new Work(true, "Up to $" + left, "Runs a Pinterest ad at $"
				+ dollars(pinterestProperties.getPaidDailyBudgetMicros())
				+ " a day until the limit. Pinterest bills your ad account.", 0, 0, left);
	}

	record Work(boolean isNew, String amount, String detail, int pins, long emails, int spendUsd) {

		static Work of(String amount, String detail) {
			return new Work(true, amount, detail, 0, 0, 0);
		}

		static Work none(String detail) {
			return new Work(false, NOTHING_NEW, detail, 0, 0, 0);
		}
	}

	/** Rounded up, so the limit shown is never below what can be spent. */
	private static int dollars(long micros) {
		return (int) Math.ceilDiv(micros, 1_000_000L);
	}

	private static String count(long number, String noun) {
		return number + " " + noun + (number == 1 ? "" : "s");
	}

	private static String length(Duration time) {
		if (time.toHours() >= 24) {
			return count(time.toDays(), "day");
		}
		return time.toMinutes() >= 60 ? count(time.toHours(), "hour") : count(Math.max(1, time.toMinutes()), "minute");
	}

	private Map<String, Object> settings(RelayChannel channel) {
		if (channel.getSettingsJson() == null || channel.getSettingsJson().isBlank()) {
			return Map.of();
		}
		try {
			return objectMapper.readValue(channel.getSettingsJson(), new TypeReference<>() {
			});
		}
		catch (Exception ex) {
			return Map.of();
		}
	}
}
