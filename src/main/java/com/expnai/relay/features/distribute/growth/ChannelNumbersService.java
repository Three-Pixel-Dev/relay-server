package com.expnai.relay.features.distribute.growth;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.repository.RelayAffiliateCreatorRepository;
import com.expnai.relay.domain.repository.RelayDistributeEventRepository;
import com.expnai.relay.domain.repository.RelayOrderRepository;
import com.expnai.relay.domain.repository.RelaySubscriberRepository;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.ChannelNumberDto;

import lombok.RequiredArgsConstructor;

/** The three numbers each channel card shows. "—" means the outside service does not give it. */
@Service
@RequiredArgsConstructor
public class ChannelNumbersService {

	private static final String UNKNOWN = "—";

	/**
	 * Opening the listing on Whop, or the tracked link. The link goes straight to Whop's checkout,
	 * which reports no view of its own, so its click is the visit.
	 */
	private static final List<String> LISTING_VISITS = List.of("view", "click");

	private final RelayDistributeEventRepository events;
	private final RelaySubscriberRepository subscribers;
	private final RelayOrderRepository orders;
	private final RelayAffiliateCreatorRepository creators;

	public List<ChannelNumberDto> numbers(RelayChannel channel, Map<String, Object> settings) {
		Long productId = channel.getProduct().getId();
		String type = channel.getChannelType().toLowerCase(Locale.ROOT);
		Map<?, ?> stats = settings.get("stats") instanceof Map<?, ?> map ? map : Map.of();
		return switch (type) {
			case "seo" -> seo(productId, settings);
			case "pinterest" -> of("Impressions", count(stats.get("impressions")),
					"Clicks", count(stats.get("clicks")), "Saves", count(stats.get("saves")));
			case "leads" -> of("Visitors", views(productId, type),
					"Subscribers", String.valueOf(
							subscribers.countByProductIdAndConfirmedAtIsNotNullAndUnsubscribedAtIsNull(productId)),
					"Sales from email", sales(productId, type));
			case "relay" -> of("Issue readers", String.valueOf(subscribers
					.countByProductIdAndConfirmedAtIsNotNullAndUnsubscribedAtIsNull(SubscriberService.DISCOVERY)),
					"Clicks", String.valueOf(channel.getClicks() != null ? channel.getClicks() : 0),
					"Sales", sales(productId, type));
			case "affiliates" -> of(
					"Affiliates", String.valueOf(creators.countByProductIdAndClicksGreaterThan(productId, 0)),
					"Clicks", String.valueOf(channel.getClicks() != null ? channel.getClicks() : 0),
					"Sales", affiliateSales(productId));
			case "paid" -> paid(productId, settings);
			default -> List.of();
		};
	}

	/** The live title's numbers: A, then B, then the winner, which stays on the listing. */
	private List<ChannelNumberDto> seo(Long productId, Map<String, Object> settings) {
		TitleTest test = TitleTest.of(settings);
		if (test == null) {
			return of("Listing views", String.valueOf(events.countByProductIdAndChannelTypeAndEventTypeIn(
					productId, "seo", LISTING_VISITS)), "Sales", String.valueOf(titleSales(productId, Instant.EPOCH, Instant.now())));
		}
		Instant now = Instant.now();
		if (test.endedAt() != null) {
			boolean b = "B".equals(test.winner());
			long views = b ? 0 : titleViews(productId, test.startedAt(), test.switchedAt());
			long sales = b ? 0 : titleSales(productId, test.startedAt(), test.switchedAt());
			Instant from = b ? test.switchedAt() : test.endedAt();
			return title(views + titleViews(productId, from, now), sales + titleSales(productId, from, now));
		}
		Instant from = test.switchedAt() != null ? test.switchedAt() : test.startedAt();
		return title(titleViews(productId, from, now), titleSales(productId, from, now));
	}

	/** What a title got during its half of the test; null until that half is over. */
	public List<ChannelNumberDto> titleResult(RelayChannel channel, Map<String, Object> settings, String id) {
		TitleTest test = TitleTest.of(settings);
		if (test == null) {
			return null;
		}
		boolean b = "B".equals(id);
		Instant from = b ? test.switchedAt() : test.startedAt();
		Instant to = b ? test.endedAt() : test.switchedAt();
		if (from == null || to == null) {
			return null;
		}
		Long productId = channel.getProduct().getId();
		return title(titleViews(productId, from, to), titleSales(productId, from, to));
	}

