package com.expnai.relay.features.promote.service;

import java.util.List;

import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;

import com.expnai.relay.common.web.ApiResponse;
import com.expnai.relay.features.product.dto.response.RelayProductResponse;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PromoPinDto;
import com.expnai.relay.features.promote.dto.SchedulePromoteRequest;
import com.expnai.relay.features.promote.dto.UpdatePromoVideoRequest;

public interface RelayPromoteService {

	ApiResponse<RelayProductResponse> start(Long productId);

	ApiResponse<RelayProductResponse> approve(Long productId);

	ApiResponse<RelayProductResponse> redo(Long productId);

	ApiResponse<RelayProductResponse> retryFailed(Long productId);

	ApiResponse<RelayProductResponse> schedule(Long productId);

	ApiResponse<RelayProductResponse> schedule(Long productId, SchedulePromoteRequest request);

	ApiResponse<RelayProductResponse> updateVideo(Long productId, Long assetId, UpdatePromoVideoRequest request);

	ApiResponse<RelayProductResponse> retryPost(Long productId, Long assetId);

	ApiResponse<RelayProductResponse> cancelSchedule(Long productId);

	ApiResponse<RelayProductResponse> generatePins(Long productId);

	ApiResponse<RelayProductResponse> generatePins(Long productId, boolean regenerate);

	ApiResponse<List<PromoPinDto>> listPins(Long productId);

	ResponseEntity<Resource> getPinImage(Long productId, Long assetId);
}
