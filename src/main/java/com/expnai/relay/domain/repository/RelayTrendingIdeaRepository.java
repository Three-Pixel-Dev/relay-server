package com.expnai.relay.domain.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Repository;

import com.expnai.relay.common.persistence.BaseRepository;
import com.expnai.relay.domain.entity.RelayTrendingIdea;

@Repository
public interface RelayTrendingIdeaRepository extends BaseRepository<RelayTrendingIdea> {

	List<RelayTrendingIdea> findAllByOrderByRankAsc();

	Optional<RelayTrendingIdea> findTopByOrderByBatchAtDesc();
}
