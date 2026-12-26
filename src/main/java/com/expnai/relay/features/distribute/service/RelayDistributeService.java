package com.expnai.relay.features.distribute.service;

import java.util.List;

import com.expnai.relay.common.web.ApiResponse;
import com.expnai.relay.features.distribute.dto.DistributeChannelOnRequest;
import com.expnai.relay.features.distribute.dto.PostedPinResponse;
import com.expnai.relay.features.distribute.dto.WeekPlanResponse;
import com.expnai.relay.features.product.dto.response.RelayProductResponse;

public interface RelayDistributeService {

	default ApiResponse<RelayProductResponse> turnOn(Long productId, String channelId) {
		return turnOn(productId, channelId, null);
	}

	ApiResponse<RelayProductResponse> turnOn(Long productId, String channelId, DistributeChannelOnRequest request);

	ApiResponse<RelayProductResponse> turnOff(Long productId, String channelId);

	/** What approving each channel that is on would start this week. */
	ApiResponse<List<WeekPlanResponse>> weekPlan(Long productId);

	/** Pins already posted to Pinterest for this product, newest first. */
	ApiResponse<List<PostedPinResponse>> pins(Long productId);

	default ApiResponse<RelayProductResponse> approveWeek(Long productId) {
		return approveWeek(productId, null);
	}

	/** @param channelIds the channels to approve; null for every channel that is on */
	ApiResponse<RelayProductResponse> approveWeek(Long productId, List<String> channelIds);
}
