package com.expnai.relay.features.distribute.seo;

import java.util.HashSet;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.expnai.relay.features.distribute.config.DistributeSeoProperties;

import lombok.RequiredArgsConstructor;

@Component
@ConditionalOnProperty(
		prefix = "relay.distribute.seo",
		name = "scheduling-enabled",
		havingValue = "true",
		matchIfMissing = true)
@RequiredArgsConstructor
public class SeoTitleAbTestScheduler {

	private static final Logger log = LoggerFactory.getLogger(SeoTitleAbTestScheduler.class);

	private final SeoTitleAbTestService titleAbTestService;
	private final DistributeSeoProperties properties;
	private final SeoSearchInterestWorker searchInterestWorker;

	@Scheduled(fixedDelayString = "${relay.distribute.seo.title-test-poll-ms:30000}")
	public void tick() {
		if (!properties.isSchedulingEnabled()) {
			return;
		}
		Set<Long> changed = new HashSet<>();
		int progressed = titleAbTestService.processDue(changed);
		// Title B just went live: look its interest up now, not on the next page view.
		changed.forEach(searchInterestWorker::refreshIfStale);
		if (progressed > 0) {
			log.info("SEO title A/B progressed {} channel(s)", progressed);
		}
	}
}
