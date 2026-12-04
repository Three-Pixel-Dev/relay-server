package com.expnai.relay.domain.repository;

import java.time.Instant;
import java.util.Optional;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.expnai.relay.common.persistence.BaseRepository;
import com.expnai.relay.domain.entity.RelayWhopProduct;

@Repository
public interface RelayWhopProductRepository extends BaseRepository<RelayWhopProduct> {

	Optional<RelayWhopProduct> findByProductId(Long productId);

	Optional<RelayWhopProduct> findByDeliveryToken(String deliveryToken);

	Optional<RelayWhopProduct> findFirstByExternalProductId(String externalProductId);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query(value = """
			UPDATE relay_whop_product
			   SET publish_locked_until = :lockUntil
			 WHERE id = :id
			   AND (publish_locked_until IS NULL OR publish_locked_until <= :now)
			""", nativeQuery = true)
	int acquirePublishLock(
			@Param("id") Long id,
			@Param("now") Instant now,
			@Param("lockUntil") Instant lockUntil);

	@Query("""
			select count(w) from RelayWhopProduct w
			where w.product.partner is not null
			  and w.product.cancelled = false
			  and w.checkoutUrl is not null
			  and w.checkoutUrl <> ''
			""")
	long countPartnerProductsLive();
}
