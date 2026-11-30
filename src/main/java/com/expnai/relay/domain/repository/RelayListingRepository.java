package com.expnai.relay.domain.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.expnai.relay.common.persistence.BaseRepository;
import com.expnai.relay.domain.entity.RelayListing;
import com.expnai.relay.domain.enums.RelayListingStatus;

@Repository
public interface RelayListingRepository extends BaseRepository<RelayListing> {

	Optional<RelayListing> findFirstByProductIdAndPlatformIgnoreCase(Long productId, String platform);

	@Query("""
			select count(distinct l.product.id) from RelayListing l
			where l.status = :status
			""")
	long countDistinctProductsByStatus(@Param("status") RelayListingStatus status);
}
