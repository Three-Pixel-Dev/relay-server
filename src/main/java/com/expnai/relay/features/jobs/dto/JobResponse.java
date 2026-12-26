package com.expnai.relay.features.jobs.dto;

import java.time.Instant;

public record JobResponse(String name, String title, String group, String cronExpression, String timezone,
		boolean active, boolean running, Instant nextRunAt, JobRunResponse lastRun) {
}
