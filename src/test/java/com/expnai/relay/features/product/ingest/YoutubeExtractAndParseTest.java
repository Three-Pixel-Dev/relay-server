package com.expnai.relay.features.product.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelaySource;
import com.expnai.relay.domain.entity.RelaySourceProfile;
import com.expnai.relay.domain.enums.RelaySourceKind;
import com.expnai.relay.domain.enums.RelaySourceStatus;
import com.expnai.relay.features.ai.AiPricingService;
import com.expnai.relay.features.ai.AiProviderException;
import com.expnai.relay.features.ai.GeminiAudioTranscribeClient;
import com.expnai.relay.features.product.dto.response.RelayProductResponse;
import com.expnai.relay.features.product.ingest.SourceParserService.ParseResult;
import com.expnai.relay.features.product.ingest.SourceParserService.PassageChunk;
import com.expnai.relay.features.product.ingest.SourceParserService.VideoMeta;
import com.expnai.relay.features.product.ingest.VideoLinkExtractClient.ExtractedAudio;
import com.expnai.relay.features.product.mapper.RelayProductMapper;
import com.fasterxml.jackson.databind.ObjectMapper;

class YoutubeExtractAndParseTest {

	@TempDir
	Path tempDir;

	private final ObjectMapper objectMapper = new ObjectMapper();

