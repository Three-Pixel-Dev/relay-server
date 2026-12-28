package com.expnai.relay.features.distribute.growth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayDiscoveryFeature;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelaySubscriber;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayDiscoveryDigestRepository;
import com.expnai.relay.domain.repository.RelayDiscoveryFeatureRepository;
import com.expnai.relay.domain.repository.RelaySubscriberRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.distribute.discovery.RelayDiscoveryService;
import com.expnai.relay.features.subscription.service.SubscriptionAccessService;

class DiscoveryIssueServiceTest {

	private static final ZonedDateTime MONDAY = ZonedDateTime.parse("2026-12-28T10:00:00Z");
	private static final ZonedDateTime THURSDAY_BEFORE = ZonedDateTime.parse("2026-12-31T13:59:59Z");
	private static final ZonedDateTime THURSDAY_SENT = ZonedDateTime.parse("2026-12-31T14:00:00Z");

	private final RelayChannelRepository channels = mock(RelayChannelRepository.class);
	private final RelayDiscoveryFeatureRepository features = mock(RelayDiscoveryFeatureRepository.class);
	private final RelaySubscriberRepository subscribers = mock(RelaySubscriberRepository.class);
	private final DistributeJobService jobs = mock(DistributeJobService.class);
	private final DistributeMailService mail = mock(DistributeMailService.class);
	private final DistributeProductReader reader = mock(DistributeProductReader.class);
	private final SubscriptionAccessService plans = mock(SubscriptionAccessService.class);
	private final DiscoveryIssueService service = new DiscoveryIssueService(channels, features, subscribers, jobs,
			mail, reader, new DistributeLinks("https://web.test", "https://api.test"), plans);
	private final RelayDiscoveryDigestRepository digests = mock(RelayDiscoveryDigestRepository.class);
	private final RelayDiscoveryService discovery = new RelayDiscoveryService(features,
			digests, mock(RelayBrandRepository.class),
			mock(RelayWhopProductRepository.class), plans);

	private final RelayChannel first = channel(1L);
	private final RelayChannel second = channel(4L);

	private static RelayChannel channel(Long productId) {
		RelayUser owner = new RelayUser();
		owner.setId(productId * 10);
		RelayProduct product = new RelayProduct();
		product.setId(productId);
		product.setUser(owner);
		RelayChannel channel = new RelayChannel();
		channel.setId(productId + 100);
		channel.setProduct(product);
		channel.setChannelType("relay");
		return channel;
	}

	private static RelayDiscoveryFeature approved(RelayChannel channel) {
		RelayDiscoveryFeature feature = new RelayDiscoveryFeature();
		feature.setProduct(channel.getProduct());
		return feature;
	}

	@BeforeEach
	void setUp() {
		when(channels.findOnWithProduct("relay")).thenReturn(List.of(second, first));
		when(plans.hasActivePlan(any())).thenReturn(true);
		when(mail.isConfigured()).thenReturn(true);
	}

	@Test
	void theStorefrontShowsEveryProductThatIsOnWithoutAnApproval() {
		assertEquals(List.of(4L, 1L), service.shelf().stream().map(DiscoveryIssueService.Item::productId).toList());

		when(plans.hasActivePlan(40L)).thenReturn(false);
		assertEquals(List.of(1L), service.shelf().stream().map(DiscoveryIssueService.Item::productId).toList());
	}

	@Test
	void theEmailHasOnlyApprovedProductsThatAreStillOn() {
		RelayChannel turnedOff = channel(9L);
		List<RelayDiscoveryFeature> week = List.of(approved(turnedOff), approved(first));
		when(features.findByWeekKeyOrderByPositionAscIdAsc("2026-W53")).thenReturn(week);

		assertEquals(List.of(1L), service.items("2026-W53").stream().map(DiscoveryIssueService.Item::productId).toList());
		assertTrue(service.items("2026-W52").isEmpty());
	}

	@Test
	void theEmailIsQueuedOnThursdayAtTwo() {
		List<RelayDiscoveryFeature> week = List.of(approved(first));
		when(features.findByWeekKeyOrderByPositionAscIdAsc("2026-W53")).thenReturn(week);
		RelaySubscriber reader = mock(RelaySubscriber.class);
		when(reader.getId()).thenReturn(7L);
		when(subscribers.findByProductIdAndConfirmedAtIsNotNullAndUnsubscribedAtIsNull(any())).thenReturn(List.of(reader));

		service.queueIssue(THURSDAY_BEFORE);
		verify(jobs, never()).schedule(any(), anyString(), any(), any(), anyString(), anyString());

		service.queueIssue(THURSDAY_SENT);
		verify(jobs).schedule(any(), eq(DiscoveryIssueService.JOB), eq(7L), any(), eq("issue:2026-W53:7"), eq("2026-W53"));
	}

	@Test
	void anApprovalAfterTheEmailWentOutIsForTheNextOne() {
		assertEquals("2026-W53", RelayDiscoveryService.nextIssueWeek(MONDAY));
		assertEquals("2026-W53", RelayDiscoveryService.nextIssueWeek(THURSDAY_BEFORE));
		assertEquals("2027-W01", RelayDiscoveryService.nextIssueWeek(THURSDAY_SENT));

		when(digests.save(any())).thenAnswer(inv -> inv.getArgument(0));
		discovery.featureInNextIssue(first.getProduct(), Instant.parse("2026-12-26T11:20:00Z"));
		ArgumentCaptor<RelayDiscoveryFeature> saved = ArgumentCaptor.forClass(RelayDiscoveryFeature.class);
		verify(features).save(saved.capture());
		assertEquals("2026-W53", saved.getValue().getWeekKey());
	}

	@Test
	void theCardSaysWhichEmailTheProductIsIn() {
		assertTrue(discovery.cardNote(first, MONDAY).endsWith("Approve to add it to the email on Thursday, December 31."));

		when(features.findByProductIdAndWeekKey(1L, "2026-W53")).thenReturn(Optional.of(approved(first)));
		assertTrue(discovery.cardNote(first, MONDAY).endsWith("Also in the email on Thursday, December 31."));
		assertTrue(discovery.cardNote(first, THURSDAY_SENT).endsWith("the email on Thursday, January 7."));

		when(plans.hasActivePlan(10L)).thenReturn(false);
		assertFalse(discovery.cardNote(first, MONDAY).startsWith("On the"));
	}
}
