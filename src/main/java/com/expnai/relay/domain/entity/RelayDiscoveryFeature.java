package com.expnai.relay.domain.entity;

import java.time.Instant;

import com.expnai.relay.common.persistence.MasterEntity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Entity
@Table(name = "relay_discovery_feature")
public class RelayDiscoveryFeature extends MasterEntity {

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "product_id", nullable = false)
	private RelayProduct product;

	@Column(name = "week_key", nullable = false, length = 16)
	private String weekKey;

	@Column(name = "position", nullable = false)
	private int position;

	@Column(name = "status", nullable = false, length = 32)
	private String status = "featured";

	@Column(name = "title", length = 500)
	private String title;

	@Column(name = "checkout_url", length = 2000)
	private String checkoutUrl;

	@Column(name = "featured_at", nullable = false)
	private Instant featuredAt = Instant.now();
}
