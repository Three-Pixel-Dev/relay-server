package com.expnai.relay.features.whop.service;

import java.math.BigDecimal;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Reads Whop payment money fields. Gross is the USD total the buyer paid ({@code usd_total}, else
 * {@code total}). Net is {@code amount_after_fees}: what the account keeps after Whop's fees.
 * A missing net stays null. No fee rate is assumed.
 */
public final class WhopPaymentMoney {

	private WhopPaymentMoney() {
	}

	public static BigDecimal grossUsd(JsonNode payment) {
		if (payment == null || payment.isMissingNode() || payment.isNull()) {
			return null;
		}
		BigDecimal usdTotal = amount(payment.path("usd_total"));
		if (usdTotal != null) {
			return usdTotal;
		}
		return amount(payment.path("total"));
	}

	/** USD payout recorded on the payment. Non-USD {@code amount_after_fees} is ignored. */
	public static BigDecimal netUsd(JsonNode payment) {
		if (payment == null || payment.isMissingNode() || payment.isNull()) {
			return null;
		}
		JsonNode node = payment.path("amount_after_fees");
		if (node.isObject()) {
			String currency = text(node, "currency");
			if (currency != null && !"usd".equalsIgnoreCase(currency)) {
				return null;
			}
		}
		return amount(node);
	}

	private static BigDecimal amount(JsonNode node) {
		if (node == null || node.isMissingNode() || node.isNull()) {
			return null;
		}
		String raw = node.isObject() ? text(node, "amount") : (node.isValueNode() ? node.asText() : null);
		if (raw == null) {
			return null;
		}
		try {
			return new BigDecimal(raw.trim());
		}
		catch (NumberFormatException ex) {
			return null;
		}
	}

	private static String text(JsonNode node, String field) {
		JsonNode value = node == null ? null : node.get(field);
		if (value == null || value.isNull() || !value.isValueNode()) {
			return null;
		}
		String text = value.asText();
		return text == null || text.isBlank() ? null : text;
	}
}
