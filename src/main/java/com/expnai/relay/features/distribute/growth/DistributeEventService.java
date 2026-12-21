package com.expnai.relay.features.distribute.growth;

import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.expnai.relay.domain.entity.RelayDistributeEvent;
import com.expnai.relay.domain.repository.RelayDistributeEventRepository;

import lombok.RequiredArgsConstructor;

/** Records visits and clicks that arrive through RelayGuy links. */
@Service
@RequiredArgsConstructor
public class DistributeEventService {

	private static final Set<String> CHANNELS = Set.of("seo", "pinterest", "leads", "relay", "affiliates", "paid");

	private final RelayDistributeEventRepository events;

	@Transactional
	public void record(Long productId, String channel, String type) {
		RelayDistributeEvent event = new RelayDistributeEvent();
		event.setProductId(productId);
		event.setChannelType(channel != null && CHANNELS.contains(channel) ? channel : "direct");
		event.setEventType(type);
		events.save(event);
	}
}
