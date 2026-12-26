package com.expnai.relay.domain.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.expnai.relay.common.persistence.BaseRepository;

import com.expnai.relay.domain.entity.RelaySubscriber;

@Repository
public interface RelaySubscriberRepository extends BaseRepository<RelaySubscriber> {

	Optional<RelaySubscriber> findByProductIdAndEmail(Long productId, String email);

	Optional<RelaySubscriber> findByToken(String token);

	List<RelaySubscriber> findByProductIdAndConfirmedAtIsNotNullAndUnsubscribedAtIsNull(Long productId);

	long countByProductIdAndConfirmedAtIsNotNullAndUnsubscribedAtIsNull(Long productId);

	long countByProductIdAndSourceAndConfirmedAtIsNotNull(Long productId, String source);

	long countByUpdatedAtAfterAndConfirmedAtIsNull(Instant after);

	/** Active readers of a product who have no job of this type yet. */
	@Query("SELECT COUNT(s) FROM RelaySubscriber s WHERE s.productId = :productId "
			+ "AND s.confirmedAt IS NOT NULL AND s.unsubscribedAt IS NULL AND NOT EXISTS ("
			+ "SELECT 1 FROM RelayDistributeJob j WHERE j.subscriberId = s.id "
			+ "AND j.productId = :productId AND j.jobType = :jobType)")
	long countActiveWithoutJob(@Param("productId") Long productId, @Param("jobType") String jobType);

	/** The same, for jobs that carry the given data (the week of a discovery email). */
	@Query("SELECT COUNT(s) FROM RelaySubscriber s WHERE s.productId = :productId "
			+ "AND s.confirmedAt IS NOT NULL AND s.unsubscribedAt IS NULL AND NOT EXISTS ("
			+ "SELECT 1 FROM RelayDistributeJob j WHERE j.subscriberId = s.id "
			+ "AND j.productId = :productId AND j.jobType = :jobType AND j.data = :data)")
	long countActiveWithoutJobData(@Param("productId") Long productId, @Param("jobType") String jobType,
			@Param("data") String data);

	long countByProductIdAndCreatedAtAfter(Long productId, Instant after);
}
