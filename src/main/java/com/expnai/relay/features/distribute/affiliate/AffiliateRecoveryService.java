package com.expnai.relay.features.distribute.affiliate;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.repository.RelayChannelRepository;

import lombok.RequiredArgsConstructor;

/** Startup recovery for affiliate creator searches cut off by a restart. */
@Service
@RequiredArgsConstructor
public class AffiliateRecoveryService {

	private static final Logger log = LoggerFactory.getLogger(AffiliateRecoveryService.class);

	private final RelayChannelRepository channels;
	private final AffiliateCreatorSearch search;

	@EventListener(ApplicationReadyEvent.class)
	public void onApplicationReady() {
		try {
			List<RelayChannel> stuck = channels.findByChannelTypeIgnoreCaseAndEnabledTrue("affiliates");
			List<Long> recovered = new java.util.ArrayList<>();
			for (RelayChannel channel : stuck) {
				try {
					if (channel.getId() != null && search.isRunning(channel)) {
						search.findAsync(channel.getId());
						recovered.add(channel.getId());
					}
				}
				catch (RuntimeException ex) {
					log.warn("Affiliate recovery failed for channel {}: {}", channel.getId(), ex.getMessage());
				}
			}
			if (!recovered.isEmpty()) {
				log.info("Affiliate recovery re-searched {} channel(s) {}", recovered.size(), recovered);
			}
		}
		catch (RuntimeException ex) {
			log.warn("Affiliate startup recovery failed: {}", ex.getMessage(), ex);
		}
	}
}
