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

/** A person who asked for email: a product's free sample, or the RelayGuy weekly issue. */
@Getter
@Setter
@Entity
@Table(name = "relay_distribute_subscriber",
		uniqueConstraints = @UniqueConstraint(columnNames = { "product_id", "email" }),
		indexes = @Index(columnList = "token", unique = true))
public class RelaySubscriber extends MasterEntity {

	/** 0 for the weekly discovery list. */
	@Column(name = "product_id", nullable = false)
	private Long productId;

	@Column(name = "email", nullable = false, length = 320)
	private String email;

	/** Secret used in the confirm and unsubscribe links. */
	@Column(name = "token", nullable = false, length = 64)
	private String token;

	@Column(name = "confirmed_at")
	private Instant confirmedAt;

	/** The channel whose link brought them, for cost per lead. */
	@Column(name = "source", length = 30)
	private String source;

	@Column(name = "unsubscribed_at")
	private Instant unsubscribedAt;

	public boolean isActive() {
		return confirmedAt != null && unsubscribedAt == null;
	}
}
