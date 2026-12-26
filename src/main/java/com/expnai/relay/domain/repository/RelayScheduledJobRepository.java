package com.expnai.relay.domain.repository;

import java.util.Optional;

import org.springframework.stereotype.Repository;

import com.expnai.relay.common.persistence.BaseRepository;
import com.expnai.relay.domain.entity.RelayScheduledJob;

@Repository
public interface RelayScheduledJobRepository extends BaseRepository<RelayScheduledJob> {

	Optional<RelayScheduledJob> findByName(String name);
}
