package com.expnai.relay.features.reach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.expnai.relay.features.reach.ReachTokenStore.Tokens;
import com.fasterxml.jackson.databind.ObjectMapper;

class ReachPublishClientTest {

	private final ObjectMapper objectMapper = new ObjectMapper();

	@Test
	void selectTikTokPrivacyUsesConfiguredWhenAvailableElseSelfOnlyElseFirst() {
		List<String> allOptions = List.of("PUBLIC_TO_EVERYONE", "MUTUAL_FOLLOW_FRIENDS", "SELF_ONLY");

		// Configured option present -> selected
		assertEquals("PUBLIC_TO_EVERYONE",
				ReachPublishClient.selectTikTokPrivacy(allOptions, "PUBLIC_TO_EVERYONE"));
		assertEquals("SELF_ONLY",
				ReachPublishClient.selectTikTokPrivacy(allOptions, "SELF_ONLY"));

		// Configured option absent, SELF_ONLY present -> falls back to SELF_ONLY
		assertEquals("SELF_ONLY",
				ReachPublishClient.selectTikTokPrivacy(List.of("MUTUAL_FOLLOW_FRIENDS", "SELF_ONLY"), "PUBLIC_TO_EVERYONE"));

		// Neither configured nor SELF_ONLY present -> falls back to first option
		assertEquals("FOLLOWER_OF_CREATOR",
				ReachPublishClient.selectTikTokPrivacy(
						List.of("FOLLOWER_OF_CREATOR", "MUTUAL_FOLLOW_FRIENDS"), "PUBLIC_TO_EVERYONE"));

		// Empty options -> falls back to configured (or SELF_ONLY when blank)
		assertEquals("PUBLIC_TO_EVERYONE", ReachPublishClient.selectTikTokPrivacy(List.of(), "PUBLIC_TO_EVERYONE"));
		assertEquals("SELF_ONLY", ReachPublishClient.selectTikTokPrivacy(null, ""));
	}

	@Test
	@SuppressWarnings("unchecked")
	void buildTikTokFileUploadInitBodyShapesSingleAndMultiChunkUploads() {
		// Typical 10 MB Short -> single chunk
		long tenMb = 10L * 1024 * 1024;
		Map<String, Object> body = ReachPublishClient.buildTikTokFileUploadInitBody(
				"Flip through Calm Walk Guide\n#ebook #digitalproduct", "SELF_ONLY", tenMb);

		Map<String, Object> postInfo = (Map<String, Object>) body.get("post_info");
		Map<String, Object> sourceInfo = (Map<String, Object>) body.get("source_info");
		assertNotNull(postInfo);
		assertNotNull(sourceInfo);

		assertEquals("Flip through Calm Walk Guide\n#ebook #digitalproduct", postInfo.get("title"));
		assertEquals("SELF_ONLY", postInfo.get("privacy_level"));
		assertEquals(false, postInfo.get("disable_duet"));
		assertEquals(false, postInfo.get("disable_comment"));
		assertEquals(false, postInfo.get("disable_stitch"));

		assertEquals("FILE_UPLOAD", sourceInfo.get("source"));
		assertEquals(tenMb, sourceInfo.get("video_size"));
		assertEquals(tenMb, sourceInfo.get("chunk_size"));
		assertEquals(1, sourceInfo.get("total_chunk_count"));

		// Video > 64 MB (75 MB) -> 10 MB chunks, floor(75/10) = 7 chunks (last carries remainder)
		long seventyFiveMb = 75L * 1024 * 1024;
		Map<String, Object> largeBody = ReachPublishClient.buildTikTokFileUploadInitBody(
				"Long clip", "PUBLIC_TO_EVERYONE", seventyFiveMb);
		Map<String, Object> largeSource = (Map<String, Object>) largeBody.get("source_info");
		assertEquals("FILE_UPLOAD", largeSource.get("source"));
		assertEquals(seventyFiveMb, largeSource.get("video_size"));
		assertEquals(ReachPublishClient.TIKTOK_MULTI_CHUNK_BYTES, largeSource.get("chunk_size"));
		assertEquals(7, largeSource.get("total_chunk_count"));
	}

	@Test
	void tikTokRefreshFormBodyAndTokenParsingPreserveRotatedAndFallbackFields() throws Exception {
		String form = ReachPublishClient.buildTikTokRefreshFormBody("ck_1", "cs_2", "rt_3");
		assertTrue(form.contains("client_key=ck_1"));
		assertTrue(form.contains("client_secret=cs_2"));
		assertTrue(form.contains("grant_type=refresh_token"));
		assertTrue(form.contains("refresh_token=rt_3"));

		Tokens prev = new Tokens("old_access", "old_refresh", Instant.now().minusSeconds(60), "open_99", null, null);
		Tokens rotated = ReachPublishClient.parseTikTokTokenResponse(
				objectMapper.readTree("{\"access_token\":\"new_access\",\"refresh_token\":\"new_refresh\",\"expires_in\":86400}"),
				prev);
		assertEquals("new_access", rotated.accessToken());
		assertEquals("new_refresh", rotated.refreshToken());
		assertEquals("open_99", rotated.openId());
		assertTrue(rotated.expiresAt().isAfter(Instant.now().plusSeconds(80000)));

		// Missing access_token throws ReachAuthException
		assertThrows(ReachAuthException.class, () -> ReachPublishClient.parseTikTokTokenResponse(
				objectMapper.readTree("{\"error\":\"invalid_grant\"}"), prev));
	}
}
