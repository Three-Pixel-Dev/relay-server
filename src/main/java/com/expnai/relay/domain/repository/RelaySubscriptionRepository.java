package com.expnai.relay.domain.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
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

	Optional<RelaySubscription> findFirstByUserIdOrderByCreatedAtDesc(Long userId);

	Optional<RelaySubscription> findFirstByStripeSubscriptionId(String stripeSubscriptionId);

	/** Match a Paddle adjustment id, transaction id, or subscription id stored on the row. */
	@Query("""
			select s from RelaySubscription s
			where s.refundAdjustmentId = :ref
			   or s.stripeSubscriptionId = :ref
			   or s.paymentReference = :ref
			""")
	List<RelaySubscription> findByPaymentOrAdjustmentRef(@Param("ref") String ref);

	long countByUserId(Long userId);

	List<RelaySubscription> findByStatusInAndCurrentPeriodEndBefore(
			List<RelaySubscriptionStatus> statuses, Instant now);

	@Query("""
			select count(distinct s.user.id) from RelaySubscription s
			where s.status in :statuses
			""")
	long countDistinctActiveSubscribers(@Param("statuses") List<RelaySubscriptionStatus> statuses);

	/** Distinct users whose latest subscription matches the given status. */
	@Query("""
			select count(s) from RelaySubscription s
			join s.user u
			where s.id = (select max(s2.id) from RelaySubscription s2 where s2.user = u)
			  and s.status = :status
			""")
	long countUsersByLatestStatus(@Param("status") RelaySubscriptionStatus status);

	@Query("""
			select count(s) from RelaySubscription s
			join s.user u
			where s.id = (select max(s2.id) from RelaySubscription s2 where s2.user = u)
			""")
	long countDistinctSubscriberUsers();

	@Query("""
			select s.user.id, count(s) from RelaySubscription s
			where s.user.id in :userIds
			group by s.user.id
			""")
	List<Object[]> countGroupedByUserId(@Param("userIds") Collection<Long> userIds);

	@Query("""
			select s from RelaySubscription s
			join fetch s.user u
			where s.user.id in :userIds
			  and s.id = (select max(s2.id) from RelaySubscription s2 where s2.user = u)
			""")
	List<RelaySubscription> findLatestForUsers(@Param("userIds") Collection<Long> userIds);

	/** One row per user: their latest subscription (max id). */
	@EntityGraph(attributePaths = "user")
	@Query("""
			select s from RelaySubscription s
			join s.user u
			where s.id = (select max(s2.id) from RelaySubscription s2 where s2.user = u)
			  and (:status is null or s.status = :status)
			  and (:plan is null or s.plan = :plan)
			  and (
			    :q is null or :q = ''
			    or lower(u.email) like lower(concat('%', :q, '%'))
			    or lower(coalesce(u.name, '')) like lower(concat('%', :q, '%'))
			  )
			""")
	Page<RelaySubscription> searchLatestPerUser(
			@Param("q") String q,
			@Param("status") RelaySubscriptionStatus status,
			@Param("plan") RelaySubscriptionPlan plan,
			Pageable pageable);

	@Query(value = """
			select coalesce(sum(
			  case
			    when s.refunded_at is not null then 0
			    when s.amount_usd is not null
			      and (
			        upper(coalesce(s.payment_provider, '')) in ('PADDLE', 'STRIPE')
			        or s.stripe_subscription_id like 'txn_%'
			        or s.stripe_subscription_id like 'cs_%'
			        or s.stripe_subscription_id like 'sub_%'
			        or s.payment_reference like 'txn_%'
			        or s.payment_reference like 'cs_%'
			        or s.payment_reference like 'sub_%'
			      )
			      then s.amount_usd
			    else 0
			  end
			), 0)
			from relay_subscription s
			where s.is_enable = true
			""", nativeQuery = true)
	BigDecimal sumPaidRevenueUsd();

	List<RelaySubscription> findTop50ByAmountUsdIsNullOrderByCreatedAtDesc();
}
