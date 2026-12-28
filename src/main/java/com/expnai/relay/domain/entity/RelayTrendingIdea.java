package com.expnai.relay.domain.entity;

import java.math.BigDecimal;
import java.time.Instant;

import com.expnai.relay.common.persistence.MasterEntity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Entity
@Table(name = "relay_trending_idea")
public class RelayTrendingIdea extends MasterEntity {

	@Column(name = "idea_rank", nullable = false)
	private int rank;

	@Column(name = "title", nullable = false, length = 120)
	private String title;

	@Column(name = "keyword", nullable = false, length = 80)
	private String keyword;

	@Column(name = "youtube_views", nullable = false)
	private long views;

	@Column(name = "listings")
	private Integer listings;

	@Column(name = "median_price", nullable = false, precision = 12, scale = 2)
	private BigDecimal medianPrice;

	@Column(name = "currency", length = 16)
	private String currency;

	@Column(name = "trend_direction", length = 32)
	private String trendDirection;

	@Column(name = "batch_at", nullable = false)
	private Instant batchAt;
}
