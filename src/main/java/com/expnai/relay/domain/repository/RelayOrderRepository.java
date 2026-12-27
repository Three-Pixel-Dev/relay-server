package com.expnai.relay.domain.repository;

import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.expnai.relay.common.persistence.BaseRepository;
import com.expnai.relay.domain.entity.RelayOrder;

@Repository
public interface RelayOrderRepository extends BaseRepository<RelayOrder> {

	List<RelayOrder> findByProductIdOrderByOrderedAtDesc(Long productId);

	@EntityGraph(attributePaths = { "product", "product.user" })
	List<RelayOrder> findAllByOrderByOrderedAtDesc(Pageable pageable);

	long countByProductIdAndSaleChannel(Long productId, String saleChannel);

	long countByProductIdAndSaleChannelIsNull(Long productId);

	/** Sales no other channel brought: found on Whop, or bought through the Marketplace search link. */
	@Query("""
			select count(o) from RelayOrder o
			where o.product.id = :productId
			  and (o.saleChannel is null or o.saleChannel = 'seo')
			  and o.orderedAt >= :from and o.orderedAt < :to
			""")
	long countMarketplaceSales(@Param("productId") Long productId,
			@Param("from") java.time.Instant from, @Param("to") java.time.Instant to);

	@org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("update RelayOrder o set o.saleChannel = :channel where o.id = :id and o.saleChannel is null")
	int saveSaleChannel(@Param("id") Long id, @Param("channel") String channel);

	@org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("update RelayOrder o set o.affiliateCreatorId = :creatorId where o.id = :id")
	int saveAffiliateCreator(@Param("id") Long id, @Param("creatorId") Long creatorId);

	interface CreatorSales {
		Long getCreatorId();

		long getSales();
	}

	@Query("""
			select o.affiliateCreatorId as creatorId, count(o) as sales from RelayOrder o
			where o.affiliateCreatorId in :creatorIds
			group by o.affiliateCreatorId
			""")
	List<CreatorSales> salesPerCreator(@Param("creatorIds") java.util.Collection<Long> creatorIds);

	boolean existsBySourceAndExternalId(String source, String externalId);

	java.util.Optional<RelayOrder> findFirstBySourceAndExternalId(String source, String externalId);

	@EntityGraph(attributePaths = { "product", "product.user" })
	List<RelayOrder> findBySourceIgnoreCaseAndNetAmountIsNullAndExternalIdIsNotNull(String source, Pageable pageable);

	@Query("select coalesce(sum(o.amount), 0) from RelayOrder o")
	java.math.BigDecimal sumAmount();

	@Query("select coalesce(sum(o.netAmount), 0) from RelayOrder o")
	java.math.BigDecimal sumNetAmount();

	@Query("select count(o) from RelayOrder o where o.netAmount is null")
	long countMissingNetAmount();

	/**
	 * Products whose earliest order landed within {@code days} of product creation.
	 */
	@Query(value = """
			select count(*) from (
			  select o.product_id
			  from relay_order o
			  join relay_product p on p.id = o.product_id and p.is_enable = true
			  where o.is_enable = true
			  group by o.product_id, p.created_at
			  having min(o.ordered_at) <= p.created_at + make_interval(days => :days)
			) t
			""", nativeQuery = true)
	long countProductsWithFirstSaleWithinDays(@Param("days") int days);
}
