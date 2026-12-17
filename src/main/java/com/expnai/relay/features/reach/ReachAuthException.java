package com.expnai.relay.features.reach;

import com.expnai.relay.common.exception.BusinessRuleException;

/**
 * Signals that a reach platform OAuth token is rejected (HTTP 401/403) or cannot be refreshed,
 * requiring the user to reconnect the platform in Connections rather than retrying automatically.
 */
public class ReachAuthException extends BusinessRuleException {

	public ReachAuthException(String message) {
		super(message);
	}
}
