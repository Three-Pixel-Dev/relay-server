package com.expnai.relay.features.product.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.expnai.relay.domain.entity.RelaySource;
import com.expnai.relay.domain.enums.RelaySourceKind;
import com.expnai.relay.features.ai.GeminiAudioTranscribeClient;
import com.expnai.relay.features.product.ingest.SourceParserService.ParseResult;
import com.expnai.relay.features.product.ingest.SourceParserService.PassageChunk;
import com.expnai.relay.features.product.ingest.SourceParserService.VideoMeta;
import com.expnai.relay.features.product.ingest.VideoLinkExtractClient.ExtractedAudio;
import com.fasterxml.jackson.databind.ObjectMapper;

class YoutubeExtractAndParseTest {

	@TempDir
	Path tempDir;

	@Test
	void singleVideoWithSufficientCaptionsSkipsSidecarAndPersistsDuration() {
		VideoLinkExtractClient extractClient = mock(VideoLinkExtractClient.class);
		when(extractClient.isConfigured()).thenReturn(true);

		String richCaptions = "talk ".repeat(600).trim();
		SourceParserService parser = new SourceParserService(
				null, null, null, null, null, null, null, null, null, extractClient, new ObjectMapper()) {
			@Override
			VideoMeta fetchSingleVideoMeta(HttpClient http, String videoId) {
				return new VideoMeta(videoId, "Deep Dive Talk", "Description", 1500.0);
			}

			@Override
			List<PassageChunk> fetchTimedCaptions(HttpClient http, String sourceLabel, VideoMeta video, int videoIdx) {
				return List.of(new PassageChunk(richCaptions, sourceLabel + ", video 1 at 0:00"));
			}
		};

		RelaySource source = new RelaySource();
		source.setKind(RelaySourceKind.YOUTUBE);
		source.setName("Deep Dive Talk");
		source.setUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ");

		ParseResult result = parser.parseSource(source, "gemini-key", null, 1L);

		assertEquals(1, result.videosRead());
		assertEquals(1500.0, result.durationSeconds());
		assertEquals(1500.0, source.getDurationSeconds());
		verify(extractClient, never()).extractAudio(anyString());
	}

	@Test
	void singleVideoWithoutCaptionsInvokesSidecarAndTranscribes() throws IOException {
		Path mp3File = Files.createTempFile(tempDir, "yt-", ".mp3");
		Files.writeString(mp3File, "fake-mp3-bytes");
		Path wavFile = Files.createTempFile(tempDir, "seg-", ".wav");
		Files.writeString(wavFile, "fake-wav-bytes");

		VideoLinkExtractClient extractClient = mock(VideoLinkExtractClient.class);
		when(extractClient.isConfigured()).thenReturn(true);
		when(extractClient.extractAudio("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
				.thenReturn(new ExtractedAudio("Masterclass Talk", 1620.0, mp3File));

		FfmpegAudioService ffmpeg = mock(FfmpegAudioService.class);
		when(ffmpeg.transcodeForTranscription(eq(mp3File), any(Path.class))).thenReturn(List.of(wavFile));

		GeminiAudioTranscribeClient transcribeClient = mock(GeminiAudioTranscribeClient.class);
		when(transcribeClient.transcribeWav(eq("gemini-key"), any(byte[].class), eq(1L), anyString()))
				.thenReturn("This is a detailed spoken transcript from the YouTube masterclass covering every step.");

		SourceParserService parser = new SourceParserService(
				null, null, null, null, null, transcribeClient, null, ffmpeg, null, extractClient, new ObjectMapper()) {
			@Override
			VideoMeta fetchSingleVideoMeta(HttpClient http, String videoId) {
				return new VideoMeta(videoId, "Masterclass Talk", "Short desc", null);
			}

			@Override
			List<PassageChunk> fetchTimedCaptions(HttpClient http, String sourceLabel, VideoMeta video, int videoIdx) {
				return List.of();
			}
		};

		RelaySource source = new RelaySource();
		source.setKind(RelaySourceKind.YOUTUBE);
		source.setName("Masterclass Talk");
		source.setUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ");

		List<String> progress = new ArrayList<>();
		ParseResult result = parser.parseSource(source, "gemini-key", progress::add, 1L);

		verify(extractClient).extractAudio("https://www.youtube.com/watch?v=dQw4w9WgXcQ");
		verify(transcribeClient).transcribeWav(eq("gemini-key"), any(byte[].class), eq(1L), anyString());
		assertEquals(1620.0, result.durationSeconds());
		assertEquals(1620.0, source.getDurationSeconds());
		assertFalse(result.chunks().isEmpty());
		assertTrue(progress.stream().anyMatch(p -> p.contains("Downloading audio from YouTube")));
		assertFalse(Files.exists(mp3File), "Temp MP3 should be cleaned up after transcription");
	}

	@Test
	void channelUrlNeverCallsSidecarExtract() {
		VideoLinkExtractClient extractClient = mock(VideoLinkExtractClient.class);
		when(extractClient.isConfigured()).thenReturn(true);

		SourceParserService parser = new SourceParserService(
				null, null, null, null, null, null, null, null, null, extractClient, new ObjectMapper()) {
			@Override
			List<VideoMeta> fetchChannelVideos(HttpClient http, String rawUrl) {
				return List.of(
						new VideoMeta("vid00000001", "Episode 1", "Episode 1 description", null),
						new VideoMeta("vid00000002", "Episode 2", "Episode 2 description", null));
			}

			@Override
			List<PassageChunk> fetchTimedCaptions(HttpClient http, String sourceLabel, VideoMeta video, int videoIdx) {
				return List.of();
			}
		};

		RelaySource source = new RelaySource();
		source.setKind(RelaySourceKind.YOUTUBE);
		source.setName("@creator");
		source.setUrl("https://www.youtube.com/@creator");

		ParseResult result = parser.parseSource(source, "gemini-key", null, 1L);

		assertEquals(2, result.videosRead());
		assertFalse(result.chunks().isEmpty());
		verify(extractClient, never()).extractAudio(anyString());
	}

	@Test
	void extractClientSanitizes502BotCheckToShortUserMessage() {
		String botCheckJson = """
				{"detail":"YouTube blocked automated download from this server. ERROR: [youtube] Sign in to confirm you're not a bot. Traceback (most recent call last)..."}
				""";
		String sanitized = VideoLinkExtractClient.sanitizeExtractErrorBody(botCheckJson);
		assertNotNull(sanitized);
		assertTrue(sanitized.contains("YouTube blocked"));
		assertFalse(sanitized.contains("Traceback"));
		assertFalse(sanitized.contains("[youtube]"));
	}

	@Test
	void extractClientIsNotConfiguredWhenEnvBlank() {
		VideoLinkExtractClient unconfigured = new VideoLinkExtractClient(new ObjectMapper(), "", "", 600, null);
		assertFalse(unconfigured.isConfigured());

		VideoLinkExtractClient partial = new VideoLinkExtractClient(new ObjectMapper(), "http://localhost:8081", "", 600, null);
		assertFalse(partial.isConfigured());

		VideoLinkExtractClient configured = new VideoLinkExtractClient(new ObjectMapper(), "http://localhost:8081", "secret", 600, null);
		assertTrue(configured.isConfigured());
	}

	@Test
	void isoDurationParsesMinutesAndSeconds() {
		assertEquals(1450.0, SourceParserService.parseIso8601DurationSeconds("PT24M10S"));
		assertEquals(3661.0, SourceParserService.parseIso8601DurationSeconds("PT1H1M1S"));
	}
}

