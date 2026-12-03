package com.expnai.relay.domain.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.expnai.relay.common.persistence.BaseRepository;
import com.expnai.relay.domain.entity.RelaySubscription;
import com.expnai.relay.domain.enums.RelaySubscriptionPlan;
import com.expnai.relay.domain.enums.RelaySubscriptionStatus;

@Repository
public interface RelaySubscriptionRepository extends BaseRepository<RelaySubscription> {

	Optional<RelaySubscription> findFirstByUserIdAndStatusInOrderByCreatedAtDesc(
			Long userId,
			List<RelaySubscriptionStatus> statuses);

	List<RelaySubscription> findByUserIdOrderByCreatedAtDesc(Long userId);

	Optional<RelaySubscription> findFirstByStripeSubscriptionId(String stripeSubscriptionId);

	@Query("""
			select count(distinct s.user.id) from RelaySubscription s
			where s.status in :statuses
			""")
	long countDistinctActiveSubscribers(@Param("statuses") List<RelaySubscriptionStatus> statuses);

	long countByStatus(RelaySubscriptionStatus status);

	@EntityGraph(attributePaths = "user")
	@Query("""
			select s from RelaySubscription s
			join s.user u
			where (:status is null or s.status = :status)
			  and (:plan is null or s.plan = :plan)
			  and (
			    :q is null or :q = ''
			    or lower(u.email) like lower(concat('%', :q, '%'))
			    or lower(coalesce(u.name, '')) like lower(concat('%', :q, '%'))
			  )
			""")
	Page<RelaySubscription> searchAdmin(
			@Param("q") String q,
			@Param("status") RelaySubscriptionStatus status,
			@Param("plan") RelaySubscriptionPlan plan,
			Pageable pageable);
}
