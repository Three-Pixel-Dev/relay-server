package com.expnai.relay.features.distribute.growth;

import java.time.Duration;

/** The job cannot run yet (for example a daily limit); try later without using up an attempt. */
public class DeferJobException extends RuntimeException {

	private final Duration delay;

	public DeferJobException(String reason, Duration delay) {
		super(reason);
		this.delay = delay;
	}

	public Duration delay() {
		return delay;
	}
}