	@Test
	void singleVideoWithSufficientCaptionsSkipsSidecarAndReportsCaptionCoverage() {
		VideoLinkExtractClient extractClient = mock(VideoLinkExtractClient.class);
		when(extractClient.isConfigured()).thenReturn(true);

		String richCaptions = "talk ".repeat(600).trim();
		SourceParserService parser = new SourceParserService(
				null, null, null, null, null, null, null, null, null, extractClient, objectMapper) {
			@Override
			VideoMeta fetchSingleVideoMeta(HttpClient http, String videoId) {
				return new VideoMeta(videoId, "Deep Dive Talk", "Description text that should not be indexed", 1500.0);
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
		assertNotNull(result.youtubeCoverage());
		assertFalse(result.youtubeCoverage().isChannel());
		assertEquals(1, result.youtubeCoverage().videosChecked());
		assertEquals(1, result.youtubeCoverage().videosWithText());
		assertEquals(1, result.youtubeCoverage().captionedVideos());
		assertEquals(0, result.youtubeCoverage().transcribedVideos());
		assertTrue(result.youtubeCoverage().missingVideos().isEmpty());
		assertEquals(YoutubeSourceCoverage.ORIGIN_YOUTUBE_CAPTIONS, result.chunks().get(0).contentOrigin());
		verify(extractClient, never()).extractAudio(anyString());
	}

	@Test
	void singleVideoWithoutCaptionsInvokesSidecarAndCountsAsTranscribed() throws IOException {
		Path mp3File = Files.createTempFile(tempDir, "yt-", ".mp3");
		Files.writeString(mp3File, "fake-mp3-bytes");
		Path wavFile = Files.createTempFile(tempDir, "seg-", ".wav");
		Files.writeString(wavFile, "fake-wav-bytes");

		VideoLinkExtractClient extractClient = mock(VideoLinkExtractClient.class);
		when(extractClient.isConfigured()).thenReturn(true);
		when(extractClient.extractAudio(eq("https://www.youtube.com/watch?v=dQw4w9WgXcQ"), eq(3600), any()))
				.thenReturn(new ExtractedAudio("Masterclass Talk", 1620.0, mp3File));

		FfmpegAudioService ffmpeg = mock(FfmpegAudioService.class);
		when(ffmpeg.getMaxDurationSeconds()).thenReturn(3600);
		when(ffmpeg.transcodeForTranscription(eq(mp3File), any(Path.class), eq(3600))).thenReturn(List.of(wavFile));

		GeminiAudioTranscribeClient transcribeClient = mock(GeminiAudioTranscribeClient.class);
		when(transcribeClient.transcribeWav(eq("gemini-key"), any(byte[].class), eq(1L), anyString()))
				.thenReturn("This is a detailed spoken transcript from the YouTube masterclass covering every step.");

		SourceParserService parser = new SourceParserService(
				null, null, null, null, null, transcribeClient, null, ffmpeg, null, extractClient, objectMapper) {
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

		verify(extractClient).extractAudio(eq("https://www.youtube.com/watch?v=dQw4w9WgXcQ"), eq(3600), any());
		verify(transcribeClient).transcribeWav(eq("gemini-key"), any(byte[].class), eq(1L), anyString());
		assertEquals(1620.0, result.durationSeconds());
		assertEquals(1620.0, source.getDurationSeconds());
		assertFalse(result.chunks().isEmpty());
		assertEquals(YoutubeSourceCoverage.ORIGIN_AUDIO_TRANSCRIPT, result.chunks().get(0).contentOrigin());
		assertNotNull(result.youtubeCoverage());
		assertEquals(1, result.youtubeCoverage().videosChecked());
		assertEquals(1, result.youtubeCoverage().videosWithText());
		assertEquals(0, result.youtubeCoverage().captionedVideos());
		assertEquals(1, result.youtubeCoverage().transcribedVideos());
		assertTrue(progress.stream().anyMatch(p -> p.contains(": video 1 / 1 (transcribing audio)")),
				"YouTube parsing should emit per-video transcription progress");
		assertFalse(Files.exists(mp3File), "Temp MP3 should be cleaned up after transcription");
	}

	@Test
	void singleVideoZeroUsableTextNeverIndexesTitleOrDescriptionAndOffersUploadRecovery() {
		VideoLinkExtractClient extractClient = mock(VideoLinkExtractClient.class);
		when(extractClient.isConfigured()).thenReturn(false);

		SourceParserService parser = new SourceParserService(
				null, null, null, null, null, null, null, null, null, extractClient, objectMapper) {
			@Override
			VideoMeta fetchSingleVideoMeta(HttpClient http, String videoId) {
				return new VideoMeta(videoId, "Secret Strategy Video", "Long description that must NOT become a passage", 600.0);
			}

			@Override
			List<PassageChunk> fetchTimedCaptions(HttpClient http, String sourceLabel, VideoMeta video, int videoIdx) {
				return List.of();
			}
		};

		RelaySource source = new RelaySource();
		source.setKind(RelaySourceKind.YOUTUBE);
		source.setName("Secret Strategy Video");
		source.setUrl("https://youtu.be/abcDEF12345");

		YoutubeIngestionException ex = assertThrows(
				YoutubeIngestionException.class,
				() -> parser.parseSource(source, "gemini-key", null, 1L));

		assertTrue(ex.getMessage().contains("Secret Strategy Video"));
		assertTrue(ex.getMessage().contains("0 / 1"));
		assertTrue(ex.getMessage().toLowerCase().contains("upload"));
		assertNotNull(ex.getCoverage());
		assertEquals(1, ex.getCoverage().videosChecked());
		assertEquals(0, ex.getCoverage().videosWithText());
		assertEquals(0, ex.getCoverage().captionedVideos());
		assertEquals(0, ex.getCoverage().transcribedVideos());
		assertEquals(1, ex.getCoverage().missingVideos().size());
	}

	@Test
	void channelMixedResultsCountsEachVideoOnceAndReportsMissingVideos() throws IOException {
		Path mp3File = Files.createTempFile(tempDir, "ch-vid2-", ".mp3");
		Files.writeString(mp3File, "fake-mp3");
		Path wavFile = Files.createTempFile(tempDir, "ch-seg2-", ".wav");
		Files.writeString(wavFile, "fake-wav");

		VideoLinkExtractClient extractClient = mock(VideoLinkExtractClient.class);
		when(extractClient.isConfigured()).thenReturn(true);
		when(extractClient.extractAudio(eq("https://www.youtube.com/watch?v=vid00000002"), eq(1800), any()))
				.thenReturn(new ExtractedAudio("Episode 2", 420.0, mp3File));
		when(extractClient.extractAudio(eq("https://www.youtube.com/watch?v=vid00000003"), eq(1800), any()))
				.thenThrow(new IllegalArgumentException("YouTube blocked automated audio download for this video."));

		FfmpegAudioService ffmpeg = mock(FfmpegAudioService.class);
		when(ffmpeg.getMaxDurationSeconds()).thenReturn(3600);
		when(ffmpeg.transcodeForTranscription(eq(mp3File), any(Path.class), eq(1800))).thenReturn(List.of(wavFile));

		GeminiAudioTranscribeClient transcribeClient = mock(GeminiAudioTranscribeClient.class);
		when(transcribeClient.transcribeWav(eq("gemini-key"), any(byte[].class), eq(1L), anyString()))
				.thenReturn("Spoken transcript from episode two with clear teaching steps for beginners.");

		String richCaptions = "lesson ".repeat(550).trim();
		SourceParserService parser = new SourceParserService(
				null, null, null, null, null, transcribeClient, null, ffmpeg, null, extractClient, objectMapper) {
			@Override
			List<VideoMeta> fetchChannelVideos(HttpClient http, String rawUrl) {
				// Fewer than 30 discovered videos (M = 3)
				return List.of(
						new VideoMeta("vid00000001", "Episode 1", "Desc 1 must not be indexed", 300.0),
						new VideoMeta("vid00000002", "Episode 2", "Desc 2 must not be indexed", 420.0),
						new VideoMeta("vid00000003", "Episode 3", "Desc 3 must not be indexed", 500.0));
			}

			@Override
			List<PassageChunk> fetchTimedCaptions(HttpClient http, String sourceLabel, VideoMeta video, int videoIdx) {
				if ("vid00000001".equals(video.videoId())) {
					return List.of(new PassageChunk(richCaptions, sourceLabel + ", video 1 at 0:00"));
				}
				return List.of();
			}
		};

		RelaySource source = new RelaySource();
		source.setKind(RelaySourceKind.YOUTUBE);
		source.setName("@creator");
		source.setUrl("https://www.youtube.com/@creator");

		List<String> progress = new ArrayList<>();
		ParseResult result = parser.parseSource(source, "gemini-key", progress::add, 1L);

		YoutubeSourceCoverage cov = result.youtubeCoverage();
		assertNotNull(cov);
		assertTrue(cov.isChannel());
		assertEquals(3, cov.videosChecked());
		assertEquals(2, cov.videosWithText());
		assertEquals(1, cov.captionedVideos());
		assertEquals(1, cov.transcribedVideos());
		assertEquals(cov.videosWithText(), cov.captionedVideos() + cov.transcribedVideos());
		assertEquals(2, result.videosRead());

		// Missing video 3 is reported and its description never became a passage
		assertEquals(1, cov.missingVideos().size());
		assertEquals("Episode 3", cov.missingVideos().get(0).title());
		assertTrue(result.chunks().stream().noneMatch(c -> c.text().contains("Desc 3")));
		assertTrue(result.chunks().stream().anyMatch(c -> YoutubeSourceCoverage.ORIGIN_YOUTUBE_CAPTIONS.equals(c.contentOrigin())));
		assertTrue(result.chunks().stream().anyMatch(c -> YoutubeSourceCoverage.ORIGIN_AUDIO_TRANSCRIPT.equals(c.contentOrigin())));
		assertTrue(progress.stream().anyMatch(p -> p.contains(": video 1 / 3 (captions)")),
				"Channel parsing should emit video i / N captions progress");
		assertTrue(progress.stream().anyMatch(p -> p.contains(": video 2 / 3 (transcribing audio)")),
				"Channel parsing should emit video i / N audio transcription progress");
	}

	@Test
	void channelZeroUsableVideosFailsWithActionableErrorAndNeverIndexesMetadata() {
		VideoLinkExtractClient extractClient = mock(VideoLinkExtractClient.class);
		when(extractClient.isConfigured()).thenReturn(false);

		SourceParserService parser = new SourceParserService(
				null, null, null, null, null, null, null, null, null, extractClient, objectMapper) {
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

		YoutubeIngestionException ex = assertThrows(
				YoutubeIngestionException.class,
				() -> parser.parseSource(source, "gemini-key", null, 1L));

		assertEquals(2, ex.getCoverage().videosChecked());
		assertEquals(0, ex.getCoverage().videosWithText());
		assertEquals(2, ex.getCoverage().missingVideos().size());
		assertTrue(ex.getMessage().contains("Episode 1"));
		assertTrue(ex.getMessage().contains("Episode 2"));
		assertTrue(ex.getMessage().toLowerCase().contains("upload"));
	}

	@Test
	void shortCaptionsReplacedByAudioTranscriptCountOnlyUnderTranscribed() throws IOException {
		Path mp3File = Files.createTempFile(tempDir, "short-cap-", ".mp3");
		Files.writeString(mp3File, "fake-mp3");
		Path wavFile = Files.createTempFile(tempDir, "short-seg-", ".wav");
		Files.writeString(wavFile, "fake-wav");

		VideoLinkExtractClient extractClient = mock(VideoLinkExtractClient.class);
		when(extractClient.isConfigured()).thenReturn(true);
		when(extractClient.extractAudio(anyString(), eq(3600), any()))
				.thenReturn(new ExtractedAudio("Short Caption Video", 600.0, mp3File));

		FfmpegAudioService ffmpeg = mock(FfmpegAudioService.class);
		when(ffmpeg.getMaxDurationSeconds()).thenReturn(3600);
		when(ffmpeg.transcodeForTranscription(eq(mp3File), any(Path.class), eq(3600))).thenReturn(List.of(wavFile));

		GeminiAudioTranscribeClient transcribeClient = mock(GeminiAudioTranscribeClient.class);
		when(transcribeClient.transcribeWav(eq("gemini-key"), any(byte[].class), eq(1L), anyString()))
				.thenReturn("Full spoken transcript replacing the short captions with complete instructions.");

		String shortCaptions = "Brief intro caption with fewer than five hundred words in total.";
		SourceParserService parser = new SourceParserService(
				null, null, null, null, null, transcribeClient, null, ffmpeg, null, extractClient, objectMapper) {
			@Override
			VideoMeta fetchSingleVideoMeta(HttpClient http, String videoId) {
				return new VideoMeta(videoId, "Short Caption Video", "Desc", 600.0);
			}

			@Override
			List<PassageChunk> fetchTimedCaptions(HttpClient http, String sourceLabel, VideoMeta video, int videoIdx) {
				return List.of(new PassageChunk(shortCaptions, sourceLabel + " at 0:00"));
			}
		};

		RelaySource source = new RelaySource();
		source.setKind(RelaySourceKind.YOUTUBE);
		source.setName("Short Caption Video");
		source.setUrl("https://www.youtube.com/watch?v=shortCap123");

		ParseResult result = parser.parseSource(source, "gemini-key", null, 1L);

		assertEquals(1, result.youtubeCoverage().videosWithText());
		assertEquals(0, result.youtubeCoverage().captionedVideos());
		assertEquals(1, result.youtubeCoverage().transcribedVideos());
		assertTrue(result.youtubeCoverage().warnings().isEmpty());
		assertEquals(YoutubeSourceCoverage.ORIGIN_AUDIO_TRANSCRIPT, result.chunks().get(0).contentOrigin());
	}

	@Test
	void shortCaptionsRetainedWithWarningWhenAudioTranscriptionFails() {
		VideoLinkExtractClient extractClient = mock(VideoLinkExtractClient.class);
		when(extractClient.isConfigured()).thenReturn(true);
		when(extractClient.extractAudio(anyString(), eq(3600), any()))
				.thenThrow(new IllegalArgumentException("YouTube blocked automated audio download."));

		FfmpegAudioService ffmpeg = mock(FfmpegAudioService.class);
		when(ffmpeg.getMaxDurationSeconds()).thenReturn(3600);

		String shortUsableCaptions = "These captions are shorter than five hundred words but still contain usable teaching text.";
		SourceParserService parser = new SourceParserService(
				null, null, null, null, null, null, null, ffmpeg, null, extractClient, objectMapper) {
			@Override
			VideoMeta fetchSingleVideoMeta(HttpClient http, String videoId) {
				return new VideoMeta(videoId, "Short Fallback Video", "Desc", 300.0);
			}

			@Override
			List<PassageChunk> fetchTimedCaptions(HttpClient http, String sourceLabel, VideoMeta video, int videoIdx) {
				return List.of(new PassageChunk(shortUsableCaptions, sourceLabel + " at 0:00"));
			}
		};

		RelaySource source = new RelaySource();
		source.setKind(RelaySourceKind.YOUTUBE);
		source.setName("Short Fallback Video");
		source.setUrl("https://www.youtube.com/watch?v=shortCap456");

		ParseResult result = parser.parseSource(source, "gemini-key", null, 1L);

		assertEquals(1, result.youtubeCoverage().videosWithText());
		assertEquals(1, result.youtubeCoverage().captionedVideos());
		assertEquals(0, result.youtubeCoverage().transcribedVideos());
		assertEquals(1, result.youtubeCoverage().warnings().size());
		assertTrue(result.youtubeCoverage().warnings().get(0).toLowerCase().contains("incomplete"));
		assertEquals(YoutubeSourceCoverage.ORIGIN_YOUTUBE_CAPTIONS, result.chunks().get(0).contentOrigin());
	}

	@Test
	void incompleteMultiSegmentTranscriptionIsTreatedAsFailureNotSuccess() throws IOException {
		Path mp3File = Files.createTempFile(tempDir, "multi-", ".mp3");
		Files.writeString(mp3File, "fake-mp3");
		Path wav1 = Files.createTempFile(tempDir, "seg1-", ".wav");
		Files.writeString(wav1, "fake-wav-1");
		Path wav2 = Files.createTempFile(tempDir, "seg2-", ".wav");
		Files.writeString(wav2, "fake-wav-2");

		VideoLinkExtractClient extractClient = mock(VideoLinkExtractClient.class);
		when(extractClient.isConfigured()).thenReturn(true);
		when(extractClient.extractAudio(anyString(), eq(3600), any()))
				.thenReturn(new ExtractedAudio("Long Lecture", 1200.0, mp3File));

		FfmpegAudioService ffmpeg = mock(FfmpegAudioService.class);
		when(ffmpeg.getMaxDurationSeconds()).thenReturn(3600);
		when(ffmpeg.transcodeForTranscription(eq(mp3File), any(Path.class), eq(3600))).thenReturn(List.of(wav1, wav2));

		GeminiAudioTranscribeClient transcribeClient = mock(GeminiAudioTranscribeClient.class);
		// Segment 1 succeeds, segment 2 returns empty string -> incomplete transcription!
		when(transcribeClient.transcribeWav(eq("gemini-key"), any(byte[].class), eq(1L), anyString()))
				.thenReturn("First segment spoken content with enough characters to look valid.")
				.thenReturn("");

		SourceParserService parser = new SourceParserService(
				null, null, null, null, null, transcribeClient, null, ffmpeg, null, extractClient, objectMapper) {
			@Override
			VideoMeta fetchSingleVideoMeta(HttpClient http, String videoId) {
				return new VideoMeta(videoId, "Long Lecture", "Desc", 1200.0);
			}

			@Override
			List<PassageChunk> fetchTimedCaptions(HttpClient http, String sourceLabel, VideoMeta video, int videoIdx) {
				return List.of();
			}
		};

		RelaySource source = new RelaySource();
		source.setKind(RelaySourceKind.YOUTUBE);
		source.setName("Long Lecture");
		source.setUrl("https://www.youtube.com/watch?v=multiSeg123");

		YoutubeIngestionException ex = assertThrows(
				YoutubeIngestionException.class,
				() -> parser.parseSource(source, "gemini-key", null, 1L));

		assertEquals(0, ex.getCoverage().videosWithText());
		assertEquals(0, ex.getCoverage().transcribedVideos());
		assertTrue(ex.getCoverage().missingVideos().get(0).reason().toLowerCase().contains("incomplete"));
	}

	@Test
	void durationLimitAndBotBlockCircuitBreakerProtectChannelRuns() {
		VideoLinkExtractClient extractClient = mock(VideoLinkExtractClient.class);
		when(extractClient.isConfigured()).thenReturn(true);
		when(extractClient.extractAudio(anyString(), eq(1800), any()))
				.thenThrow(new IllegalArgumentException("YouTube blocked automated audio download for this video."));

		FfmpegAudioService ffmpeg = mock(FfmpegAudioService.class);
		when(ffmpeg.getMaxDurationSeconds()).thenReturn(3600);

		String richCaptions = "caption ".repeat(550).trim();
		SourceParserService parser = new SourceParserService(
				null, null, null, null, null, null, null, ffmpeg, null, extractClient, objectMapper) {
			@Override
			List<VideoMeta> fetchChannelVideos(HttpClient http, String rawUrl) {
				return List.of(
						new VideoMeta("vid00000001", "Too Long", "", 2400.0), // > 30m -> skipped before sidecar
						new VideoMeta("vid00000002", "Blocked 1", "", 300.0), // bot block #1
						new VideoMeta("vid00000003", "Blocked 2", "", 300.0), // bot block #2 -> trips threshold=2
						new VideoMeta("vid00000004", "Blocked 3", "", 300.0), // skipped by circuit breaker
						new VideoMeta("vid00000005", "Captioned 5", "", 300.0) // captions still checked!
				);
			}

			@Override
			List<PassageChunk> fetchTimedCaptions(HttpClient http, String sourceLabel, VideoMeta video, int videoIdx) {
				if ("vid00000005".equals(video.videoId())) {
					return List.of(new PassageChunk(richCaptions, sourceLabel + ", video 5 at 0:00"));
				}
				return List.of();
			}
		};
		parser.setBotBlockAbortThreshold(2);

		RelaySource source = new RelaySource();
		source.setKind(RelaySourceKind.YOUTUBE);
		source.setName("@creator");
		source.setUrl("https://www.youtube.com/@creator");

		ParseResult result = parser.parseSource(source, "gemini-key", null, 1L);

		// Sidecar was only called twice (vid2 and vid3), NOT for vid1 (>30m), vid4 (circuit breaker), or vid5 (captioned)
		verify(extractClient, times(2)).extractAudio(anyString(), eq(1800), any());
		assertEquals(5, result.youtubeCoverage().videosChecked());
		assertEquals(1, result.youtubeCoverage().videosWithText());
		assertEquals(1, result.youtubeCoverage().captionedVideos());
		assertEquals(0, result.youtubeCoverage().transcribedVideos());
		assertEquals(4, result.youtubeCoverage().missingVideos().size());
		assertTrue(result.youtubeCoverage().missingVideos().get(0).reason().contains("30 minutes"));
	}

	@Test
	void cancellationStopsChannelProcessingEarly() {
		AtomicBoolean cancelled = new AtomicBoolean(false);
		VideoLinkExtractClient extractClient = mock(VideoLinkExtractClient.class);

		SourceParserService parser = new SourceParserService(
				null, null, null, null, null, null, null, null, null, extractClient, objectMapper) {
			@Override
			List<VideoMeta> fetchChannelVideos(HttpClient http, String rawUrl) {
				return List.of(
						new VideoMeta("vid00000001", "Ep 1", "", 300.0),
						new VideoMeta("vid00000002", "Ep 2", "", 300.0));
			}

			@Override
			List<PassageChunk> fetchTimedCaptions(HttpClient http, String sourceLabel, VideoMeta video, int videoIdx) {
				cancelled.set(true);
				return List.of(new PassageChunk("word ".repeat(550).trim(), sourceLabel + ", video 1 at 0:00"));
			}
		};

		RelaySource source = new RelaySource();
		source.setKind(RelaySourceKind.YOUTUBE);
		source.setName("@creator");
		source.setUrl("https://www.youtube.com/@creator");

		assertThrows(
				IngestionCancelledException.class,
				() -> parser.parseSource(source, "gemini-key", null, 1L, cancelled::get));
	}

	@Test
	void geminiProviderFailureRetainsShortCaptionsAndDoesNotAbortChannel() throws IOException {
		Path mp3Two = Files.createTempFile(tempDir, "ai-err-2-", ".mp3");
		Files.writeString(mp3Two, "fake-mp3-2");
		Path mp3Three = Files.createTempFile(tempDir, "ai-err-3-", ".mp3");
		Files.writeString(mp3Three, "fake-mp3-3");
		Path wavFile = Files.createTempFile(tempDir, "ai-err-seg-", ".wav");
		Files.writeString(wavFile, "fake-wav");

		VideoLinkExtractClient extractClient = mock(VideoLinkExtractClient.class);
		when(extractClient.isConfigured()).thenReturn(true);
		when(extractClient.extractAudio(eq("https://www.youtube.com/watch?v=vid00000002"), eq(1800), any()))
				.thenReturn(new ExtractedAudio("Short Captions Video", 300.0, mp3Two));
		when(extractClient.extractAudio(eq("https://www.youtube.com/watch?v=vid00000003"), eq(1800), any()))
				.thenReturn(new ExtractedAudio("No Captions Quota Video", 300.0, mp3Three));

		FfmpegAudioService ffmpeg = mock(FfmpegAudioService.class);
		when(ffmpeg.getMaxDurationSeconds()).thenReturn(3600);
		when(ffmpeg.transcodeForTranscription(any(Path.class), any(Path.class), eq(1800))).thenReturn(List.of(wavFile));

		GeminiAudioTranscribeClient transcribeClient = mock(GeminiAudioTranscribeClient.class);
		when(transcribeClient.transcribeWav(eq("gemini-key"), any(byte[].class), eq(1L), anyString()))
				.thenThrow(new AiProviderException("RATE_LIMIT", "Gemini rate limit exceeded."))
				.thenThrow(new AiProviderException("QUOTA", "Gemini quota exceeded."));

		String richCaptions = "teaching ".repeat(550).trim();
		String shortUsableCaptions = "Usable short captions that should be retained with a warning when Gemini fails.";

		SourceParserService parser = new SourceParserService(
				null, null, null, null, null, transcribeClient, null, ffmpeg, null, extractClient, objectMapper) {
			@Override
			List<VideoMeta> fetchChannelVideos(HttpClient http, String rawUrl) {
				return List.of(
						new VideoMeta("vid00000001", "Captioned 1", "", 300.0),
						new VideoMeta("vid00000002", "Short Captions Video", "", 300.0),
						new VideoMeta("vid00000003", "No Captions Quota Video", "", 300.0),
						new VideoMeta("vid00000004", "No Captions Skipped After Quota", "", 300.0),
						new VideoMeta("vid00000005", "Captioned 5", "", 300.0));
			}

			@Override
			List<PassageChunk> fetchTimedCaptions(HttpClient http, String sourceLabel, VideoMeta video, int videoIdx) {
				return switch (video.videoId()) {
					case "vid00000001", "vid00000005" -> List.of(new PassageChunk(richCaptions, sourceLabel + ", video " + videoIdx + " at 0:00"));
					case "vid00000002" -> List.of(new PassageChunk(shortUsableCaptions, sourceLabel + ", video 2 at 0:00"));
					default -> List.of();
				};
			}
		};

		RelaySource source = new RelaySource();
		source.setKind(RelaySourceKind.YOUTUBE);
		source.setName("@creator");
		source.setUrl("https://www.youtube.com/@creator");

		ParseResult result = parser.parseSource(source, "gemini-key", null, 1L);

		YoutubeSourceCoverage cov = result.youtubeCoverage();
		assertNotNull(cov);
		assertEquals(5, cov.videosChecked());
		assertEquals(3, cov.videosWithText());
		assertEquals(3, cov.captionedVideos());
		assertEquals(0, cov.transcribedVideos());
		assertEquals(1, cov.warnings().size());
		assertTrue(cov.warnings().get(0).contains("Gemini rate limit exceeded"));
		assertEquals(2, cov.missingVideos().size());
		assertEquals("No Captions Quota Video", cov.missingVideos().get(0).title());
		assertEquals("No Captions Skipped After Quota", cov.missingVideos().get(1).title());
		// Video 4 skipped sidecar because QUOTA aborted further transcription calls on this channel
		verify(extractClient, times(2)).extractAudio(anyString(), eq(1800), any());
	}

	@Test
	@SuppressWarnings("unchecked")
	void inFlightSidecarDownloadCancelsPromptlyWhenCancelledCheckTrips() {
		HttpClient mockHttp = mock(HttpClient.class);
		CompletableFuture<HttpResponse<InputStream>> hangingFuture = new CompletableFuture<>();
		when(mockHttp.sendAsync(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
				.thenReturn(hangingFuture);

		VideoLinkExtractClient client = new VideoLinkExtractClient(
				objectMapper, "http://localhost:8081", "secret", 600, mockHttp);

		AtomicBoolean cancelled = new AtomicBoolean(false);
		Thread canceller = new Thread(() -> {
			try {
				Thread.sleep(100);
			}
			catch (InterruptedException ignored) {
				Thread.currentThread().interrupt();
			}
			cancelled.set(true);
		});
		canceller.start();

		long startNanos = System.nanoTime();
		assertThrows(
				IngestionCancelledException.class,
				() -> client.extractAudio("https://www.youtube.com/watch?v=dQw4w9WgXcQ", cancelled::get));
		long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;

		assertTrue(hangingFuture.isCancelled(), "In-flight HTTP future should be cancelled");
		assertTrue(elapsedMs < 3000, "Cancellation should stop in-flight download promptly, took " + elapsedMs + "ms");
	}

	@Test
	@SuppressWarnings("unchecked")
	void stalledSidecarBodyReadCancelsPromptlyWhenCancelledCheckTrips() {
		CountDownLatch closedLatch = new CountDownLatch(1);
		AtomicBoolean streamClosed = new AtomicBoolean(false);
		InputStream stallingStream = new InputStream() {
			@Override
			public int read() throws IOException {
				try {
					closedLatch.await();
				}
				catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
				}
				throw new IOException("Stream closed");
			}

			@Override
			public int read(byte[] b, int off, int len) throws IOException {
				return read();
			}

			@Override
			public void close() {
				streamClosed.set(true);
				closedLatch.countDown();
			}
		};

		HttpResponse<InputStream> mockResp = mock(HttpResponse.class);
		when(mockResp.statusCode()).thenReturn(200);
		when(mockResp.body()).thenReturn(stallingStream);
		when(mockResp.headers()).thenReturn(HttpHeaders.of(Map.of(), (k, v) -> true));

		HttpClient mockHttp = mock(HttpClient.class);
		when(mockHttp.sendAsync(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
				.thenReturn(CompletableFuture.completedFuture(mockResp));

		VideoLinkExtractClient client = new VideoLinkExtractClient(
				objectMapper, "http://localhost:8081", "secret", 600, mockHttp);

		AtomicBoolean cancelled = new AtomicBoolean(false);
		Thread canceller = new Thread(() -> {
			try {
				Thread.sleep(100);
			}
			catch (InterruptedException ignored) {
				Thread.currentThread().interrupt();
			}
			cancelled.set(true);
		});
		canceller.start();

		long startNanos = System.nanoTime();
		assertThrows(
				IngestionCancelledException.class,
				() -> client.extractAudio("https://www.youtube.com/watch?v=dQw4w9WgXcQ", cancelled::get));
		long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;

		assertTrue(streamClosed.get(), "Stalled response stream should be closed on cancellation");
		assertFalse(Thread.currentThread().isInterrupted(), "Caller thread interrupt status should be cleared");
		assertTrue(elapsedMs < 3000, "Cancellation should stop stalled body read promptly, took " + elapsedMs + "ms");
	}

	@Test
	@SuppressWarnings("unchecked")
	void stalledSidecarErrorBodyReadCancelsPromptlyWhenCancelledCheckTrips() {
		CountDownLatch closedLatch = new CountDownLatch(1);
		AtomicBoolean streamClosed = new AtomicBoolean(false);
		InputStream stallingErrorStream = new InputStream() {
			@Override
			public int read() throws IOException {
				try {
					closedLatch.await();
				}
				catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
				}
				throw new IOException("Error stream closed");
			}

			@Override
			public int read(byte[] b, int off, int len) throws IOException {
				return read();
			}

			@Override
			public void close() {
				streamClosed.set(true);
				closedLatch.countDown();
			}
		};

		HttpResponse<InputStream> mockResp = mock(HttpResponse.class);
		when(mockResp.statusCode()).thenReturn(502);
		when(mockResp.body()).thenReturn(stallingErrorStream);
		when(mockResp.headers()).thenReturn(HttpHeaders.of(Map.of(), (k, v) -> true));

		HttpClient mockHttp = mock(HttpClient.class);
		when(mockHttp.sendAsync(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
				.thenReturn(CompletableFuture.completedFuture(mockResp));

		VideoLinkExtractClient client = new VideoLinkExtractClient(
				objectMapper, "http://localhost:8081", "secret", 600, mockHttp);

		AtomicBoolean cancelled = new AtomicBoolean(false);
		Thread canceller = new Thread(() -> {
			try {
				Thread.sleep(100);
			}
			catch (InterruptedException ignored) {
				Thread.currentThread().interrupt();
			}
			cancelled.set(true);
		});
		canceller.start();

		long startNanos = System.nanoTime();
		assertThrows(
				IngestionCancelledException.class,
				() -> client.extractAudio("https://www.youtube.com/watch?v=dQw4w9WgXcQ", cancelled::get));
		long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;

		assertTrue(streamClosed.get(), "Stalled error response stream should be closed on cancellation");
		assertFalse(Thread.currentThread().isInterrupted(), "Caller thread interrupt status should be cleared");
		assertTrue(elapsedMs < 3000, "Cancellation should stop stalled error body read promptly, took " + elapsedMs + "ms");
	}

	@Test
	@SuppressWarnings("unchecked")
	void completedResponseDoesNotInterruptInFlightCancellationCheck() throws Exception {
		CountDownLatch checkStarted = new CountDownLatch(1);
		CountDownLatch releaseCheck = new CountDownLatch(1);
		CountDownLatch checkFinished = new CountDownLatch(1);
		AtomicBoolean checkInterrupted = new AtomicBoolean(false);
		InputStream body = new InputStream() {
			@Override
			public int read() throws IOException {
				try {
					if (!checkStarted.await(3, TimeUnit.SECONDS)) {
						throw new IOException("Cancellation check did not start");
					}
					return -1;
				}
				catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
					throw new IOException(ex);
				}
			}
		};
		HttpResponse<InputStream> response = mock(HttpResponse.class);
		when(response.statusCode()).thenReturn(502);
		when(response.body()).thenReturn(body);
		HttpClient http = mock(HttpClient.class);
		when(http.sendAsync(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
				.thenReturn(CompletableFuture.completedFuture(response));
		VideoLinkExtractClient client = new VideoLinkExtractClient(
				objectMapper, "http://localhost:8081", "secret", 600, http);

		try {
			assertThrows(IllegalArgumentException.class, () -> client.extractAudio(
					"https://www.youtube.com/watch?v=dQw4w9WgXcQ", () -> {
						if (!Thread.currentThread().isVirtual()) {
							return false;
						}
						checkStarted.countDown();
						try {
							releaseCheck.await();
						}
						catch (InterruptedException ex) {
							checkInterrupted.set(true);
						}
						finally {
							checkFinished.countDown();
						}
						return true;
					}));
		}
		finally {
			releaseCheck.countDown();
		}
		assertTrue(checkFinished.await(3, TimeUnit.SECONDS));
		assertFalse(checkInterrupted.get(), "A completed response must not interrupt a database cancellation check");
		assertFalse(Thread.currentThread().isInterrupted(), "A late cancellation check must not interrupt the caller");
	}

	@Test
	void mapperPersistsMultipleYoutubeSourcesAndDoesNotInventCountsForLegacyRecords() throws Exception {
		AiPricingService pricingService = mock(AiPricingService.class);
		when(pricingService.isPricingAvailable()).thenReturn(true);
		when(pricingService.estimateRemainingUsd(any(), any(Integer.class), any(Integer.class), any(Integer.class)))
				.thenReturn(java.util.Optional.empty());
		RelayProductMapper mapper = new RelayProductMapper(objectMapper, pricingService);

		RelayProduct product = new RelayProduct();
		product.setId(42L);
		product.setName("Creator Guide");

		RelaySource coveredChannel = new RelaySource();
		coveredChannel.setId(1L);
		coveredChannel.setKind(RelaySourceKind.YOUTUBE);
		coveredChannel.setName("@channelA");
		coveredChannel.setStatus(RelaySourceStatus.READY);
		coveredChannel.setYoutubeCoverageJson(objectMapper.writeValueAsString(new YoutubeSourceCoverage(
				true, 30, 20, 15, 5, List.of(), List.of())));

		RelaySource legacyChannel = new RelaySource();
		legacyChannel.setId(2L);
		legacyChannel.setKind(RelaySourceKind.YOUTUBE);
		legacyChannel.setName("@legacyChannel");
		legacyChannel.setStatus(RelaySourceStatus.READY);
		legacyChannel.setYoutubeCoverageJson(null); // legacy record!

		RelaySourceProfile legacyProfile = new RelaySourceProfile();
		legacyProfile.setVideosCount(30);
		legacyProfile.setDocsCount(0);
		legacyProfile.setPostsCount(0);
		legacyProfile.setPassagesCount(37);
		// Legacy profile has NULL coverage breakdown columns

		RelayProductResponse dto = mapper.toDto(product, List.of(coveredChannel, legacyChannel), legacyProfile, List.of());

		assertEquals(2, dto.sources().size());
		assertNotNull(dto.sources().get(0).youtubeCoverage());
		assertEquals(20, dto.sources().get(0).youtubeCoverage().videosWithText());
		assertEquals(30, dto.sources().get(0).youtubeCoverage().videosChecked());
		assertEquals(15, dto.sources().get(0).youtubeCoverage().captionedVideos());
		assertEquals(5, dto.sources().get(0).youtubeCoverage().transcribedVideos());

		// Legacy source and legacy profile must NOT have invented counts
		assertNull(dto.sources().get(1).youtubeCoverage());
		assertEquals(30, dto.profile().read().videos());
		assertNull(dto.profile().read().videosChecked());
		assertNull(dto.profile().read().videosCaptioned());
		assertNull(dto.profile().read().videosTranscribed());
	}

	@Test
	void summaryAndPartialNoticesFormatCoverageAccurately() {
		String summary = SourceIngestionWorker.buildSummaryReadyMessage(20, 30, 15, 5, 0, 0, 142, true);
		assertTrue(summary.contains("Videos with text: 20 / 30"));
		assertTrue(summary.contains("YouTube captions: 15 · Audio transcribed: 5"));
		assertTrue(summary.contains("142 passages"));

		YoutubeSourceCoverage cov = new YoutubeSourceCoverage(
				true,
				30,
				20,
				15,
				5,
				List.of(new YoutubeSourceCoverage.MissingVideo("v1", "Missing Talk", "Captions unavailable; YouTube blocked download.")),
				List.of("Kept short YouTube captions (120 words) for \"Short Ep\". Captions may be incomplete."));
		String notice = SourceIngestionWorker.buildYoutubePartialNotice("@creator", cov);
		assertTrue(notice.contains("Videos with text: 20 / 30"));
		assertTrue(notice.contains("Missing Talk"));
		assertTrue(notice.toLowerCase().contains("upload"));
		assertTrue(notice.contains("short YouTube captions"));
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
		VideoLinkExtractClient unconfigured = new VideoLinkExtractClient(objectMapper, "", "", 600, null);
		assertFalse(unconfigured.isConfigured());

		VideoLinkExtractClient partial = new VideoLinkExtractClient(objectMapper, "http://localhost:8081", "", 600, null);
		assertFalse(partial.isConfigured());

		VideoLinkExtractClient configured = new VideoLinkExtractClient(objectMapper, "http://localhost:8081", "secret", 600, null);
		assertTrue(configured.isConfigured());
	}

	@Test
	void isoDurationParsesMinutesAndSeconds() {
		assertEquals(1450.0, SourceParserService.parseIso8601DurationSeconds("PT24M10S"));
		assertEquals(3661.0, SourceParserService.parseIso8601DurationSeconds("PT1H1M1S"));
	}

	@Test
	void singleVideoPermits3600sAndRejects3601sWhileSame45MinVideoSucceedsSingleAndSkipsInChannel() throws IOException {
		Path mp3At3600 = Files.createTempFile(tempDir, "single-3600-", ".mp3");
		Files.writeString(mp3At3600, "fake-mp3");
		Path mp3At2700 = Files.createTempFile(tempDir, "single-2700-", ".mp3");
		Files.writeString(mp3At2700, "fake-mp3");
		Path wavFile = Files.createTempFile(tempDir, "wav-", ".wav");
		Files.writeString(wavFile, "fake-wav");

		VideoLinkExtractClient extractClient = mock(VideoLinkExtractClient.class);
		when(extractClient.isConfigured()).thenReturn(true);
		when(extractClient.extractAudio(eq("https://www.youtube.com/watch?v=vid36000001"), eq(3600), any()))
				.thenReturn(new ExtractedAudio("Exact 60 Min", 3600.0, mp3At3600));
		when(extractClient.extractAudio(eq("https://www.youtube.com/watch?v=vid27000001"), eq(3600), any()))
				.thenReturn(new ExtractedAudio("45 Min Deep Dive", 2700.0, mp3At2700));

		FfmpegAudioService ffmpeg = mock(FfmpegAudioService.class);
		when(ffmpeg.getMaxDurationSeconds()).thenReturn(3600);
		when(ffmpeg.transcodeForTranscription(any(Path.class), any(Path.class), eq(3600))).thenReturn(List.of(wavFile));

		GeminiAudioTranscribeClient transcribeClient = mock(GeminiAudioTranscribeClient.class);
		when(transcribeClient.transcribeWav(eq("gemini-key"), any(byte[].class), eq(1L), anyString()))
				.thenReturn("Detailed spoken teaching content covering the full workshop from start to finish.");

		SourceParserService parser = new SourceParserService(
				null, null, null, null, null, transcribeClient, null, ffmpeg, null, extractClient, objectMapper) {
			@Override
			VideoMeta fetchSingleVideoMeta(HttpClient http, String videoId) {
				return switch (videoId) {
					case "vid36000001" -> new VideoMeta(videoId, "Exact 60 Min", "", 3600.0);
					case "vid36010001" -> new VideoMeta(videoId, "Over 60 Min", "", 3601.0);
					case "vid27000001" -> new VideoMeta(videoId, "45 Min Deep Dive", "", 2700.0);
					default -> new VideoMeta(videoId, "Other", "", 600.0);
				};
			}

			@Override
			List<VideoMeta> fetchChannelVideos(HttpClient http, String rawUrl) {
				return List.of(
						new VideoMeta("vid27000001", "45 Min Deep Dive", "", 2700.0), // > 1800s channel cap
						new VideoMeta("vid18010001", "30m01s Episode", "", 1801.0), // > 1800s channel cap
						new VideoMeta("vid54000001", "90 Min Captioned", "", 5400.0) // captions eligible regardless of length
				);
			}

			@Override
			List<PassageChunk> fetchTimedCaptions(HttpClient http, String sourceLabel, VideoMeta video, int videoIdx) {
				if ("vid54000001".equals(video.videoId())) {
					return List.of(new PassageChunk("teach ".repeat(550).trim(), sourceLabel + ", video " + videoIdx + " at 0:00"));
				}
				return List.of();
			}
		};

		// 1) Exactly 3600s single video -> permitted & transcribed
		RelaySource exact60 = new RelaySource();
		exact60.setKind(RelaySourceKind.YOUTUBE);
		exact60.setName("Exact 60 Min");
		exact60.setUrl("https://www.youtube.com/watch?v=vid36000001");
		ParseResult res3600 = parser.parseSource(exact60, "gemini-key", null, 1L);
		assertEquals(1, res3600.youtubeCoverage().transcribedVideos());

		// 2) 3601s single video -> rejected before sidecar
		RelaySource over60 = new RelaySource();
		over60.setKind(RelaySourceKind.YOUTUBE);
		over60.setName("Over 60 Min");
		over60.setUrl("https://www.youtube.com/watch?v=vid36010001");
		YoutubeIngestionException ex3601 = assertThrows(
				YoutubeIngestionException.class,
				() -> parser.parseSource(over60, "gemini-key", null, 1L));
		assertTrue(ex3601.getMessage().contains("60 minutes"));
		verify(extractClient, never()).extractAudio(eq("https://www.youtube.com/watch?v=vid36010001"), any(), any());

		// 3) 45-min (2700s) video as single link -> succeeds
		RelaySource single45 = new RelaySource();
		single45.setKind(RelaySourceKind.YOUTUBE);
		single45.setName("45 Min Deep Dive");
		single45.setUrl("https://www.youtube.com/watch?v=vid27000001");
		ParseResult res45 = parser.parseSource(single45, "gemini-key", null, 1L);
		assertEquals(1, res45.youtubeCoverage().transcribedVideos());

		// 4) Same 45-min video & 1801s video in a channel -> skipped (> 30m channel cap), while 90-min captioned video succeeds!
		RelaySource channel = new RelaySource();
		channel.setKind(RelaySourceKind.YOUTUBE);
		channel.setName("@creator");
		channel.setUrl("https://www.youtube.com/@creator");
		ParseResult chRes = parser.parseSource(channel, "gemini-key", null, 1L);
		assertEquals(3, chRes.youtubeCoverage().videosChecked());
		assertEquals(1, chRes.youtubeCoverage().videosWithText());
		assertEquals(1, chRes.youtubeCoverage().captionedVideos());
		assertEquals(0, chRes.youtubeCoverage().transcribedVideos());
		assertEquals(2, chRes.youtubeCoverage().missingVideos().size());
		assertTrue(chRes.youtubeCoverage().missingVideos().get(0).reason().contains("30 minutes"));
		verify(extractClient, never()).extractAudio(anyString(), eq(1800), any());
	}

	@Test
	void channelPermitsExact1800sVideoAndPreservesShortCaptionsOnOverLimitVideo() throws IOException {
		Path mp3At1800 = Files.createTempFile(tempDir, "ch-1800-", ".mp3");
		Files.writeString(mp3At1800, "fake-mp3");
		Path wavFile = Files.createTempFile(tempDir, "ch-wav-", ".wav");
		Files.writeString(wavFile, "fake-wav");

		VideoLinkExtractClient extractClient = mock(VideoLinkExtractClient.class);
		when(extractClient.isConfigured()).thenReturn(true);
		when(extractClient.extractAudio(eq("https://www.youtube.com/watch?v=vid18000001"), eq(1800), any()))
				.thenReturn(new ExtractedAudio("Exact 30 Min", 1800.0, mp3At1800));

		FfmpegAudioService ffmpeg = mock(FfmpegAudioService.class);
		when(ffmpeg.getMaxDurationSeconds()).thenReturn(3600);
		when(ffmpeg.transcodeForTranscription(eq(mp3At1800), any(Path.class), eq(1800))).thenReturn(List.of(wavFile));

		GeminiAudioTranscribeClient transcribeClient = mock(GeminiAudioTranscribeClient.class);
		when(transcribeClient.transcribeWav(eq("gemini-key"), any(byte[].class), eq(1L), anyString()))
				.thenReturn("Full transcript from the thirty minute channel episode with actionable steps.");

		String shortUsableCaptions = "Short usable captions for the 45-minute channel video that exceed forty characters.";
		SourceParserService parser = new SourceParserService(
				null, null, null, null, null, transcribeClient, null, ffmpeg, null, extractClient, objectMapper) {
			@Override
			List<VideoMeta> fetchChannelVideos(HttpClient http, String rawUrl) {
				return List.of(
						new VideoMeta("vid18000001", "Exact 30 Min", "", 1800.0),
						new VideoMeta("vid27000002", "45 Min Short Caps", "", 2700.0));
			}

			@Override
			List<PassageChunk> fetchTimedCaptions(HttpClient http, String sourceLabel, VideoMeta video, int videoIdx) {
				if ("vid27000002".equals(video.videoId())) {
					return List.of(new PassageChunk(shortUsableCaptions, sourceLabel + ", video 2 at 0:00"));
				}
				return List.of();
			}
		};

		RelaySource channel = new RelaySource();
		channel.setKind(RelaySourceKind.YOUTUBE);
		channel.setName("@creator");
		channel.setUrl("https://www.youtube.com/@creator");

		ParseResult result = parser.parseSource(channel, "gemini-key", null, 1L);

		assertEquals(2, result.youtubeCoverage().videosChecked());
		assertEquals(2, result.youtubeCoverage().videosWithText());
		assertEquals(1, result.youtubeCoverage().transcribedVideos());
		assertEquals(1, result.youtubeCoverage().captionedVideos());
		assertEquals(1, result.youtubeCoverage().warnings().size());
		assertTrue(result.youtubeCoverage().warnings().get(0).contains("30 minutes"));
	}

	@Test
	void unknownInitialDurationEnforcedAfterProbeAndStillUnknownFailsBeforeTranscription() throws IOException {
		Path mp3Under = Files.createTempFile(tempDir, "unk-under-", ".mp3");
		Files.writeString(mp3Under, "fake-mp3");
		Path mp3Over = Files.createTempFile(tempDir, "unk-over-", ".mp3");
		Files.writeString(mp3Over, "fake-mp3");
		Path mp3Unverifiable = Files.createTempFile(tempDir, "unk-none-", ".mp3");
		Files.writeString(mp3Unverifiable, "fake-mp3");
		Path wavFile = Files.createTempFile(tempDir, "unk-wav-", ".wav");
		Files.writeString(wavFile, "fake-wav");

		VideoLinkExtractClient extractClient = mock(VideoLinkExtractClient.class);
		when(extractClient.isConfigured()).thenReturn(true);
		when(extractClient.extractAudio(eq("https://www.youtube.com/watch?v=unkUnder001"), eq(1800), any()))
				.thenReturn(new ExtractedAudio("Probed Under", 0.0, mp3Under));
		when(extractClient.extractAudio(eq("https://www.youtube.com/watch?v=unkOver0002"), eq(1800), any()))
				.thenReturn(new ExtractedAudio("Probed Over", 0.0, mp3Over));
		when(extractClient.extractAudio(eq("https://www.youtube.com/watch?v=unkNone0003"), eq(1800), any()))
				.thenReturn(new ExtractedAudio("Unverifiable", 0.0, mp3Unverifiable));

		FfmpegAudioService ffmpeg = mock(FfmpegAudioService.class);
		when(ffmpeg.getMaxDurationSeconds()).thenReturn(3600);
		when(ffmpeg.probeDurationSeconds(mp3Under)).thenReturn(900.0);
		when(ffmpeg.probeDurationSeconds(mp3Over)).thenReturn(1900.0);
		when(ffmpeg.probeDurationSeconds(mp3Unverifiable)).thenReturn(0.0);
		when(ffmpeg.transcodeForTranscription(eq(mp3Under), any(Path.class), eq(1800))).thenReturn(List.of(wavFile));

		GeminiAudioTranscribeClient transcribeClient = mock(GeminiAudioTranscribeClient.class);
		when(transcribeClient.transcribeWav(eq("gemini-key"), any(byte[].class), eq(1L), anyString()))
				.thenReturn("Probed under limit video transcript with clear explanation and examples.");

		SourceParserService parser = new SourceParserService(
				null, null, null, null, null, transcribeClient, null, ffmpeg, null, extractClient, objectMapper) {
			@Override
			List<VideoMeta> fetchChannelVideos(HttpClient http, String rawUrl) {
				return List.of(
						new VideoMeta("unkUnder001", "Probed Under", "", null),
						new VideoMeta("unkOver0002", "Probed Over", "", null),
						new VideoMeta("unkNone0003", "Unverifiable", "", null));
			}

			@Override
			List<PassageChunk> fetchTimedCaptions(HttpClient http, String sourceLabel, VideoMeta video, int videoIdx) {
				return List.of();
			}
		};

		RelaySource channel = new RelaySource();
		channel.setKind(RelaySourceKind.YOUTUBE);
		channel.setName("@creator");
		channel.setUrl("https://www.youtube.com/@creator");

		ParseResult result = parser.parseSource(channel, "gemini-key", null, 1L);

		// Only unkUnder001 was transcribed; unkOver0002 (>1800s) and unkNone0003 (unverifiable) never called Gemini!
		verify(transcribeClient, times(1)).transcribeWav(eq("gemini-key"), any(byte[].class), eq(1L), anyString());
		assertEquals(3, result.youtubeCoverage().videosChecked());
		assertEquals(1, result.youtubeCoverage().videosWithText());
		assertEquals(1, result.youtubeCoverage().transcribedVideos());
		assertEquals(2, result.youtubeCoverage().missingVideos().size());
		assertTrue(result.youtubeCoverage().missingVideos().get(0).reason().contains("30 minutes"));
		assertTrue(result.youtubeCoverage().missingVideos().get(1).reason().toLowerCase().contains("verify audio duration"));
		assertFalse(Files.exists(mp3Under));
		assertFalse(Files.exists(mp3Over));
		assertFalse(Files.exists(mp3Unverifiable));
	}

	@Test
	void ffmpegServiceEnforcesOneHourHardCapStricterConfigAndUnknownDuration() {
		FfmpegAudioService service = new FfmpegAudioService();
		assertEquals(3600, service.getMaxDurationSeconds());
		assertEquals(3600, service.resolveEffectiveMaxDurationSeconds(null));
		assertEquals(1800, service.resolveEffectiveMaxDurationSeconds(1800));
		assertEquals(3600, service.resolveEffectiveMaxDurationSeconds(3600));

		// Cannot raise past 3600s via config or per-request override
		service.setMaxDurationSeconds(7200);
		assertEquals(3600, service.getMaxDurationSeconds());
		assertThrows(IllegalArgumentException.class, () -> service.resolveEffectiveMaxDurationSeconds(3601));
		assertThrows(IllegalArgumentException.class, () -> service.resolveEffectiveMaxDurationSeconds(0));

		// Stricter deployment config remains effective
		service.setMaxDurationSeconds(2400);
		assertEquals(2400, service.getMaxDurationSeconds());
		assertEquals(2400, service.resolveEffectiveMaxDurationSeconds(3600));
		assertEquals(1800, service.resolveEffectiveMaxDurationSeconds(1800));
	}
}
