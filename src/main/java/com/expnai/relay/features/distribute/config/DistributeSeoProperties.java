package com.expnai.relay.features.distribute.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Marketplace search (SEO) title A/B settings.
 * <p>
 * Production default is 14 days. For local testing set
 * {@code RELAY_SEO_TITLE_TEST_WINDOW=14m} (Spring Duration).
 */
@Component
@ConfigurationProperties(prefix = "relay.distribute.seo")
public class DistributeSeoProperties {

	/** How long the two titles compete before a winner is chosen. */
	private Duration titleTestWindow = Duration.ofDays(14);

	/** How often the scheduler checks for mid-window switch / end. */
	private long titleTestPollMs = 30_000L;

	private boolean schedulingEnabled = true;

	public Duration getTitleTestWindow() {
		return titleTestWindow;
	}

	public void setTitleTestWindow(Duration titleTestWindow) {
		this.titleTestWindow = titleTestWindow != null && !titleTestWindow.isNegative() && !titleTestWindow.isZero()
				? titleTestWindow
				: Duration.ofDays(14);
	}

	public long getTitleTestPollMs() {
		return titleTestPollMs;
	}

	public void setTitleTestPollMs(long titleTestPollMs) {
		this.titleTestPollMs = Math.max(5_000L, titleTestPollMs);
	}

	public boolean isSchedulingEnabled() {
		return schedulingEnabled;
	}

	public void setSchedulingEnabled(boolean schedulingEnabled) {
		this.schedulingEnabled = schedulingEnabled;
	}
}
