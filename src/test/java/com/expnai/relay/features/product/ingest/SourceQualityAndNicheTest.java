package com.expnai.relay.features.product.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.expnai.relay.domain.entity.RelayPassage;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelaySource;
import com.expnai.relay.domain.enums.RelaySourceKind;
import com.expnai.relay.features.ai.ContentTeachabilityClassifier;
import com.expnai.relay.features.ai.ContentTeachabilityClassifier.ClassificationResult;
import com.expnai.relay.features.product.ingest.SourceQualityService.QualityCheckResult;
import com.expnai.relay.features.product.storage.FileStorageService;

class SourceQualityAndNicheTest {

	@TempDir
	Path tempDir;

	@Test
	void eightShortPassagesWithoutMediaIsThinAndSkipsClassifier() {
		ContentTeachabilityClassifier classifier = mock(ContentTeachabilityClassifier.class);
		FfmpegAudioService ffmpeg = mock(FfmpegAudioService.class);
		FileStorageService storage = mock(FileStorageService.class);
		SourceQualityService service = new SourceQualityService(classifier, ffmpeg, storage);

		List<RelayPassage> passages = makePassages(8, 25);
		QualityCheckResult result = service.evaluate("key", new RelayProduct(), List.of(), passages);

		assertTrue(result.thin());
		assertFalse(result.nonTeachable());
		assertTrue(result.failsGate());
		assertNotNull(result.warningMessage());
		assertFalse(result.warningMessage().startsWith(SourceQualityService.NON_TEACHABLE_WARNING_PREFIX));
		assertTrue(result.warningMessage().contains("minutes of audio/video"));
		assertTrue(result.warningMessage().contains("more words of text"));
		verify(classifier, never()).classify(any(), any(), any(), any());
	}

	@Test
	void eightPassagesWith24MinutesMediaIsNotThin() throws IOException {
		Path mediaFile = Files.createTempFile(tempDir, "podcast-", ".mp3");
		ContentTeachabilityClassifier classifier = mock(ContentTeachabilityClassifier.class);
		when(classifier.classify(any(), any(), any(), any()))
				.thenReturn(new ClassificationResult(true, "content", "Podcast", 0.9, false));
		FfmpegAudioService ffmpeg = mock(FfmpegAudioService.class);
		when(ffmpeg.probeDurationSeconds(mediaFile)).thenReturn(24.0 * 60.0);
		FileStorageService storage = mock(FileStorageService.class);
		when(storage.resolvePath("uploads/podcast.mp3")).thenReturn(mediaFile);

		RelaySource source = new RelaySource();
		source.setKind(RelaySourceKind.FILE);
		source.setName("podcast.mp3");
		source.setStorageKey("uploads/podcast.mp3");

		SourceQualityService service = new SourceQualityService(classifier, ffmpeg, storage);
		QualityCheckResult result = service.evaluate("key", new RelayProduct(), List.of(source), makePassages(8, 120));

		assertFalse(result.thin());
		assertFalse(result.failsGate());
	}

	@Test
	void fifteenPassagesWith33MinutesMediaIsNotThin() throws IOException {
		Path mediaFile = Files.createTempFile(tempDir, "lesson-", ".mp4");
		ContentTeachabilityClassifier classifier = mock(ContentTeachabilityClassifier.class);
		when(classifier.classify(any(), any(), any(), any()))
				.thenReturn(new ClassificationResult(true, "content", "Lesson", 0.9, false));
		FfmpegAudioService ffmpeg = mock(FfmpegAudioService.class);
		when(ffmpeg.probeDurationSeconds(mediaFile)).thenReturn(33.0 * 60.0);
		FileStorageService storage = mock(FileStorageService.class);
		when(storage.resolvePath("uploads/lesson.mp4")).thenReturn(mediaFile);

		RelaySource source = new RelaySource();
		source.setKind(RelaySourceKind.FILE);
		source.setName("lesson.mp4");
		source.setStorageKey("uploads/lesson.mp4");

		SourceQualityService service = new SourceQualityService(classifier, ffmpeg, storage);
		QualityCheckResult result = service.evaluate("key", new RelayProduct(), List.of(source), makePassages(15, 100));

		assertFalse(result.thin());
		assertFalse(result.failsGate());
	}

	@Test
	void youtubeSourceWith24MinutesDurationAndFewPassagesIsNotThin() {
		ContentTeachabilityClassifier classifier = mock(ContentTeachabilityClassifier.class);
		when(classifier.classify(any(), any(), any(), any()))
				.thenReturn(new ClassificationResult(true, "content", "YouTube talk", 0.9, false));

		RelaySource ytSource = new RelaySource();
		ytSource.setKind(RelaySourceKind.YOUTUBE);
		ytSource.setName("Deep Dive Talk");
		ytSource.setUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ");
		ytSource.setDurationSeconds(24.0 * 60.0);

		SourceQualityService service = new SourceQualityService(
				classifier, mock(FfmpegAudioService.class), mock(FileStorageService.class));
		QualityCheckResult result = service.evaluate(
				"key", new RelayProduct(), List.of(ytSource), makePassages(6, 120));

		assertFalse(result.thin());
		assertFalse(result.failsGate());
	}

