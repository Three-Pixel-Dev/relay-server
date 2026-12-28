package com.expnai.relay.features.trending;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.expnai.relay.common.web.ApiResponse;
import com.expnai.relay.features.trending.TrendingIdeaService.TrendingIdeasResponse;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/trending-ideas")
@RequiredArgsConstructor
@Tag(name = "Trending ideas")
public class TrendingIdeaController {

	private final TrendingIdeaService trendingIdeaService;

	@GetMapping
	@Operation(summary = "Weekly trending digital product ideas with real market numbers")
	public ApiResponse<TrendingIdeasResponse> getTrendingIdeas() {
		return ApiResponse.ok("Trending ideas", trendingIdeaService.getTrendingIdeas());
	}
}
