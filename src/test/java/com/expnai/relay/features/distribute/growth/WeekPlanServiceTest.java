package com.expnai.relay.features.distribute.growth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.ZonedDateTime;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayDiscoveryFeature;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.repository.RelayDiscoveryFeatureRepository;
import com.expnai.relay.domain.repository.RelayPromoAssetRepository;
import com.expnai.relay.domain.repository.RelaySubscriberRepository;
import com.expnai.relay.features.distribute.config.DistributeSeoProperties;
import com.expnai.relay.features.distribute.dto.WeekPlanResponse;
import com.expnai.relay.features.pinterest.config.PinterestProperties;
import com.fasterxml.jackson.databind.ObjectMapper;

class WeekPlanServiceTest {

	private final RelaySubscriberRepository subscribers = mock(RelaySubscriberRepository.class);
	private final RelayDiscoveryFeatureRepository features = mock(RelayDiscoveryFeatureRepository.class);
	private final WeekPlanService service = new WeekPlanService(subscribers,
			features, mock(RelayPromoAssetRepository.class),
			new DistributeSeoProperties(), new PinterestProperties(), new ObjectMapper());

	private static RelayChannel channel(String type, int week, String settings) {
		RelayProduct product = new RelayProduct();
		product.setId(5L);
		RelayChannel channel = new RelayChannel();
		channel.setProduct(product);
		channel.setChannelType(type);
		channel.setWeekNumber(week);
		channel.setSettingsJson(settings);
		return channel;
	}

	private WeekPlanResponse plan(String type, int week, String settings) {
		return service.plan(channel(type, week, settings), null);
	}

	@Test
	void pinsFollowTheSixtyDayPlanToItsEnd() {
		assertEquals(14, plan("pinterest", 0, null).pins());
		// Eight weeks are 112 of the 120 pins.
		assertEquals("8 pins", plan("pinterest", 8, null).amount());
		assertFalse(plan("pinterest", 9, null).newWork());
	}

	@Test
	void theTitleTestIsNewWorkOnlyBeforeItStarts() {
		assertTrue(plan("seo", 0, "{}").detail().contains("7 days"));
		assertFalse(plan("seo", 1, "{\"abTest\":{\"status\":\"running\"}}").newWork());
		WeekPlanResponse done = plan("seo", 1, "{\"abTest\":{\"status\":\"complete\",\"winner\":\"B\"}}");
		assertFalse(done.newWork());
		assertTrue(done.detail().contains("Title B stays"));
	}

	@Test
	void aPaidTestShowsWhatIsLeftToSpend() {
		assertEquals(50, plan("paid", 0, "{\"campaignStatus\":\"NOT_STARTED\"}").spendUsd());
		assertEquals(38, plan("paid", 1, "{\"campaignStatus\":\"PAUSED\",\"spentMicros\":12500000}").spendUsd());
		assertEquals(0, plan("paid", 1, "{\"campaignStatus\":\"ACTIVE\"}").spendUsd());
		assertFalse(plan("paid", 1, "{\"hardStopped\":true}").newWork());

		WeekPlanResponse failed = plan("paid", 1, "{\"campaignStatus\":\"FAILED\"}");
		assertTrue(failed.newWork());
		assertTrue(failed.detail().contains("adults 18+ in the United States"));
		assertTrue(failed.detail().contains("Pinterest bills your ad account"));

		WeekPlanResponse rejected = plan("paid", 1, "{\"campaignStatus\":\"REJECTED\"}");
		assertTrue(rejected.newWork());
		assertTrue(rejected.detail().contains("rejected"));

		WeekPlanResponse pausePendingOnActive = plan("paid", 1,
				"{\"campaignStatus\":\"ACTIVE\",\"pausePending\":true}");
		assertTrue(pausePendingOnActive.newWork());
		assertFalse(plan("paid", 1, "{\"campaignStatus\":\"STARTING\"}").newWork());
	}

	@Test
	void readersWithoutTheSequenceGetFiveEmailsEach() {
		when(subscribers.countActiveWithoutJob(5L, LeadSequenceService.JOB)).thenReturn(3L);
		assertEquals(15, plan("leads", 0, null).emails());
	}

	@Test
	void discoverySaysWhichThursdayEmailTheApprovalIsFor() {
		RelayChannel channel = channel("relay", 0, null);
		ZonedDateTime monday = ZonedDateTime.parse("2026-12-28T10:00:00Z");
		assertTrue(service.discovery(channel, monday).detail().contains("no readers yet"));

		when(subscribers.countByProductIdAndConfirmedAtIsNotNullAndUnsubscribedAtIsNull(eq(0L))).thenReturn(1L);
		assertEquals("1 email", service.discovery(channel, monday).amount());
		assertTrue(service.discovery(channel, monday).detail().contains("on Thursday, December 31."));
		// Thursday's email is out, so an approval on Saturday is for the next one.
		assertTrue(service.discovery(channel, ZonedDateTime.parse("2027-01-02T10:00:00Z")).detail()
				.contains("on Thursday, January 7."));

		when(features.findByProductIdAndWeekKey(5L, "2026-W53")).thenReturn(Optional.of(new RelayDiscoveryFeature()));
		assertFalse(service.discovery(channel, monday).isNew());
	}
}
