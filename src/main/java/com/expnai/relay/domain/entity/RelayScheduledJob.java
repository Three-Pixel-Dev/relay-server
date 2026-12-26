package com.expnai.relay.domain.entity;

import com.expnai.relay.common.persistence.MasterEntity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

/** When a background job runs. Added with the default from code, then changed here without a deploy. */
@Getter
@Setter
@Entity
@Table(name = "relay_scheduled_job", uniqueConstraints = @UniqueConstraint(columnNames = "name"))
public class RelayScheduledJob extends MasterEntity {

	@Column(name = "name", nullable = false, length = 60)
	private String name;

	/** Quartz cron expression, read in relay.jobs.timezone. */
	@Column(name = "cron_expression", nullable = false, length = 120)
	private String cronExpression;

	@Column(name = "is_active", nullable = false)
	private boolean active = true;
}
