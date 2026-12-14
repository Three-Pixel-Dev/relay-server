package com.expnai.relay.features.distribute.service;

import com.expnai.relay.common.web.ApiResponse;
import com.expnai.relay.features.distribute.dto.DistributeChannelOnRequest;
import com.expnai.relay.features.product.dto.response.RelayProductResponse;

public interface RelayDistributeService {

	default ApiResponse<RelayProductResponse> turnOn(Long productId, String channelId) {
		return turnOn(productId, channelId, null);
	}

	ApiResponse<RelayProductResponse> turnOn(Long productId, String channelId, DistributeChannelOnRequest request);

	ApiResponse<RelayProductResponse> turnOff(Long productId, String channelId);

	ApiResponse<RelayProductResponse> approveWeek(Long productId);
}
