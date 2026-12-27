package com.expnai.relay.features.subscription.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.expnai.relay.common.web.ApiResponse;
import com.expnai.relay.domain.entity.RelaySubscription;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelaySubscriptionStatus;
import com.expnai.relay.domain.repository.RelaySubscriptionRepository;
import com.expnai.relay.features.auth.security.RelayUserPrincipal;
import com.expnai.relay.features.product.controller.RelayProductController;
import com.expnai.relay.features.promote.controller.RelayPromoteController;
import com.expnai.relay.features.subscription.service.SubscriptionAccessService;
import com.expnai.relay.features.whop.controller.RelayWhopController;

class RequiresPlanInterceptorTest {

	private final RelaySubscriptionRepository subscriptions = mock(RelaySubscriptionRepository.class);
	private final SubscriptionAccessService access = new SubscriptionAccessService(subscriptions);

	private MockMvc mvc() {
		return MockMvcBuilders.standaloneSetup(new TestController())
				.addInterceptors(new RequiresPlanInterceptor(access))
				.setControllerAdvice(new com.expnai.relay.common.web.GlobalExceptionHandler())
				.build();
	}

	private RelayUserPrincipal authenticate() {
		RelayUser user = new RelayUser();
		user.setId(7L);
		RelayUserPrincipal principal = new RelayUserPrincipal(user);
		SecurityContextHolder.getContext().setAuthentication(
				new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
		return principal;
	}

	@Test
	void gatedEndpointGives422WithoutPlanAndPassesWithOne() throws Exception {
		authenticate();
		when(subscriptions.findByUserIdOrderByCreatedAtDesc(7L)).thenReturn(List.of());

		mvc().perform(post("/test/gated")).andExpect(status().isUnprocessableEntity())
				.andExpect(jsonPath("$.meta.code").value("SUB_REQUIRED"))
				.andExpect(jsonPath("$.message").value("Choose a plan to build a product."));

		RelaySubscription active = new RelaySubscription();
		active.setStatus(RelaySubscriptionStatus.ACTIVE);
		when(subscriptions.findByUserIdOrderByCreatedAtDesc(7L)).thenReturn(List.of(active));

		mvc().perform(post("/test/gated")).andExpect(status().isOk());
	}

	@Test
	void openEndpointPassesWithoutAPlan() throws Exception {
		authenticate();
		when(subscriptions.findByUserIdOrderByCreatedAtDesc(7L)).thenReturn(List.of());
		mvc().perform(get("/test/open")).andExpect(status().isOk());
	}

	@Test
	void annotatedMethodsAreExactlyTheRequiredSet() {
		Set<String> expected = Set.of(
				"RelayProductController#createProduct", "RelayProductController#addSources",
				"RelayProductController#uploadSources", "RelayProductController#reingestSources",
				"RelayProductController#proceed", "RelayProductController#continueQualityGate",
				"RelayProductController#approve", "RelayProductController#patchPocket",
				"RelayProductController#patchType", "RelayProductController#choosePocket",
				"RelayProductController#chooseType", "RelayProductController#addSection",
				"RelayProductController#regenerateSection", "RelayProductController#updateBrand",
				"RelayProductController#generateListingDraft", "RelayProductController#suggest",
				"RelayProductController#reopenFastChoice", "RelayProductController#resume",
				"RelayWhopController#publish",
				"RelayPromoteController#start", "RelayPromoteController#approve",
				"RelayPromoteController#redo", "RelayPromoteController#retryFailed",
				"RelayPromoteController#schedule", "RelayPromoteController#retryPost",
				"RelayPromoteController#generatePins");
		Set<String> actual = Set.of();
		for (Class<?> type : List.of(RelayProductController.class, RelayWhopController.class, RelayPromoteController.class)) {
			for (Method method : type.getDeclaredMethods()) {
				if (method.isAnnotationPresent(RequiresPlan.class)) {
					actual = new java.util.HashSet<>(actual);
					actual.add(type.getSimpleName() + "#" + method.getName());
				}
			}
		}
		assertEquals(expected, actual);
		assertTrue(actual.size() == 26);
	}

	@RestController
	@RequestMapping("/test")
	static class TestController {
		@RequiresPlan(message = "Choose a plan to build a product.")
		@PostMapping("/gated")
		ApiResponse<Void> gated() {
			return ApiResponse.ok("OK");
		}

		@GetMapping("/open")
		ApiResponse<Void> open() {
			return ApiResponse.ok("OK");
		}
	}
}
