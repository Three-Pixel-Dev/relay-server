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

/** Timed Distribute work (an email, a pin, a check). The dedupe key makes scheduling repeat-safe. */
@Getter
@Setter
@Entity
@Table(name = "relay_distribute_job",
		uniqueConstraints = @UniqueConstraint(columnNames = "dedupe_key"),
		indexes = @Index(columnList = "status, due_at"))
public class RelayDistributeJob extends MasterEntity {

	@Column(name = "product_id", nullable = false)
	private Long productId;

	@Column(name = "job_type", nullable = false, length = 30)
	private String jobType;

	@Column(name = "subscriber_id")
	private Long subscriberId;

	@Column(name = "due_at", nullable = false)
	private Instant dueAt;

	/** PENDING, RUNNING, DONE, FAILED or CANCELLED. */
	@Column(name = "status", nullable = false, length = 20)
	private String status = "PENDING";

	@Column(name = "attempts", nullable = false)
	private int attempts;

	@Column(name = "dedupe_key", nullable = false, length = 200)
	private String dedupeKey;

	/** Job input, for example the pin number. */
	@Column(name = "data", columnDefinition = "text")
	private String data;

	/** What the outside service returned, or why it failed. */
	@Column(name = "result", columnDefinition = "text")
	private String result;
}
