package com.expnai.relay.features.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.expnai.relay.features.ai.StructureLlmService.GeneratedSection;
import com.fasterxml.jackson.databind.ObjectMapper;

class StructureLlmServiceTest {

	private final StructureLlmService service = new StructureLlmService(new ObjectMapper(), null);

	@Test
	void parseResponseRespectsLoweredBudgetMaxAllowed() {
		StringBuilder sections = new StringBuilder("[");
		for (int i = 1; i <= 11; i++) {
			if (i > 1) {
				sections.append(",");
			}
			sections.append("{\"title\":\"Section ").append(i).append("\",\"moment\":\"Moment ").append(i).append("\"}");
		}
		sections.append("]");
		String json = "{\"sections\":" + sections + "}";

		List<GeneratedSection> parsed = service.parseResponse(json, 5);
		assertEquals(6, parsed.size());
	}
}

