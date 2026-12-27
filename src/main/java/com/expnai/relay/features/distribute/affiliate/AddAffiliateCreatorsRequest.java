package com.expnai.relay.features.distribute.affiliate;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Creators the seller already knows. Only the email is required. */
public record AddAffiliateCreatorsRequest(@NotEmpty @Size(max = 1000) List<@NotNull @Valid Entry> creators) {

	/** @param link the creator's YouTube or Instagram page */
	public record Entry(
			@Size(max = 255) String name,
			@NotBlank @Size(max = 320)
			@Pattern(regexp = "\\s*[^\\s,;<>\"]+@[^\\s,;<>\"]+\\.[^\\s,;<>\"]+\\s*", message = "must be an email address")
			String email,
			@Size(max = 1900) String link) {
	}
}