	private long titleViews(Long productId, Instant from, Instant to) {
		return events.countByProductIdAndChannelTypeAndEventTypeInAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(
				productId, "seo", LISTING_VISITS, from, to);
	}

	/** Sales brought by the listing itself. Those from another channel's link are on that channel's card. */
	private long titleSales(Long productId, Instant from, Instant to) {
		return orders.countMarketplaceSales(productId, from, to);
	}

	private String sales(Long productId, String type) {
		return String.valueOf(orders.countByProductIdAndSaleChannel(productId, type));
	}

	/** Unknown rather than 0 while a sale is waiting for Whop to say if an affiliate brought it. */
	private String affiliateSales(Long productId) {
		long found = orders.countByProductIdAndSaleChannel(productId, "affiliates");
		return found == 0 && orders.countByProductIdAndSaleChannelIsNull(productId) > 0
				? UNKNOWN
				: String.valueOf(found);
	}

	private static List<ChannelNumberDto> title(long views, long sales) {
		return of("Listing views", String.valueOf(views), "Sales", String.valueOf(sales));
	}

	/** When each title was on the listing. switchedAt is null while A is live, endedAt until the test is over. */
	private record TitleTest(Instant startedAt, Instant switchedAt, Instant endedAt, String winner) {

		static TitleTest of(Map<String, Object> settings) {
			if (!(settings.get("abTest") instanceof Map<?, ?> ab)) {
				return null;
			}
			Instant startedAt = instant(ab.get("startedAt"));
			if (startedAt == null) {
				return null;
			}
			boolean done = "done".equals(ab.get("phase"));
			Instant switchedAt = null;
			if (done || "B".equals(ab.get("phase"))) {
				// Tests that switched before the real time was kept only have the planned one.
				switchedAt = instant(ab.get("switchedAt"));
				if (switchedAt == null) {
					switchedAt = instant(ab.get("switchAt"));
				}
			}
			Instant endedAt = null;
			if (done) {
				endedAt = instant(ab.get("completedAt"));
				if (endedAt == null) {
					endedAt = instant(ab.get("endsAt"));
				}
			}
			if (done && (switchedAt == null || endedAt == null)) {
				return null;
			}
			return new TitleTest(startedAt, switchedAt, endedAt, String.valueOf(ab.get("winner")));
		}

		private static Instant instant(Object value) {
			try {
				return value != null ? Instant.parse(String.valueOf(value)) : null;
			}
			catch (java.time.format.DateTimeParseException ex) {
				return null;
			}
		}
	}

	private List<ChannelNumberDto> paid(Long productId, Map<String, Object> settings) {
		long micros = settings.get("spentMicros") instanceof Number n ? n.longValue() : 0;
		long leads = subscribers.countByProductIdAndSourceAndConfirmedAtIsNotNull(productId, "paid");
		double spend = micros / 1_000_000d;
		return of("Spend", String.format(Locale.ROOT, "$%.2f", spend),
				"Leads", String.valueOf(leads),
				"Cost / lead", leads > 0 ? String.format(Locale.ROOT, "$%.2f", spend / leads) : UNKNOWN);
	}

	private String views(Long productId, String type) {
		return String.valueOf(events.countByProductIdAndChannelTypeAndEventType(productId, type, "view"));
	}

	private static String count(Object value) {
		return value instanceof Number n ? String.valueOf(n.longValue()) : "0";
	}

	private static List<ChannelNumberDto> of(String... pairs) {
		List<ChannelNumberDto> out = new ArrayList<>();
		for (int i = 0; i + 1 < pairs.length; i += 2) {
			out.add(new ChannelNumberDto(pairs[i], pairs[i + 1]));
		}
		return out;
	}

	/** Text extras shown under a card: the affiliate pitch, or title-test suggestions. */
	public static Map<String, Object> extras(Map<String, Object> settings) {
		Map<String, Object> out = new LinkedHashMap<>();
		for (String key : List.of("pitch", "suggestedTags", "buyerTerms")) {
			if (settings.get(key) != null) {
				out.put(key, settings.get(key));
			}
		}
		return out.isEmpty() ? null : out;
	}
}
