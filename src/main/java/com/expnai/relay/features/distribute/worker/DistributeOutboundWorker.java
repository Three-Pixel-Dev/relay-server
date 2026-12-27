package com.expnai.relay.features.distribute.worker;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.persistence.AuditUserContext;
import com.expnai.relay.domain.entity.RelayBatch;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.repository.RelayBatchRepository;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.features.distribute.affiliate.AffiliateCreatorSearch;
import com.expnai.relay.features.distribute.click.MarketplaceClickRedirectService;
import com.expnai.relay.features.distribute.discovery.RelayDiscoveryService;
import com.expnai.relay.features.distribute.growth.DistributeLinks;
import com.expnai.relay.features.distribute.growth.LeadSequenceService;
import com.expnai.relay.features.distribute.growth.PaidAdsService;
import com.expnai.relay.features.distribute.growth.PinScheduleService;
import com.expnai.relay.features.distribute.remote.DistributeRemoteStopService;
import com.expnai.relay.features.distribute.seo.SeoTitleAbTestService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

/**
 * After week approve: run channel outbound work (pins, beehiiv sequence, discovery blast,
 * affiliate readiness, paid activate + $50 hard stop).
 */
@Service
@RequiredArgsConstructor
public class DistributeOutboundWorker {

	private static final Logger log = LoggerFactory.getLogger(DistributeOutboundWorker.class);

	private final RelayBatchRepository batchRepository;
	private final RelayChannelRepository channelRepository;
	private final RelayDiscoveryService discoveryService;
	private final SeoTitleAbTestService seoTitleAbTestService;
	private final MarketplaceClickRedirectService marketplaceClickRedirectService;
	private final ObjectMapper objectMapper;
	private final TransactionTemplate transactionTemplate;
	private final DistributeRemoteStopService remoteStopService;
	private final LeadSequenceService leadSequence;
	private final PinScheduleService pinSchedule;
	private final PaidAdsService paidAds;
	private final AffiliateCreatorSearch creatorSearch;
	private final DistributeLinks links;

	@Async("relayIngestionTaskExecutor")
	public void processBatchAsync(Long batchId, Long userId) {
		AuditUserContext.setCurrentUserId(userId);
		try {
			transactionTemplate.executeWithoutResult(status -> processBatch(batchId));
		}
		catch (Exception ex) {
			log.error("Distribute outbound batch {} failed: {}", batchId, ex.getMessage(), ex);
		}
		finally {
			AuditUserContext.clear();
		}
	}

	@SuppressWarnings("unchecked")
	private void processBatch(Long batchId) {
		RelayBatch batch = batchRepository.findById(batchId).orElse(null);
		if (batch == null || batch.getChannel() == null) {
			return;
		}
		RelayChannel channel = channelRepository.findById(batch.getChannel().getId()).orElse(null);
		if (channel == null || !channel.isEnabled()) {
			return;
		}
		String type = channel.getChannelType() != null
				? channel.getChannelType().toLowerCase(Locale.ROOT)
				: "";
		Map<String, Object> payload = readMap(batch.getItemsJson());
		switch (type) {
			case "seo" -> runSeoWeek(channel, batch, payload);
			case "relay" -> runRelayDiscoveryWeek(channel, batch, payload);
			case "affiliates" -> runAffiliatesWeek(channel, batch, payload);
			case "leads" -> runLeadsWeek(channel, batch, payload);
			case "pinterest" -> runPinterestPins(channel, batch, payload);
			case "paid" -> runPaidWeek(channel, batch, payload);
			default -> log.warn("No outbound work for distribute channel type {}", type);
		}
	}

	@SuppressWarnings("unchecked")
	private void runSeoWeek(RelayChannel channel, RelayBatch batch, Map<String, Object> payload) {
		seoTitleAbTestService.startIfNeeded(channel);
		Map<String, Object> settings = readMap(channelRepository.findById(channel.getId())
				.map(RelayChannel::getSettingsJson)
				.orElse(channel.getSettingsJson()));
		Object ab = settings.get("abTest");
		String abNote = settings.get("note") != null
				? String.valueOf(settings.get("note"))
				: "Title A/B running.";

		String clickUrl = marketplaceClickRedirectService.publicTrackUrl(channel.getId());
		if (clickUrl == null && settings.get("clickUrl") != null) {
			clickUrl = String.valueOf(settings.get("clickUrl"));
		}
		List<Map<String, Object>> actions = (List<Map<String, Object>>) payload.getOrDefault("actions", List.of());
		List<Map<String, Object>> updated = new ArrayList<>();
		for (Map<String, Object> action : actions) {
			Map<String, Object> next = new LinkedHashMap<>(action);
			if ("title_ab_test".equals(String.valueOf(action.get("type")))) {
				next.put("status", "running");
				next.put("scheduledAt", Instant.now().toString());
				next.put("abTest", ab);
				next.put("note", abNote);
				if (clickUrl != null) {
					next.put("clickUrl", clickUrl);
				}
			}
			updated.add(next);
		}
		payload.put("actions", updated);
		payload.put("posted", true);
		payload.put("note", abNote);
		if (clickUrl != null) {
			payload.put("clickUrl", clickUrl);
		}
		batch.setPostedAt(Instant.now());
		batch.setItemsJson(writeJson(payload));
		batchRepository.save(batch);
	}

