package com.expnai.relay.domain.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Repository;

import com.expnai.relay.common.persistence.BaseRepository;
import com.expnai.relay.domain.entity.RelayDiscoveryFeature;

@Repository
public interface RelayDiscoveryFeatureRepository extends BaseRepository<RelayDiscoveryFeature> {

	Optional<RelayDiscoveryFeature> findByProductIdAndWeekKey(Long productId, String weekKey);

	List<RelayDiscoveryFeature> findByWeekKeyOrderByPositionAscIdAsc(String weekKey);

	long countByWeekKey(String weekKey);
}
