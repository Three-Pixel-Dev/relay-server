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

import com.expnai.relay.domain.entity.RelaySubscriber;

@Repository
public interface RelaySubscriberRepository extends BaseRepository<RelaySubscriber> {

	Optional<RelaySubscriber> findByProductIdAndEmail(Long productId, String email);

	Optional<RelaySubscriber> findByToken(String token);

	List<RelaySubscriber> findByProductIdAndConfirmedAtIsNotNullAndUnsubscribedAtIsNull(Long productId);

	long countByProductIdAndConfirmedAtIsNotNullAndUnsubscribedAtIsNull(Long productId);

	long countByProductIdAndSourceAndConfirmedAtIsNotNull(Long productId, String source);

	long countByUpdatedAtAfterAndConfirmedAtIsNull(Instant after);

	long countByProductIdAndCreatedAtAfter(Long productId, Instant after);
}
