package com.expnai.relay.domain.entity;

import java.time.Instant;

import com.expnai.relay.common.persistence.MasterEntity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/** One finished run of a background job. */
@Getter
@Setter
@Entity
@Table(name = "relay_scheduled_job_run", indexes = {
		@Index(columnList = "job_name, started_at"),
		@Index(columnList = "started_at") })
public class RelayScheduledJobRun extends MasterEntity {

	@Column(name = "job_name", nullable = false, length = 60)
	private String jobName;

	@Column(name = "started_at", nullable = false)
	private Instant startedAt;

	@Column(name = "ended_at", nullable = false)
	private Instant endedAt;

	/** SUCCESS or FAILED. */
	@Column(name = "status", nullable = false, length = 20)
	private String status;

	/** CRON or MANUAL. */
	@Column(name = "trigger_type", nullable = false, length = 20)
	private String triggerType;

	@Column(name = "error_message", columnDefinition = "text")
	private String errorMessage;

	/** Start of the stack trace. */
	@Column(name = "error_log", columnDefinition = "text")
	private String errorLog;
}
