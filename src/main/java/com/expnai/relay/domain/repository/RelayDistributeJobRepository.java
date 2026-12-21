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

import com.expnai.relay.domain.entity.RelayDistributeJob;

@Repository
public interface RelayDistributeJobRepository extends BaseRepository<RelayDistributeJob> {

	boolean existsByDedupeKey(String dedupeKey);

	List<RelayDistributeJob> findTop25ByStatusAndDueAtBeforeOrderByDueAtAsc(String status, Instant now);

	List<RelayDistributeJob> findByProductIdAndJobTypeAndStatus(Long productId, String jobType, String status);

	long countByProductIdAndJobTypeAndStatus(Long productId, String jobType, String status);

	long countByJobTypeInAndStatusAndUpdatedAtAfter(Collection<String> jobTypes, String status, Instant after);

	/** Takes a waiting job; returns 0 when another run already has it. */
	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("UPDATE RelayDistributeJob j SET j.status = 'RUNNING', j.attempts = j.attempts + 1, j.updatedAt = :now "
			+ "WHERE j.id = :id AND j.status = 'PENDING'")
	int claim(@Param("id") Long id, @Param("now") Instant now);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("UPDATE RelayDistributeJob j SET j.status = 'CANCELLED' "
			+ "WHERE j.productId = :productId AND j.jobType = :jobType AND j.status = 'PENDING'")
	int cancel(@Param("productId") Long productId, @Param("jobType") String jobType);
}
