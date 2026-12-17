package com.expnai.relay.features.admin.dto;

/**
 * Admin billing action. {@code action} is cancel (at period end), cancel_now_refund, extend,
 * refund, block, unblock, or free_access.
 */
public record RelayAdminSubscriberActionRequest(
		String action,
		Integer days,
		String plan) {
}
