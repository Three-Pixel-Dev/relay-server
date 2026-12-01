package com.expnai.relay.domain.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.expnai.relay.common.persistence.BaseRepository;
import com.expnai.relay.domain.entity.RelaySource;
import com.expnai.relay.domain.enums.RelaySourceKind;

@Repository
public interface RelaySourceRepository extends BaseRepository<RelaySource> {

	List<RelaySource> findByProductIdOrderByCreatedAtAsc(Long productId);

	Optional<RelaySource> findByIdAndProductId(Long id, Long productId);

	long countByKind(RelaySourceKind kind);

	@Query("""
			select count(distinct s.product.id) from RelaySource s
			where s.kind = :kind
			""")
	long countDistinctProductsByKind(@Param("kind") RelaySourceKind kind);
}
