package com.expnai.relay.features.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.expnai.relay.features.ai.SourceSummaryLlmService.GeneratedSourceProfile;
import com.fasterxml.jackson.databind.ObjectMapper;

class SourceSummaryLlmServiceTest {

	private final SourceSummaryLlmService service =
			new SourceSummaryLlmService(new ObjectMapper(), null);

	@Test
	void cautiousVerdictDoesNotOverrideViableTrue() {
		String json = """
				{
				  "niche": "Beginner English graded stories",
				  "transformation": "Helps ESL beginners build reading fluency through short stories.",
				  "themes": [
				    {"t": "Everyday dialogues", "d": "Simple conversations for beginners."}
				  ],
				  "verdict": "While not a typical how-to framework (not viable as a technical manual), it works well as a beginner graded reader.",
				  "audience": "Adult English learners at A1-A2 level.",
				  "voice": "Warm and simple.",
				  "viable": true
				}
				""";
		GeneratedSourceProfile profile = service.parseResponse(json);
		assertTrue(profile.viable());
	}

	@Test
	void invoiceViableFalseStaysFalse() {
		String json = """
				{
				  "niche": "",
				  "transformation": "None.",
				  "themes": [],
				  "verdict": "This is an invoice and cannot support a paid digital product.",
				  "audience": "None.",
				  "voice": "Administrative.",
				  "viable": false
				}
				""";
		GeneratedSourceProfile profile = service.parseResponse(json);
		assertFalse(profile.viable());
		assertEquals("", profile.niche());
		assertEquals("", profile.transformation());
		assertEquals("", profile.audience());
		assertEquals("", profile.voice());
		assertTrue(profile.themes().isEmpty());
	}

	@Test
	void clampLevelAllowsHighWhenMassIsNotThin() {
		assertEquals("High", SourceSummaryLlmService.clampLevel("High", false));
		assertEquals("Medium-high", SourceSummaryLlmService.clampLevel("Medium-high", false));
		assertEquals("Medium", SourceSummaryLlmService.clampLevel("Medium", false));
		assertEquals("Medium-high", SourceSummaryLlmService.clampLevel("High", true));
		assertEquals("Medium", SourceSummaryLlmService.clampLevel("Medium", true));
	}

	@Test
	void parsesOptionalAdvisoryFieldWithoutError() {
		String json = """
				{
				  "niche": "Dog daycare and boarding preparation",
				  "transformation": "Helps owners prepare nervous dogs for calm overnight boarding.",
				  "themes": [
				    {"t": "Warm family positioning", "d": "Captions highlight trust and care."}
				  ],
				  "verdict": "A short boarding prep checklist could work, though deeper step-by-step methods are needed for a full guide.",
				  "audience": "Local dog owners booking boarding for the first time.",
				  "voice": "Warm and reassuring.",
				  "viable": true,
				  "advisory": "Add a written onboarding guide or long Q&A video to flesh out the step-by-step method."
				}
				""";
		GeneratedSourceProfile profile = service.parseResponse(json);
		assertTrue(profile.viable());
		assertEquals("Add a written onboarding guide or long Q&A video to flesh out the step-by-step method.",
				profile.advisory());
	}
}

