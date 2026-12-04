package com.expnai.relay.features.product.dto.request;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class RelayUpdateBrandRequest {
	private String title;
	private String authorName;
	private Integer cover;
}

