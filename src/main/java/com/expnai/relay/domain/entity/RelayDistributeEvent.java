package com.expnai.relay.domain.entity;

import java.time.Instant;

import com.expnai.relay.common.persistence.MasterEntity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

/** One visit or click that came through a RelayGuy link. */
@Getter
@Setter
@Entity
@Table(name = "relay_distribute_event", indexes = @Index(columnList = "product_id, created_at"))
public class RelayDistributeEvent extends MasterEntity {

	/** 0 for the RelayGuy storefront itself. */
	@Column(name = "product_id", nullable = false)
	private Long productId;

	@Column(name = "channel_type", nullable = false, length = 30)
	private String channelType;

	/** view or click. */
	@Column(name = "event_type", nullable = false, length = 20)
	private String eventType;
}
