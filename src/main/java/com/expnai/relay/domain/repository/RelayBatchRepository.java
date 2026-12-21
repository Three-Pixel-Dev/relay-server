package com.expnai.relay.domain.repository;

import java.util.Optional;

import org.springframework.stereotype.Repository;

import com.expnai.relay.common.persistence.BaseRepository;
import com.expnai.relay.domain.entity.RelayBatch;

@Repository
public interface RelayBatchRepository extends BaseRepository<RelayBatch> {

	Optional<RelayBatch> findFirstByChannelIdOrderByApprovedAtDesc(Long channelId);
}
