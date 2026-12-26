package com.expnai.relay.features.jobs.dto;

/** Fields left out stay as they are. */
public record JobUpdateRequest(String cronExpression, Boolean active) {
}
