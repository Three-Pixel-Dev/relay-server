package com.expnai.relay.features.distribute.dto;

/** What approving one channel this week would start. */
public record WeekPlanResponse(
		String channel,
		/** When this channel can be approved again; null when it can be approved now. */
		String nextApproveAt,
		/** False when an approval would start nothing new. */
		boolean newWork,
		/** The short count, for example "14 pins". */
		String amount,
		String detail,
		int pins,
		long emails,
		/** The most this approval can spend at the ad provider, in US dollars. */
		int spendUsd) {
}
