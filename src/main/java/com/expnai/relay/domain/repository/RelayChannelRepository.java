package com.expnai.relay.domain.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.expnai.relay.common.persistence.BaseRepository;
import com.expnai.relay.domain.entity.RelayChannel;

@Repository
public interface RelayChannelRepository extends BaseRepository<RelayChannel> {

	List<RelayChannel> findByProductIdOrderByIdAsc(Long productId);

	Optional<RelayChannel> findByProductIdAndChannelTypeIgnoreCase(Long productId, String channelType);

	@Query("select c.product.id from RelayChannel c where c.id = :id")
	Optional<Long> findProductIdById(@Param("id") Long id);

	List<RelayChannel> findByProductIdAndEnabledTrueOrderByIdAsc(Long productId);

	List<RelayChannel> findByChannelTypeIgnoreCaseAndEnabledTrue(String channelType);

	/** Channels of one type that are on, newest first, with their products; deleted products are left out. */
	@Query("""
			SELECT c FROM RelayChannel c JOIN FETCH c.product p LEFT JOIN FETCH p.user
			WHERE c.channelType = :type AND c.enabled = true AND p.isEnable = true
			ORDER BY c.id DESC
			""")
	List<RelayChannel> findOnWithProduct(@Param("type") String type);

	List<RelayChannel> findByChannelTypeIgnoreCase(String channelType);

	List<RelayChannel> findByProductUserIdAndChannelTypeIgnoreCase(Long userId, String channelType);

	/** Atomically bump SEO/marketplace click counter; returns rows updated (0 if missing/disabled). */
	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("""
			UPDATE RelayChannel c
			SET c.clicks = COALESCE(c.clicks, 0) + 1
			WHERE c.id = :id AND c.enabled = true
			""")
	int incrementClicks(@Param("id") Long id);

	/** Writes only the link, so settings saved by a worker at the same moment are kept. */
	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("""
			UPDATE RelayChannel c
			SET c.whopCheckoutUrl = :url, c.whopCheckoutId = :checkoutId, c.whopCheckoutPlanId = :planId
			WHERE c.id = :id
			""")
	int saveWhopCheckout(@Param("id") Long id, @Param("url") String url,
			@Param("checkoutId") String checkoutId, @Param("planId") String planId);
}
