package com.expnai.relay.features.subscription;

import java.time.DateTimeException;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

import com.expnai.relay.common.exception.BusinessRuleException;

/**
 * Browser clock sent when a plan is activated. The subscription period itself
 * stays on the UTC instants {@code current_period_start} / {@code current_period_end}.
 */
public final class SubmitClock {

	/** Wall clock plus numeric offset, millisecond precision. UTC offset renders as {@code Z}. */
	private static final DateTimeFormatter LOCAL_ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX");

	private SubmitClock() {
	}

	public record Captured(String timezone, String localIso) {
	}

	public static Captured parse(String timezone, String localDateTime) {
		if (timezone == null || timezone.isBlank() || localDateTime == null || localDateTime.isBlank()) {
			throw new BusinessRuleException("timezone and localDateTime are required");
		}
		String zoneRaw = timezone.trim();
		ZoneId zone;
		try {
			zone = ZoneId.of(zoneRaw);
		}
		catch (DateTimeException ex) {
			throw new BusinessRuleException("timezone must be an IANA time zone id");
		}
		if (zone instanceof ZoneOffset || !ZoneId.getAvailableZoneIds().contains(zone.getId())) {
			throw new BusinessRuleException("timezone must be an IANA time zone id");
		}
		OffsetDateTime submitted;
		try {
			submitted = OffsetDateTime.parse(localDateTime.trim());
		}
		catch (DateTimeException ex) {
			throw new BusinessRuleException("localDateTime must be an ISO-8601 datetime with a numeric offset");
		}
		ZoneOffset zoneOffset = zone.getRules().getOffset(submitted.toInstant());
		if (!zoneOffset.equals(submitted.getOffset())) {
			throw new BusinessRuleException("localDateTime offset does not match timezone");
		}
		return new Captured(zone.getId(), LOCAL_ISO.format(submitted));
	}
}
