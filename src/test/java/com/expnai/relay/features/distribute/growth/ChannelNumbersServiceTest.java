package com.expnai.relay.features.distribute.growth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Method;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.repository.query.parser.PartTree;

import com.expnai.relay.domain.entity.RelayAffiliateCreator;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayDistributeEvent;
import com.expnai.relay.domain.entity.RelayOrder;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.repository.RelayAffiliateCreatorRepository;
import com.expnai.relay.domain.repository.RelayDistributeEventRepository;
import com.expnai.relay.domain.repository.RelayOrderRepository;
import com.expnai.relay.domain.repository.RelaySubscriberRepository;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.ChannelNumberDto;

class ChannelNumbersServiceTest {

	private static final Instant START = Instant.now().minusSeconds(1000);
	private static final Instant SWITCH = START.plusSeconds(100);
	private static final Instant END = START.plusSeconds(200);

	/** Listing opens and link clicks. Before the test, three during A, two during B, one after the end. */
	private static final List<Instant> VIEWS = List.of(
			START.minusSeconds(5), START.plusSeconds(1), START.plusSeconds(2), START.plusSeconds(99),
			SWITCH, SWITCH.plusSeconds(5), END.plusSeconds(5));
	/** One during A, two during B. */
	private static final List<Instant> SALES = List.of(
			START.plusSeconds(50), SWITCH.plusSeconds(1), SWITCH.plusSeconds(2));

	private ChannelNumbersService service;
	private RelayChannel channel;
	private RelayOrderRepository orders;
	private final RelayAffiliateCreatorRepository creators = mock(RelayAffiliateCreatorRepository.class);

	@BeforeEach
	void setUp() {
		RelayDistributeEventRepository events = mock(RelayDistributeEventRepository.class);
		orders = mock(RelayOrderRepository.class);
		when(events.countByProductIdAndChannelTypeAndEventTypeIn(5L, "seo", List.of("view", "click")))
				.thenReturn((long) VIEWS.size());
		when(events.countByProductIdAndChannelTypeAndEventTypeInAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(
				eq(5L), eq("seo"), eq(List.of("view", "click")), any(), any()))
				.thenAnswer(call -> between(VIEWS, call.getArgument(3), call.getArgument(4)));
		when(orders.countMarketplaceSales(eq(5L), any(), any()))
				.thenAnswer(call -> between(SALES, call.getArgument(1), call.getArgument(2)));
		service = new ChannelNumbersService(events, mock(RelaySubscriberRepository.class), orders, creators);

		RelayProduct product = new RelayProduct();
		product.setId(5L);
		channel = new RelayChannel();
		channel.setChannelType("seo");
		channel.setProduct(product);
	}

	@Test
	void whileTitleAIsLiveTheCardShowsTitleAOnly() {
		Map<String, Object> settings = test("A", null, null, null);

		assertEquals("Listing views 6, Sales 3", text(service.numbers(channel, settings)));
		assertNull(service.titleResult(channel, settings, "A"));
		assertNull(service.titleResult(channel, settings, "B"));
	}

	@Test
	void whileTitleBIsLiveTheCardShowsBAndKeepsAsResult() {
		Map<String, Object> settings = test("B", SWITCH, null, null);

		assertEquals("Listing views 3, Sales 2", text(service.numbers(channel, settings)));
		assertEquals("Listing views 3, Sales 1", text(service.titleResult(channel, settings, "A")));
		assertNull(service.titleResult(channel, settings, "B"));
	}

	@Test
	void afterTheTestTheCardShowsTheWinnerAndBothResults() {
		Map<String, Object> aWon = test("done", SWITCH, END, "A");
		assertEquals("Listing views 4, Sales 1", text(service.numbers(channel, aWon)));
		assertEquals("Listing views 3, Sales 1", text(service.titleResult(channel, aWon, "A")));
		assertEquals("Listing views 2, Sales 2", text(service.titleResult(channel, aWon, "B")));

		Map<String, Object> bWon = test("done", SWITCH, END, "B");
		assertEquals("Listing views 3, Sales 2", text(service.numbers(channel, bWon)));
	}

	@Test
	void aTestSwitchedBeforeTheRealTimeWasKeptUsesThePlannedOne() {
		Map<String, Object> settings = test("B", null, null, null);

		assertEquals("Listing views 3, Sales 1", text(service.titleResult(channel, settings, "A")));
	}

	@Test
	void withoutATestTheCardShowsAllViews() {
		assertEquals("Listing views 7, Sales 3", text(service.numbers(channel, Map.of())));
	}

	@Test
	void eachChannelShowsOnlyItsOwnSales() {
		when(orders.countByProductIdAndSaleChannel(5L, "relay")).thenReturn(2L);
		when(orders.countByProductIdAndSaleChannel(5L, "leads")).thenReturn(1L);

		channel.setChannelType("relay");
		assertEquals("Issue readers 0, Clicks 0, Sales 2", text(service.numbers(channel, Map.of())));
		channel.setChannelType("leads");
		assertEquals("Visitors 0, Subscribers 0, Sales from email 1", text(service.numbers(channel, Map.of())));
	}

	@Test
	void affiliateSalesStayUnknownWhileWhopHasNotSaid() {
		channel.setChannelType("affiliates");
		assertEquals("Affiliates 0, Clicks 0, Sales 0", text(service.numbers(channel, Map.of())));

		when(orders.countByProductIdAndSaleChannelIsNull(5L)).thenReturn(1L);
		assertEquals("Affiliates 0, Clicks 0, Sales —", text(service.numbers(channel, Map.of())));

		when(orders.countByProductIdAndSaleChannel(5L, "affiliates")).thenReturn(4L);
		when(creators.countByProductIdAndClicksGreaterThan(5L, 0)).thenReturn(2L);
		channel.setClicks(9);
		assertEquals("Affiliates 2, Clicks 9, Sales 4", text(service.numbers(channel, Map.of())));
	}

	/** Mocks hide a misspelt query name, which would only fail when the app starts. */
	@Test
	void theCountQueriesNameRealFields() {
		parse(RelayDistributeEventRepository.class, RelayDistributeEvent.class);
		parse(RelayOrderRepository.class, RelayOrder.class);
		parse(RelayAffiliateCreatorRepository.class, RelayAffiliateCreator.class);
	}

	private static void parse(Class<?> repository, Class<?> entity) {
		for (Method method : repository.getDeclaredMethods()) {
			if (method.getName().startsWith("countBy")) {
				new PartTree(method.getName(), entity);
			}
		}
	}

	private static Map<String, Object> test(String phase, Instant switched, Instant ended, String winner) {
		Map<String, Object> ab = new HashMap<>();
		ab.put("phase", phase);
		ab.put("startedAt", START.toString());
		ab.put("switchAt", SWITCH.toString());
		ab.put("endsAt", END.toString());
		ab.put("switchedAt", switched != null ? switched.toString() : null);
		ab.put("completedAt", ended != null ? ended.toString() : null);
		ab.put("winner", winner);
		return Map.of("abTest", ab);
	}

	private static long between(List<Instant> times, Instant from, Instant to) {
		return times.stream().filter(t -> !t.isBefore(from) && t.isBefore(to)).count();
	}

	private static String text(List<ChannelNumberDto> numbers) {
		return numbers.stream().map(n -> n.label() + " " + n.value()).collect(Collectors.joining(", "));
	}
}
