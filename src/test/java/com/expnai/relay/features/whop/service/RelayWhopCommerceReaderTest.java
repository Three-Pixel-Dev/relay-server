package com.expnai.relay.features.whop.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.expnai.relay.domain.entity.RelayOrder;
import com.expnai.relay.domain.repository.RelayListingRepository;
import com.expnai.relay.domain.repository.RelayOrderRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.product.dto.response.RelayProductResponse;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.MetricsDto;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.OrderDto;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PromoteStateDto;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PublishStateDto;

class RelayWhopCommerceReaderTest {

	@Test
	void netRevenueSumsRecordedPayouts() {
		assertEquals(1.14, RelayWhopCommerceReader.netRevenue(List.of(order("1.00", "0.57"), order("1.00", "0.57"))));
	}

	@Test
	void netRevenueStaysUnknownWhenAnyPayoutIsMissing() {
		assertNull(RelayWhopCommerceReader.netRevenue(List.of(order("1.00", "0.57"), order("1.00", null))));
	}

	@Test
	void enrichExposesGrossAndNet() {
		RelayWhopProductRepository whopProducts = mock(RelayWhopProductRepository.class);
		RelayOrderRepository orders = mock(RelayOrderRepository.class);
		when(whopProducts.findByProductId(9L)).thenReturn(Optional.empty());
		when(orders.findByProductIdOrderByOrderedAtDesc(9L)).thenReturn(List.of(order("1.00", "0.57")));
		RelayWhopCommerceReader reader = new RelayWhopCommerceReader(whopProducts, mock(RelayListingRepository.class), orders);

		RelayProductResponse out = reader.enrich(baseResponse(), 9L);

		assertEquals(1, out.metrics().sales());
		assertEquals(1.0, out.metrics().revenue());
		assertEquals(0.57, out.metrics().netRevenue());
		OrderDto order = (OrderDto) out.orders().get(0);
		assertEquals(1.0, order.amt());
		assertEquals(0.57, order.net());
	}

	private static RelayOrder order(String gross, String net) {
		RelayOrder order = new RelayOrder();
		order.setAmount(new BigDecimal(gross));
		order.setNetAmount(net == null ? null : new BigDecimal(net));
		order.setSource("whop");
		order.setOrderedAt(Instant.parse("2026-12-17T10:00:00Z"));
		return order;
	}

	private static RelayProductResponse baseResponse() {
		return new RelayProductResponse(
				"9", "n", "", "guided", false, "", "", null, List.of(), null, null, List.of(), List.of(), null, null, null, java.util.Map.of(),
				List.of(), 0, null, null, null, List.of(), "distribute", 7, List.of(), List.of(),
				new PublishStateDto(List.of(), java.util.Map.of(), java.util.Map.of(), null, "todo", null),
				java.util.Map.of(),
				new PromoteStateDto(List.of(), "todo", false),
				new MetricsDto(0, 0.0, 0, 0),
				BigDecimal.ZERO, null, true, null, null, null, false, "t", "t");
	}
}
