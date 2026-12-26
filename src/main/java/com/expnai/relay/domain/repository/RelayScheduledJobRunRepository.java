package com.expnai.relay.domain.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import com.expnai.relay.common.persistence.BaseRepository;
import com.expnai.relay.domain.entity.RelayScheduledJobRun;

@Repository
public interface RelayScheduledJobRunRepository extends BaseRepository<RelayScheduledJobRun> {

	Optional<RelayScheduledJobRun> findFirstByJobNameOrderByStartedAtDesc(String jobName);

	List<RelayScheduledJobRun> findTop100ByJobNameOrderByStartedAtDesc(String jobName);

	@Transactional
	@Modifying
	@Query("DELETE FROM RelayScheduledJobRun r WHERE r.startedAt < :before")
	int deleteStartedBefore(@Param("before") Instant before);
}
