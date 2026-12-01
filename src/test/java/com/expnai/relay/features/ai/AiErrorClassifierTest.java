package com.expnai.relay.features.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.expnai.relay.features.ai.AiErrorClassifier.ClassifiedError;

class AiErrorClassifierTest {

	@Test
	void mapsBilling402ToFriendlyMessage() {
		ClassifiedError err = AiErrorClassifier.classify("Gemini", 402, "HTTP 402 billing not active");
		assertEquals("BILLING", err.code());
		assertTrue(err.message().contains("Gemini credit has run out"));
		assertTrue(err.message().contains("Retry"));
	}

	@Test
	void mapsRateLimit429ToFriendlyMessage() {
		ClassifiedError err = AiErrorClassifier.classify("Gemini", new RuntimeException("429 RESOURCE_EXHAUSTED: quota exceeded"));
		assertEquals("RATE_LIMIT", err.code());
		assertTrue(err.message().contains("rate-limited"));
		assertFalse(err.message().contains("RESOURCE_EXHAUSTED"));
	}

	@Test
	void mapsAuth401ToConnectionsHint() {
		ClassifiedError err = AiErrorClassifier.classify("OpenAI", 401, "Incorrect API key provided");
		assertEquals("AUTH", err.code());
		assertTrue(err.message().contains("OpenAI key was rejected"));
		assertTrue(err.message().contains("Connections"));
	}

	@Test
	void maps400ApiKeyNotValidToAuthProviderException() {
		AiProviderException ex = AiErrorClassifier.toException(
				"Gemini", new RuntimeException("400 . API key not valid. Please pass a valid API key."));
		assertEquals("AUTH", ex.getErrorCode());
		assertTrue(ex.getMessage().contains("Gemini key was rejected"));
		assertFalse(ex.getMessage().contains("400"));
	}

	@Test
	void maps500ToTransientRetry() {
		ClassifiedError err = AiErrorClassifier.classify("Gemini", 503, "Service Unavailable");
		assertEquals("TRANSIENT", err.code());
		assertTrue(err.message().contains("temporarily unavailable"));
	}
}

