package com.expnai.relay.domain.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.expnai.relay.common.persistence.BaseRepository;

import com.expnai.relay.domain.entity.RelayDistributeEvent;

@Repository
public interface RelayDistributeEventRepository extends BaseRepository<RelayDistributeEvent> {

	long countByProductIdAndEventTypeAndCreatedAtAfter(Long productId, String eventType, Instant after);

	long countByProductIdAndChannelTypeAndEventType(Long productId, String channelType, String eventType);

	long countByProductIdAndChannelTypeAndEventTypeIn(
			Long productId, String channelType, Collection<String> eventTypes);

	long countByProductIdAndChannelTypeAndEventTypeInAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(
			Long productId, String channelType, Collection<String> eventTypes, Instant from, Instant to);

	long countByProductIdAndChannelTypeAndEventTypeAndCreatedAtAfter(
			Long productId, String channelType, String eventType, Instant after);
}
