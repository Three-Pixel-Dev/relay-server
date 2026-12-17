package com.expnai.relay.features.subscription.dto.request;

import jakarta.validation.constraints.NotBlank;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class RelayConfirmCheckoutRequest {

	@NotBlank(message = "sessionId is required")
	private String sessionId;

	/** Browser IANA zone at submit, from {@code Intl.DateTimeFormat().resolvedOptions().timeZone}. */
	@NotBlank(message = "timezone is required")
	private String timezone;

	/** Wall-clock ISO-8601 datetime with numeric offset in {@link #timezone}, at submit. */
	@NotBlank(message = "localDateTime is required")
	private String localDateTime;
}
