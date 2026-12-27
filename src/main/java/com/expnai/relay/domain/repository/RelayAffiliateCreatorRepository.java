package com.expnai.relay.domain.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.expnai.relay.common.persistence.BaseRepository;
import com.expnai.relay.domain.entity.RelayAffiliateCreator;
import com.expnai.relay.domain.enums.AffiliateLinkStatus;

@Repository
public interface RelayAffiliateCreatorRepository extends BaseRepository<RelayAffiliateCreator> {

	List<RelayAffiliateCreator> findByProductId(Long productId);

	Optional<RelayAffiliateCreator> findByIdAndProductId(Long id, Long productId);

	Optional<RelayAffiliateCreator> findByLinkToken(String linkToken);

	Optional<RelayAffiliateCreator> findFirstByProductIdAndWhopCheckoutId(Long productId, String whopCheckoutId);

	long countByProductId(Long productId);

	long countByProductIdAndClicksGreaterThan(Long productId, int clicks);

	/** Newest first, below {@code before}. {@code like} is a lower-case pattern escaped with '!'. */
	@Query("""
			select c from RelayAffiliateCreator c
			where c.productId = :productId and c.id < :before
			  and (lower(c.name) like :like escape '!' or lower(c.email) like :like escape '!')
			order by c.id desc
			""")
	List<RelayAffiliateCreator> search(@Param("productId") Long productId, @Param("like") String like,
			@Param("before") Long before, Pageable limit);

	@Query("""
			select count(c) from RelayAffiliateCreator c
			where c.productId = :productId
			  and (lower(c.name) like :like escape '!' or lower(c.email) like :like escape '!')
			""")
	long countSearch(@Param("productId") Long productId, @Param("like") String like);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("update RelayAffiliateCreator c set c.clicks = c.clicks + 1 where c.id = :id")
	int incrementClicks(@Param("id") Long id);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("update RelayAffiliateCreator c set c.linkStatus = :status where c.id = :id")
	int saveLinkStatus(@Param("id") Long id, @Param("status") AffiliateLinkStatus status);

	/** Writes only the link, so clicks counted at the same moment are kept. */
	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("""
			update RelayAffiliateCreator c
			set c.linkStatus = com.expnai.relay.domain.enums.AffiliateLinkStatus.READY,
			    c.whopUsername = :username, c.whopCheckoutUrl = :url,
			    c.whopCheckoutId = :checkoutId, c.whopCheckoutPlanId = :planId
			where c.id = :id
			""")
	int saveLink(@Param("id") Long id, @Param("username") String username, @Param("url") String url,
			@Param("checkoutId") String checkoutId, @Param("planId") String planId);
}
