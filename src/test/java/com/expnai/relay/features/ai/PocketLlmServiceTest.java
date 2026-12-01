package com.expnai.relay.features.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.expnai.relay.features.ai.PocketLlmService.GeneratedPocket;
import com.fasterxml.jackson.databind.ObjectMapper;

class PocketLlmServiceTest {

	private final PocketLlmService service = new PocketLlmService(new ObjectMapper(), null);

	@Test
	void parsesPocketsEvenWhenScoresOmittedFromLlmJson() {
		String json = """
				{
				  "pockets": [
				    {
				      "h": "I help nervous dog owners prep for boarding without guilt",
				      "ind": "Pet Care",
				      "niche": "Dog boarding prep",
				      "know": "Onboarding checklists and calm-transition routines.",
				      "prob": "Owners worry their dog will panic overnight.",
				      "src": ["Your sources: Warm boarding positioning"],
				      "rec": true,
				      "grounded": true
				    },
				    {
				      "h": "I help busy puppy parents build crate habits without sleepless nights",
				      "ind": "Pet Care",
				      "niche": "Puppy crate training",
				      "know": "Daily schedules and calming drills.",
				      "prob": "Puppies bark all night.",
				      "src": [],
				      "rec": false,
				      "grounded": true
				    }
				  ]
				}
				""";

		List<GeneratedPocket> pockets = service.parsePocketsResponse(json, true);
		assertEquals(2, pockets.size());
		assertTrue(pockets.get(0).rec());
		assertEquals("Dog boarding prep", pockets.get(0).niche());
		assertEquals(1, pockets.get(0).src().size());
	}
}

