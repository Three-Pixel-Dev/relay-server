package com.expnai.relay.features.auth.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class RelaySignupVerifyOtpRequest {

	@NotBlank
	@Email
	private String email;

	@NotBlank
	@Size(min = 4, max = 12)
	private String otp;
}
