package com.expnai.relay.features.jobs.dto;

import java.time.Instant;

import com.expnai.relay.domain.entity.RelayScheduledJobRun;

public record JobRunResponse(Instant startedAt, Instant endedAt, String status, String triggerType,
		String errorMessage, String errorLog) {

	public static JobRunResponse of(RelayScheduledJobRun run) {
		return new JobRunResponse(run.getStartedAt(), run.getEndedAt(), run.getStatus(), run.getTriggerType(),
				run.getErrorMessage(), run.getErrorLog());
	}
}
