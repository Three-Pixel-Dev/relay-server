package com.expnai.relay.domain.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import com.expnai.relay.common.persistence.BaseRepository;
import com.expnai.relay.domain.entity.RelayWhopProduct;

@Repository
public interface RelayWhopProductRepository extends BaseRepository<RelayWhopProduct> {

	Optional<RelayWhopProduct> findByProductId(Long productId);

	Optional<RelayWhopProduct> findByDeliveryToken(String deliveryToken);

	Optional<RelayWhopProduct> findFirstByExternalProductId(String externalProductId);

	@Query("""
			select count(w) from RelayWhopProduct w
			where w.product.partner is not null
			  and w.product.cancelled = false
			  and w.checkoutUrl is not null
			  and w.checkoutUrl <> ''
			""")
	long countPartnerProductsLive();
}
