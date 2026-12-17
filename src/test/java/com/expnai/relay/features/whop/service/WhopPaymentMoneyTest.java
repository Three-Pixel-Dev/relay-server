package com.expnai.relay.features.whop.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

class WhopPaymentMoneyTest {

	private final ObjectMapper mapper = new ObjectMapper();

	@Test
	void readsGrossFromUsdTotalAndNetFromAmountAfterFees() throws Exception {
		var payment = mapper.readTree("""
				{"usd_total":{"amount":"1.00","currency":"usd"},
				"total":{"amount":"1.00","currency":"usd"},
				"amount_after_fees":{"amount":"0.57","currency":"usd"}}
				""");
		assertEquals(0, new BigDecimal("1.00").compareTo(WhopPaymentMoney.grossUsd(payment)));
		assertEquals(0, new BigDecimal("0.57").compareTo(WhopPaymentMoney.netUsd(payment)));
	}

	@Test
	void netStaysUnknownWhenWhopOmitsThePayout() throws Exception {
		var payment = mapper.readTree("{\"usd_total\":{\"amount\":\"1.00\",\"currency\":\"usd\"}}");
		assertEquals(0, new BigDecimal("1.00").compareTo(WhopPaymentMoney.grossUsd(payment)));
		assertNull(WhopPaymentMoney.netUsd(payment));
	}

	@Test
	void nonUsdPayoutIsNotTreatedAsDollars() throws Exception {
		var payment = mapper.readTree("""
				{"usd_total":{"amount":"1.00","currency":"usd"},
				"amount_after_fees":{"amount":"0.57","currency":"eur"}}
				""");
		assertNull(WhopPaymentMoney.netUsd(payment));
	}

	@Test
	void numericAmountAfterFeesIsTheRecordedPayout() throws Exception {
		var payment = mapper.readTree("{\"total\":\"1\",\"amount_after_fees\":\"0.57\"}");
		assertEquals(0, new BigDecimal("1").compareTo(WhopPaymentMoney.grossUsd(payment)));
		assertEquals(0, new BigDecimal("0.57").compareTo(WhopPaymentMoney.netUsd(payment)));
	}
}
