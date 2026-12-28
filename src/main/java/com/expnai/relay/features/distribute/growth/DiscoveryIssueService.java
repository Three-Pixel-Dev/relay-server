package com.expnai.relay.features.distribute.growth;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayDiscoveryFeature;
import com.expnai.relay.domain.entity.RelayDistributeJob;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelaySubscriber;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayDiscoveryFeatureRepository;
import com.expnai.relay.domain.repository.RelaySubscriberRepository;
import com.expnai.relay.features.distribute.discovery.RelayDiscoveryService;
import com.expnai.relay.features.subscription.service.SubscriptionAccessService;

import lombok.RequiredArgsConstructor;

/** The storefront list, and the weekly "new products" email (Thursdays, 14:00 UTC) of approved products. */
@Service
@RequiredArgsConstructor
public class DiscoveryIssueService implements DistributeJobHandler {

	public static final String JOB = "discovery_email";

	private final RelayChannelRepository channels;
	private final RelayDiscoveryFeatureRepository features;
	private final RelaySubscriberRepository subscribers;
	private final DistributeJobService jobs;
	private final DistributeMailService mail;
	private final DistributeProductReader reader;
	private final DistributeLinks links;
	private final SubscriptionAccessService subscriptionAccess;

	public record Item(Long productId, String title, String author, String link) {
	}

	/** Every product whose seller has the channel on, newest first. It stays until the seller turns it off. */
	@Transactional(readOnly = true)
	public List<Item> shelf() {
		return onShelf().stream().map(this::item).toList();
	}

	/** The products approved for that week's email, as long as they are still on the storefront. */
	@Transactional(readOnly = true)
	public List<Item> items(String weekKey) {
		List<RelayDiscoveryFeature> approved = features.findByWeekKeyOrderByPositionAscIdAsc(weekKey);
		if (approved.isEmpty()) {
			return List.of();
		}
		Map<Long, RelayChannel> onShelf = onShelf().stream()
				.collect(Collectors.toMap(c -> c.getProduct().getId(), Function.identity(), (a, b) -> a));
		return approved.stream()
				.map(feature -> onShelf.get(feature.getProduct().getId()))
				.filter(Objects::nonNull)
				.map(this::item)
				.toList();
	}

	/** Like the other channels, it pauses while the seller has no plan. */
	private List<RelayChannel> onShelf() {
		Map<Long, Boolean> plans = new HashMap<>();
		return channels.findOnWithProduct("relay").stream()
				.filter(c -> c.getProduct().getUser() != null
						&& plans.computeIfAbsent(c.getProduct().getUser().getId(), subscriptionAccess::hasActivePlan))
				.toList();
	}

	private Item item(RelayChannel channel) {
		RelayProduct product = channel.getProduct();
		return new Item(product.getId(), reader.title(product), reader.author(product),
				links.tracked(channel.getId(), product.getId(), "relay"));
	}

	@Transactional
	public void queueIssue() {
		queueIssue(ZonedDateTime.now(ZoneOffset.UTC));
	}

	void queueIssue(ZonedDateTime now) {
		String week = RelayDiscoveryService.weekKey(now.toLocalDate());
		boolean stillOpen = week.equals(RelayDiscoveryService.nextIssueWeek(now));
		if (stillOpen || !mail.isConfigured() || items(week).isEmpty()) {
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
