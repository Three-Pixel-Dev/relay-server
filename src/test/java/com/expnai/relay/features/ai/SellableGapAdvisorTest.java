package com.expnai.relay.features.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.expnai.relay.features.ai.SellableGapAdvisor.GapAdvice;
import com.fasterxml.jackson.databind.ObjectMapper;

class SellableGapAdvisorTest {

	private final SellableGapAdvisor advisor = new SellableGapAdvisor(new ObjectMapper(), null);

	@Test
	void parsesStructuredJsonIntoGapAdvice() {
		String json = """
				{
				  "have": "Your public Instagram captions establish a warm dog-boarding voice and local pet-owner audience.",
				  "need": ["Step-by-step boarding prep checklist", "Worked examples for anxious dogs"],
				  "suggestedSources": "Add a 20-minute Q&A video or your written onboarding guide PDF.",
				  "advisory": "Your Instagram posts already capture your voice and audience, but public captions are not enough for a full manuscript. You are still missing a repeatable step-by-step method and worked examples. Add a 20+ minute talk or your onboarding PDF so we can write a sellable guide."
				}
				""";

		GapAdvice advice = advisor.parseResponse(json, "fallback");

		assertTrue(advice.have().contains("dog-boarding voice"));
		assertEquals(List.of("Step-by-step boarding prep checklist", "Worked examples for anxious dogs"), advice.need());
		assertTrue(advice.suggestedSources().contains("onboarding guide PDF"));
		assertTrue(advice.advisory().contains("public captions are not enough"));
	}

	@Test
	void emptyOrInvalidJsonUsesFallbackAdvisory() {
		String fallback = "An Instagram profile alone is usually enough for voice and audience. Add a document or a long video so we can write a sellable product.";

		assertEquals(fallback, advisor.parseResponse("", fallback).advisory());
		assertEquals(fallback, advisor.parseResponse("not valid json", fallback).advisory());
		assertEquals(fallback, advisor.parseResponse("{\"have\":\"voice only\",\"advisory\":\"\"}", fallback).advisory());
	}
}

