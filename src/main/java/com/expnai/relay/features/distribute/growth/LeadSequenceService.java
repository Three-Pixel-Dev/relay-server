package com.expnai.relay.features.distribute.growth;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayDistributeJob;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelaySection;
import com.expnai.relay.domain.entity.RelaySubscriber;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelaySubscriberRepository;

import lombok.RequiredArgsConstructor;

/**
 * The 5-email sequence each new reader gets, then a short second one for the seller's next product.
 * Every line comes from the product itself, so nothing is claimed that RelayGuy does not know.
 */
@Service
@RequiredArgsConstructor
public class LeadSequenceService implements DistributeJobHandler {

	public static final String JOB = "lead_email";
	static final int EMAILS = 5;

	private final DistributeJobService jobs;
	private final DistributeMailService mail;
	private final DistributeProductReader reader;
	private final DistributeLinks links;
	private final RelaySubscriberRepository subscribers;
	private final RelayProductRepository products;
	private final RelayChannelRepository channels;

	public record Email(String subject, String body) {
	}

	/** One email a day for five days. Safe to call again: each step is queued once. */
	@Transactional
	public void start(RelaySubscriber subscriber) {
		for (int step = 0; step < EMAILS; step++) {
			jobs.schedule(subscriber.getProductId(), JOB, subscriber.getId(),
					Instant.now().plus(Duration.ofDays(step)),
					"lead:" + subscriber.getProductId() + ":" + subscriber.getId() + ":" + step,
					String.valueOf(step));
		}
	}

	@Transactional
	public void startForAll(Long productId) {
		subscribers.findByProductIdAndConfirmedAtIsNotNullAndUnsubscribedAtIsNull(productId).forEach(this::start);
	}

	@Override
	public String jobType() {
		return JOB;
	}

	@Transactional
	@Override
	public String run(RelayDistributeJob job) {
		RelaySubscriber subscriber = subscribers.findById(job.getSubscriberId()).orElse(null);
		RelayProduct product = products.findById(job.getProductId()).orElse(null);
		if (subscriber == null || !subscriber.isActive() || product == null) {
			return "skipped: unsubscribed or product removed";
		}
		if (reader.channel(product.getId(), "leads") == null) {
			return "skipped: channel off";
		}
		boolean next = !Objects.equals(subscriber.getProductId(), product.getId());
		int step = Integer.parseInt(job.getData());
		Email email = compose(product, step, next);
		mail.sendScheduled(subscriber.getEmail(), email.subject(), email.body(), subscriber.getToken());
		if (!next && step == EMAILS - 1) {
			startNext(subscriber, product);
		}
		return "sent: " + email.subject();
	}

	Email compose(RelayProduct product, int step, boolean next) {
		String title = reader.title(product);
		String author = reader.author(product);
		String checkout = links.buy(reader.channel(product.getId(), "leads"), reader.checkoutUrl(product.getId()));
		List<RelaySection> sections = reader.writtenSections(product.getId());
		String buy = checkout != null
				? "\n\nGet the full " + title + ":\n" + checkout
				: "";
		if (next) {
			return step == 0
					? new Email("Also from " + author + ": " + title,
							author + " has another product: " + title + "." + contents(sections) + buy)
					: new Email("A page from " + title, preview(sections, 0) + buy);
		}
		return switch (step) {
			case 0 -> new Email("Your free sample of " + title,
					"Here is your free one-page sample of " + title + " by " + author + ":\n"
							+ links.sample(product.getId()));
			case 1 -> new Email("From " + title + ": " + heading(sections, 0), preview(sections, 0) + buy);
			case 2 -> new Email("What is inside " + title, "The full product covers:" + contents(sections) + buy);
			case 3 -> new Email("From " + title + ": " + heading(sections, 1), preview(sections, 1) + buy);
			default -> new Email(title + " is ready when you are",
					"If the sample was useful, the full " + title + " is here." + buy);
		};
	}

	/** The "second sequence": two emails about the seller's next product that has this channel on. */
	private void startNext(RelaySubscriber subscriber, RelayProduct product) {
		for (RelayChannel channel : channels.findByChannelTypeIgnoreCaseAndEnabledTrue("leads")) {
			RelayProduct other = channel.getProduct();
			if (other == null || other.getId().equals(product.getId())
					|| !other.getUser().getId().equals(product.getUser().getId())
					|| channel.getWeekNumber() == null || channel.getWeekNumber() == 0) {
				continue;
			}
			for (int step = 0; step < 2; step++) {
				jobs.schedule(other.getId(), JOB, subscriber.getId(),
						Instant.now().plus(Duration.ofDays(3 + 2L * step)),
						"lead:" + other.getId() + ":" + subscriber.getId() + ":next" + step,
						String.valueOf(step));
			}
			return;
		}
	}

	private static String heading(List<RelaySection> sections, int index) {
		return sections.isEmpty() ? "a first look" : sections.get(Math.min(index, sections.size() - 1)).getTitle();
	}

	private static String preview(List<RelaySection> sections, int index) {
		if (sections.isEmpty()) {
			return "";
		}
		RelaySection section = sections.get(Math.min(index, sections.size() - 1));
		return section.getTitle() + "\n\n" + DistributeProductReader.excerpt(section.getText(), 900);
	}

	private static String contents(List<RelaySection> sections) {
		StringBuilder list = new StringBuilder();
		sections.stream().limit(12).forEach(s -> list.append("\n- ").append(s.getTitle()));
		return list.toString();
	}
}
