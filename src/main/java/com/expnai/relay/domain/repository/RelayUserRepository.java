package com.expnai.relay.domain.repository;

import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.expnai.relay.common.persistence.BaseRepository;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelaySubscriptionPlan;
import com.expnai.relay.domain.enums.RelaySubscriptionStatus;

@Repository
public interface RelayUserRepository extends BaseRepository<RelayUser> {

	Optional<RelayUser> findByEmailIgnoreCase(String email);

	@Query("""
			select count(u) from RelayUser u
			where not exists (select 1 from RelaySubscription s where s.user = u)
			""")
	long countWithoutSubscription();

	@Query(
			value = """
					select u from RelayUser u
					where (
					  :q is null or :q = ''
					  or lower(u.email) like lower(concat('%', :q, '%'))
					  or lower(coalesce(u.name, '')) like lower(concat('%', :q, '%'))
					)
					and (
					  :mode = 'ALL'
					  or (:mode = 'NONE' and not exists (select 1 from RelaySubscription s where s.user = u))
					  or (:mode = 'MATCH' and exists (
					      select 1 from RelaySubscription s
					      where s.user = u
					        and s.id = (select max(s2.id) from RelaySubscription s2 where s2.user = u)
					        and (:status is null or s.status = :status)
					        and (:plan is null or s.plan = :plan)
					  ))
					)
					""",
			countQuery = """
					select count(u) from RelayUser u
					where (
					  :q is null or :q = ''
					  or lower(u.email) like lower(concat('%', :q, '%'))
					  or lower(coalesce(u.name, '')) like lower(concat('%', :q, '%'))
					)
					and (
					  :mode = 'ALL'
					  or (:mode = 'NONE' and not exists (select 1 from RelaySubscription s where s.user = u))
					  or (:mode = 'MATCH' and exists (
					      select 1 from RelaySubscription s
					      where s.user = u
					        and s.id = (select max(s2.id) from RelaySubscription s2 where s2.user = u)
					        and (:status is null or s.status = :status)
					        and (:plan is null or s.plan = :plan)
					  ))
					)
					""")
	Page<RelayUser> searchAdmin(
			@Param("q") String q,
			@Param("mode") String mode,
			@Param("status") RelaySubscriptionStatus status,
			@Param("plan") RelaySubscriptionPlan plan,
			Pageable pageable);

	boolean existsByEmailIgnoreCase(String email);

	Optional<RelayUser> findByGoogleId(String googleId);
}