	@Test
	void threeThousandWordsWithoutMediaIsNotThin() {
		ContentTeachabilityClassifier classifier = mock(ContentTeachabilityClassifier.class);
		when(classifier.classify(any(), any(), any(), any()))
				.thenReturn(new ClassificationResult(true, "content", "Beginner English stories", 0.9, false));
		SourceQualityService service = new SourceQualityService(classifier, mock(FfmpegAudioService.class), mock(FileStorageService.class));

		QualityCheckResult result = service.evaluate("key", new RelayProduct(), List.of(), makePassages(10, 300));

		assertFalse(result.thin());
		assertFalse(result.failsGate());
		assertFalse(result.nonTeachable());
	}

	@Test
	void adminRecordProducesNonContentPrefixWhenNotThin() {
		ContentTeachabilityClassifier classifier = mock(ContentTeachabilityClassifier.class);
		when(classifier.classify(any(), any(), any(), any()))
				.thenReturn(new ClassificationResult(false, "transactional", "Invoice", 0.95, true));
		SourceQualityService service = new SourceQualityService(classifier, mock(FfmpegAudioService.class), mock(FileStorageService.class));

		QualityCheckResult result = service.evaluate("key", new RelayProduct(), List.of(), makePassages(15, 220));

		assertFalse(result.thin());
		assertTrue(result.nonTeachable());
		assertTrue(result.warningMessage().startsWith(SourceQualityService.NON_TEACHABLE_WARNING_PREFIX));
	}

	@Test
	void instagramOnlyFailsGateEvenWithHighWordCount() {
		ContentTeachabilityClassifier classifier = mock(ContentTeachabilityClassifier.class);
		when(classifier.classify(any(), any(), any(), any()))
				.thenReturn(new ClassificationResult(true, "content", "Instagram posts", 0.9, false));

		RelaySource igSource = new RelaySource();
		igSource.setKind(RelaySourceKind.INSTAGRAM);
		igSource.setName("@creator");

		SourceQualityService service = new SourceQualityService(
				classifier, mock(FfmpegAudioService.class), mock(FileStorageService.class));
		QualityCheckResult result = service.evaluate(
				"key", new RelayProduct(), List.of(igSource), makePassages(15, 250));

		assertFalse(result.thin());
		assertFalse(result.nonTeachable());
		assertTrue(result.instagramOnly());
		assertTrue(result.failsGate());
		assertTrue(result.warningMessage().contains("Instagram profile alone"));
	}

	@Test
	void mixedInstagramAndDocumentDoesNotTriggerInstagramOnlyGate() {
		ContentTeachabilityClassifier classifier = mock(ContentTeachabilityClassifier.class);
		when(classifier.classify(any(), any(), any(), any()))
				.thenReturn(new ClassificationResult(true, "content", "Coaching guide", 0.9, false));

		RelaySource igSource = new RelaySource();
		igSource.setKind(RelaySourceKind.INSTAGRAM);
		igSource.setName("@creator");
		RelaySource docSource = new RelaySource();
		docSource.setKind(RelaySourceKind.FILE);
		docSource.setName("playbook.pdf");

		SourceQualityService service = new SourceQualityService(
				classifier, mock(FfmpegAudioService.class), mock(FileStorageService.class));
		QualityCheckResult result = service.evaluate(
				"key", new RelayProduct(), List.of(igSource, docSource), makePassages(15, 250));

		assertFalse(result.instagramOnly());
		assertFalse(result.thin());
		assertFalse(result.failsGate());
	}

	@Test
	void retainAdvisoryOnContinueKeepsGapAdvisoryInsteadOfThinChip() {
		String advisory = "Your Instagram posts establish a clear voice and audience, but lack a step-by-step method. Add a teaching PDF or 20+ minute talk.";
		assertEquals(advisory, SourceQualityService.retainAdvisoryOnContinue(advisory, "Built from thin sources (~600 words)"));
		assertEquals("Built from thin sources (~600 words)",
				SourceQualityService.retainAdvisoryOnContinue("", "Built from thin sources (~600 words)"));
	}

	@Test
	void sanitizeNicheBlanksAdminDocLabelsAndPreservesRealNiche() {
		SourceIngestionWorker worker = new SourceIngestionWorker(
				null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);

		RelaySource storyFile = new RelaySource();
		storyFile.setName("English Beginner Stories.pdf");

		assertEquals("", worker.sanitizeNiche("Invoice", List.of(storyFile)));
		assertEquals("", worker.sanitizeNiche("CV", List.of(storyFile)));
		assertEquals("", worker.sanitizeNiche("Resume", List.of(storyFile)));
		assertEquals("Beginner English graded reading", worker.sanitizeNiche("Beginner English graded reading", List.of(storyFile)));
		// Filename match blanks display niche, but worker no longer lets blank niche force viable=false
		assertEquals("", worker.sanitizeNiche("English Beginner Stories", List.of(storyFile)));
	}

	private List<RelayPassage> makePassages(int count, int wordsPerPassage) {
		String body = "word ".repeat(Math.max(1, wordsPerPassage)).trim();
		List<RelayPassage> list = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			RelayPassage p = new RelayPassage();
			p.setText(body);
			list.add(p);
		}
		return list;
	}
}

