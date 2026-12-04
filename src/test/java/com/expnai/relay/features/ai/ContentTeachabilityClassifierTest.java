package com.expnai.relay.features.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.expnai.relay.features.ai.ContentTeachabilityClassifier.ClassificationResult;
import com.fasterxml.jackson.databind.ObjectMapper;

class ContentTeachabilityClassifierTest {

	private final ContentTeachabilityClassifier classifier =
			new ContentTeachabilityClassifier(new ObjectMapper(), null);

	@Test
	void storyOrOtherAtHighConfidenceDoesNotHardBlock() throws Exception {
		String json = """
				{
				  "teachable": false,
				  "contentType": "other",
				  "reason": "Short beginner English stories rather than a how-to guide.",
				  "confidence": 0.95
				}
				""";
		ClassificationResult result = classifier.parseResponse(json);
		assertFalse(result.nonTeachable());
		assertEquals("other", result.contentType());
	}

	@Test
	void invoiceTransactionalAtHighConfidenceHardBlocks() throws Exception {
		String json = """
				{
				  "teachable": false,
				  "contentType": "transactional",
				  "reason": "This is a commercial invoice with line items and totals.",
				  "confidence": 0.92
				}
				""";
		ClassificationResult result = classifier.parseResponse(json);
		assertTrue(result.nonTeachable());
	}

	@Test
	void cvAdministrativeAtHighConfidenceHardBlocks() throws Exception {
		String json = """
				{
				  "teachable": false,
				  "contentType": "administrative",
				  "reason": "This is a personal CV/resume listing work history.",
				  "confidence": 0.85
				}
				""";
		ClassificationResult result = classifier.parseResponse(json);
		assertTrue(result.nonTeachable());
	}

	@Test
	void transactionalBelowConfidenceThresholdDoesNotHardBlock() throws Exception {
		String json = """
				{
				  "teachable": false,
				  "contentType": "transactional",
				  "reason": "Uncertain document type.",
				  "confidence": 0.45
				}
				""";
		ClassificationResult result = classifier.parseResponse(json);
		assertFalse(result.nonTeachable());
	}
}

