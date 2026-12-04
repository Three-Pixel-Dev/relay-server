package com.expnai.relay.features.whop.dto.request;

import java.math.BigDecimal;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class RelayWhopDraftRequest {

	@DecimalMin(value = "1.00", message = "Price must be at least 1.00")
	@Schema(description = "Draft one-time price charged at Whop checkout")
	private BigDecimal price;

	@Size(max = 3)
	@Schema(description = "ISO currency code, defaults to USD", example = "USD")
	private String currency;

	@Size(max = 80, message = "Title must be 80 characters or fewer")
	@Schema(description = "Draft product title for Whop")
	private String title;

	@Size(max = 80, message = "Short headline must be 80 characters or fewer")
	@Schema(description = "Draft short headline shown under the title")
	private String headline;

	@Size(max = 1500, message = "Description must be 1,500 characters or fewer")
	@Schema(description = "Draft listing description for Whop")
	private String description;

	@DecimalMin(value = "0", message = "Affiliate percentage must be between 0 and 100")
	@DecimalMax(value = "100", message = "Affiliate percentage must be between 0 and 100")
	@Schema(description = "Affiliate commission percentage (0 disables affiliates)")
	private BigDecimal affiliatePercent;
}
