package com.expnai.relay.features.whop.dto.request;

import java.math.BigDecimal;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class RelayWhopPublishRequest {

	@NotNull
	@DecimalMin(value = "1.00", message = "Price must be at least 1.00")
	@Schema(description = "One-time price charged at Whop checkout")
	private BigDecimal price;

	@Size(max = 3)
	@Schema(description = "ISO currency code, defaults to USD", example = "USD")
	private String currency;

	@Size(max = 80)
	@Schema(description = "Product title on Whop. Defaults to the saved draft or cover title.")
	private String title;

	@Size(max = 80)
	@Schema(description = "Short headline shown under the title")
	private String headline;

	@Size(max = 1500)
	@Schema(description = "Listing description sent to Whop (up to 1,500 characters including section summary)")
	private String description;

	@DecimalMin(value = "0", message = "Affiliate percentage must be between 0 and 100")
	@DecimalMax(value = "100", message = "Affiliate percentage must be between 0 and 100")
	@Schema(description = "Percent of each sale paid to Whop affiliates. Defaults to 0 (affiliates explicitly disabled).")
	private BigDecimal affiliatePercent;

	@Size(max = 8_000_000)
	@Schema(description = "Base64 PNG of the template cover shown in the listing preview. "
			+ "Used only when the product has no generated cover image.")
	private String templateCoverPng;
}
