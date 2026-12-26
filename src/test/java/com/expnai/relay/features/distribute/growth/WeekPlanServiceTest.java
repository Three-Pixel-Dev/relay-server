package com.expnai.relay.features.distribute.growth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.ZonedDateTime;

import org.junit.jupiter.api.Test;

import com.expnai.relay.domain.entity.RelayChannel;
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
	private final WeekPlanService service = new WeekPlanService(subscribers,
			mock(RelayDiscoveryFeatureRepository.class), mock(RelayPromoAssetRepository.class),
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
	}

	@Test
	void readersWithoutTheSequenceGetFiveEmailsEach() {
		when(subscribers.countActiveWithoutJob(5L, LeadSequenceService.JOB)).thenReturn(3L);
		assertEquals(15, plan("leads", 0, null).emails());
	}

	@Test
	void theWeeklyEmailCountsOnlyReadersStillWaitingForIt() {
		RelayChannel channel = channel("relay", 0, null);
		when(subscribers.countActiveWithoutJobData(any(), anyString(), anyString())).thenReturn(1L);
		var wednesday = service.discovery(channel, ZonedDateTime.parse("2026-12-23T10:00:00Z"));
		assertEquals("1 email", wednesday.amount());
		assertTrue(wednesday.detail().contains("on Thursday"));
		assertTrue(service.discovery(channel, ZonedDateTime.parse("2026-12-26T10:00:00Z")).detail().contains("today"));

		when(subscribers.countActiveWithoutJobData(any(), anyString(), anyString())).thenReturn(0L);
		when(subscribers.countByProductIdAndConfirmedAtIsNotNullAndUnsubscribedAtIsNull(eq(0L))).thenReturn(1L);
		assertTrue(service.discovery(channel, ZonedDateTime.parse("2026-12-26T10:00:00Z")).detail()
				.contains("already gone out"));
	}
}
