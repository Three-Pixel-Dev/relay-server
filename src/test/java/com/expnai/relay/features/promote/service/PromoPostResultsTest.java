package com.expnai.relay.features.promote.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.expnai.relay.features.promote.service.PromoPostResults.PlatformPostResult;
import com.fasterxml.jackson.databind.ObjectMapper;

class PromoPostResultsTest {

	private final ObjectMapper objectMapper = new ObjectMapper();

	@Test
	void parsesOldJsonWithoutPostIdOrUsernameAndRoundTripsNewFields() {
		String oldJson = "{\"youtube\":{\"status\":\"posted\",\"id\":\"yt_1\"},\"tiktok\":{\"status\":\"posted\",\"id\":\"pub_1\",\"privacy\":\"SELF_ONLY\"}}";
		Map<String, PlatformPostResult> oldParsed = PromoPostResults.read(objectMapper, oldJson);

		assertEquals("posted", oldParsed.get("tiktok").status());
		assertEquals("pub_1", oldParsed.get("tiktok").id());
		assertEquals("SELF_ONLY", oldParsed.get("tiktok").privacy());
		assertNull(oldParsed.get("tiktok").postId());
		assertNull(oldParsed.get("tiktok").username());

		Map<String, PlatformPostResult> updated = new LinkedHashMap<>();
		updated.put("youtube", PlatformPostResult.posted("yt_1"));
		updated.put("tiktok", PlatformPostResult.posted(
				"pub_2", "PUBLIC_TO_EVERYONE", "7456789012345678901", "creator.one_2"));

		String written = PromoPostResults.write(objectMapper, updated);
		Map<String, PlatformPostResult> roundTripped = PromoPostResults.read(objectMapper, written);

		PlatformPostResult tt = roundTripped.get("tiktok");
		assertEquals("posted", tt.status());
		assertEquals("pub_2", tt.id());
		assertEquals("PUBLIC_TO_EVERYONE", tt.privacy());
		assertEquals("7456789012345678901", tt.postId());
		assertEquals("creator.one_2", tt.username());
	}

	@Test
	void tiktokVideoUrlValidatesUsernameAndDigitsOnlyPostId() {
		assertEquals(
				"https://www.tiktok.com/@creator.one_2/video/7456789012345678901",
				PromoPostResults.tiktokVideoUrl("creator.one_2", "7456789012345678901"));

		assertNull(PromoPostResults.tiktokVideoUrl(null, "7456789012345678901"));
		assertNull(PromoPostResults.tiktokVideoUrl("   ", "7456789012345678901"));
		assertNull(PromoPostResults.tiktokVideoUrl("creator.one", null));
		assertNull(PromoPostResults.tiktokVideoUrl("creator.one", " "));
		assertNull(PromoPostResults.tiktokVideoUrl("@creator", "7456789012345678901"));
		assertNull(PromoPostResults.tiktokVideoUrl("bad/user", "7456789012345678901"));
		assertNull(PromoPostResults.tiktokVideoUrl("creator", "745678abc"));
		assertNull(PromoPostResults.tiktokVideoUrl("creator", "ok"));
	}
}
