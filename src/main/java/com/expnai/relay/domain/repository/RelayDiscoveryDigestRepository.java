package com.expnai.relay.domain.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Repository;

import com.expnai.relay.common.persistence.BaseRepository;
import com.expnai.relay.domain.entity.RelayDiscoveryDigest;

@Repository
public interface RelayDiscoveryDigestRepository extends BaseRepository<RelayDiscoveryDigest> {

	Optional<RelayDiscoveryDigest> findByWeekKey(String weekKey);

	List<RelayDiscoveryDigest> findTop5ByOrderByCreatedAtDesc();
}
