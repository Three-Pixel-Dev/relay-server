package com.expnai.relay.features.whop.dto.response;

public record RelayWhopAccessLinkSyncResponse(
		String deliveryUrl,
		boolean synced
) {
}
