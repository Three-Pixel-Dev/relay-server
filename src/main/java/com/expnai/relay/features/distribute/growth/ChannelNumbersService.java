package com.expnai.relay.features.distribute.growth;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.repository.RelayDistributeEventRepository;
import com.expnai.relay.domain.repository.RelaySubscriberRepository;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.ChannelNumberDto;

import lombok.RequiredArgsConstructor;

/** The three numbers each channel card shows. "—" means the outside service does not give it. */
@Service
@RequiredArgsConstructor
public class ChannelNumbersService {

	private static final String UNKNOWN = "—";

	private final RelayDistributeEventRepository events;
	private final RelaySubscriberRepository subscribers;

	public List<ChannelNumberDto> numbers(RelayChannel channel, Map<String, Object> settings) {
		Long productId = channel.getProduct().getId();
		String type = channel.getChannelType().toLowerCase(Locale.ROOT);
		Map<?, ?> stats = settings.get("stats") instanceof Map<?, ?> map ? map : Map.of();
		return switch (type) {
			case "seo" -> of("Listing views", views(productId, type), "Favourites", UNKNOWN, "Sales", UNKNOWN);
			case "pinterest" -> of("Impressions", count(stats.get("impressions")),
					"Clicks", count(stats.get("clicks")), "Saves", count(stats.get("saves")));
			case "leads" -> of("Visitors", views(productId, type),
					"Subscribers", String.valueOf(
							subscribers.countByProductIdAndConfirmedAtIsNotNullAndUnsubscribedAtIsNull(productId)),
					"Sales from email", UNKNOWN);
			case "relay" -> of("Issue readers", String.valueOf(subscribers
					.countByProductIdAndConfirmedAtIsNotNullAndUnsubscribedAtIsNull(SubscriberService.DISCOVERY)),
					"Clicks", String.valueOf(channel.getClicks() != null ? channel.getClicks() : 0),
					"Sales", UNKNOWN);
			case "affiliates" -> of("Affiliates", UNKNOWN, "Clicks", UNKNOWN, "Sales", UNKNOWN);
			case "paid" -> paid(productId, settings);
			default -> List.of();
		};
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

	/** Text extras shown under a card: the affiliate pitch and creators, or title-test suggestions. */
	public static Map<String, Object> extras(Map<String, Object> settings) {
		Map<String, Object> out = new LinkedHashMap<>();
		for (String key : List.of("pitch", "creators", "suggestedTags", "buyerTerms")) {
			if (settings.get(key) != null) {
				out.put(key, settings.get(key));
			}
		}
		return out.isEmpty() ? null : out;
	}
}
