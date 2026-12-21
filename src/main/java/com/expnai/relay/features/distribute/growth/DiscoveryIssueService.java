package com.expnai.relay.features.distribute.growth;

import java.time.DayOfWeek;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayDiscoveryFeature;
import com.expnai.relay.domain.entity.RelayDistributeJob;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelaySubscriber;
import com.expnai.relay.domain.repository.RelayDiscoveryFeatureRepository;
import com.expnai.relay.domain.repository.RelaySubscriberRepository;
import com.expnai.relay.features.distribute.discovery.RelayDiscoveryService;

import lombok.RequiredArgsConstructor;

/** The weekly "new products" email (Thursdays, 14:00 UTC) and the storefront list behind it. */
@Service
@RequiredArgsConstructor
public class DiscoveryIssueService implements DistributeJobHandler {

	public static final String JOB = "discovery_email";

	private final RelayDiscoveryFeatureRepository features;
	private final RelaySubscriberRepository subscribers;
	private final DistributeJobService jobs;
	private final DistributeMailService mail;
	private final DistributeProductReader reader;
	private final DistributeLinks links;

	public record Item(Long productId, String title, String author, String link) {
	}

	/** This week's featured products whose sellers still have the channel on. */
	@Transactional(readOnly = true)
	public List<Item> items(String weekKey) {
		return features.findByWeekKeyOrderByPositionAscIdAsc(weekKey).stream()
				.map(this::item)
				.filter(java.util.Objects::nonNull)
				.toList();
	}

	private Item item(RelayDiscoveryFeature feature) {
		RelayProduct product = feature.getProduct();
		if (product == null) {
			return null;
		}
		RelayChannel channel = reader.channel(product.getId(), "relay");
		return channel == null
				? null
				: new Item(product.getId(), reader.title(product), reader.author(product),
						links.tracked(channel.getId(), product.getId(), "relay"));
	}

	@Scheduled(fixedDelayString = "${relay.distribute.discovery-poll-ms:3600000}")
	@Transactional
	public void queueIssue() {
		ZonedDateTime now = ZonedDateTime.now(ZoneOffset.UTC);
		int day = now.getDayOfWeek().getValue();
		boolean due = day > DayOfWeek.THURSDAY.getValue()
				|| (day == DayOfWeek.THURSDAY.getValue() && now.getHour() >= 14);
		String week = RelayDiscoveryService.currentWeekKey();
		if (!due || !mail.isConfigured() || items(week).isEmpty()) {
			return;
		}
		for (RelaySubscriber subscriber : subscribers
				.findByProductIdAndConfirmedAtIsNotNullAndUnsubscribedAtIsNull(SubscriberService.DISCOVERY)) {
			jobs.schedule(SubscriberService.DISCOVERY, JOB, subscriber.getId(), now.toInstant(),
					"issue:" + week + ":" + subscriber.getId(), week);
		}
	}

	@Override
	public String jobType() {
		return JOB;
	}

	@Transactional
	@Override
	public String run(RelayDistributeJob job) {
		RelaySubscriber subscriber = subscribers.findById(job.getSubscriberId()).orElse(null);
		List<Item> items = items(job.getData());
		if (subscriber == null || !subscriber.isActive() || items.isEmpty()) {
			return "skipped";
		}
		StringBuilder body = new StringBuilder("New products on RelayGuy this week:\n");
		items.forEach(i -> body.append('\n').append(i.title()).append(" by ").append(i.author())
				.append('\n').append(i.link()).append('\n'));
		body.append("\nSee them all: ").append(links.storefront());
		mail.sendScheduled(subscriber.getEmail(), "New on RelayGuy this week", body.toString(), subscriber.getToken());
		return "sent";
	}
}
