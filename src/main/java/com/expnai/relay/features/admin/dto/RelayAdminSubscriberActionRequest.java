package com.expnai.relay.features.admin.dto;

/**
 * Admin billing action. {@code action} is cancel, extend, refund, block, unblock, or free_access.
 */
public record RelayAdminSubscriberActionRequest(
		String action,
		Integer days,
		String plan) {
}
