package com.expnai.relay.features.distribute.dto;

import java.util.List;

/** The channels to approve this week; null means every channel that is on. */
public record ApproveWeekRequest(List<String> channels) {
}