	@SuppressWarnings("unchecked")
	private void runRelayDiscoveryWeek(RelayChannel channel, RelayBatch batch, Map<String, Object> payload) {
		RelayProduct product = channel.getProduct();
		Map<String, Object> featured = product != null
				? discoveryService.featureForWeek(product)
				: Map.of();
		Map<String, Object> settings = readMap(channel.getSettingsJson());
		settings.putAll(featured);
		settings.put("discovery", true);
		settings.put("note", "Listed on the RelayGuy storefront this week and in Thursday's email.");
		channel.setSettingsJson(writeJson(settings));
		channelRepository.save(channel);

		List<Map<String, Object>> actions = (List<Map<String, Object>>) payload.getOrDefault("actions", List.of());
		List<Map<String, Object>> updated = new ArrayList<>();
		for (Map<String, Object> action : actions) {
			Map<String, Object> next = new LinkedHashMap<>(action);
			if ("discovery_feature".equals(String.valueOf(action.get("type")))) {
				next.put("status", "posted");
				next.put("postedAt", Instant.now().toString());
				next.put("position", featured.get("position"));
				next.put("weekKey", featured.get("weekKey"));
				next.put("note", "Listed in the discovery digest at position "
						+ featured.getOrDefault("position", "?"));
			}
			updated.add(next);
		}
		payload.put("actions", updated);
		payload.put("posted", true);
		payload.put("discovery", featured);
		payload.put("note", "Listed in this week's discovery digest.");
		batch.setPostedAt(Instant.now());
		batch.setItemsJson(writeJson(payload));
		batchRepository.save(batch);
	}

	private void runAffiliatesWeek(RelayChannel channel, RelayBatch batch, Map<String, Object> payload) {
		boolean started = creatorSearch.start(channel);
		finishWeek(channel, batch, payload, String.valueOf(readMap(channel.getSettingsJson()).get("note")));
		if (started) {
			// After commit: a search answered from the cache could otherwise finish before this note is saved.
			Long channelId = channel.getId();
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
				@Override
				public void afterCommit() {
					creatorSearch.findAsync(channelId);
				}
			});
		}
	}

	/**
	 * Emails go only to people who signed up on the sample page, never to the seller's whole beehiiv
	 * list.
	 */
	private void runLeadsWeek(RelayChannel channel, RelayBatch batch, Map<String, Object> payload) {
		// Cancels broadcasts an earlier version scheduled to the whole list.
		remoteStopService.stop(channel);
		Map<String, Object> settings = readMap(channel.getSettingsJson());
		leadSequence.startForAll(channel.getProduct().getId());
		settings.put("note", "Sample page is live: " + links.tracked(
				channel.getId(), channel.getProduct().getId(), "leads")
				+ " . Each new reader gets 5 emails, one a day.");
		channel.setSettingsJson(writeJson(settings));
		channelRepository.save(channel);
		payload.put("posted", true);
		payload.put("note", settings.get("note"));
		batch.setPostedAt(Instant.now());
		batch.setItemsJson(writeJson(payload));
		batchRepository.save(batch);
	}

	private void runPinterestPins(RelayChannel channel, RelayBatch batch, Map<String, Object> payload) {
		int queued = pinSchedule.queueWeek(channel.getProduct().getId(), batch.getChannel().getWeekNumber());
		finishWeek(channel, batch, payload, queued > 0
				? queued + " pins scheduled, 2 a day."
				: "All 120 scheduled posts of the 60-day plan are done.");
	}

	private void runPaidWeek(RelayChannel channel, RelayBatch batch, Map<String, Object> payload) {
		Map<String, Object> settings = readMap(channel.getSettingsJson());
		paidAds.activate(channel, settings);
		channel.setSettingsJson(writeJson(settings));
		finishWeek(channel, batch, payload, String.valueOf(settings.get("note")));
	}

	private void finishWeek(RelayChannel channel, RelayBatch batch, Map<String, Object> payload, String note) {
		Map<String, Object> settings = readMap(channel.getSettingsJson());
		settings.put("note", note);
		channel.setSettingsJson(writeJson(settings));
		channelRepository.save(channel);
		payload.put("posted", true);
		payload.put("note", note);
		batch.setPostedAt(Instant.now());
		batch.setItemsJson(writeJson(payload));
		batchRepository.save(batch);
	}

	private Map<String, Object> readMap(String json) {
		if (json == null || json.isBlank()) {
			return new LinkedHashMap<>();
		}
		try {
			return objectMapper.readValue(json, new TypeReference<>() {
			});
		}
		catch (Exception ex) {
			return new LinkedHashMap<>();
		}
	}

	private String writeJson(Map<String, Object> map) {
		try {
			return objectMapper.writeValueAsString(map);
		}
		catch (Exception ex) {
			return "{}";
		}
	}
}
