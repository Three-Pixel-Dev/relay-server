package com.expnai.relay.domain.enums;

/** Whether the creator has a link yet. */
public enum AffiliateLinkStatus {
	NOT_ASKED,
	READY,
	/** Saved when a link needed a Whop account. Read like NOT_ASKED. */
	NO_ACCOUNT
}
