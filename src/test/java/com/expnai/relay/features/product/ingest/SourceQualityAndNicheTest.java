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
import com.expnai.relay.domain.entity.RelaySourceProfile;
import com.expnai.relay.domain.enums.RelaySourceKind;
import com.expnai.relay.domain.enums.RelaySourceStatus;
import com.expnai.relay.features.ai.AiPricingService;
import com.expnai.relay.features.ai.ContentTeachabilityClassifier;
import com.expnai.relay.features.ai.ContentTeachabilityClassifier.ClassificationResult;
import com.expnai.relay.features.product.dto.response.RelayProductResponse;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.InstagramCoverageDto;
import com.expnai.relay.features.product.ingest.SourceQualityService.QualityCheckResult;
import com.expnai.relay.features.product.mapper.RelayProductMapper;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.fasterxml.jackson.databind.ObjectMapper;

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
		assertTrue(result.warningMessage().contains(SourceQualityService.INSTAGRAM_ONLY_FALLBACK));
	}

	@Test
	void failedOrPendingNonInstagramSourceDoesNotCancelInstagramOnlyGate() {
		RelaySource readyIg = new RelaySource();
		readyIg.setKind(RelaySourceKind.INSTAGRAM);
		readyIg.setStatus(RelaySourceStatus.READY);

		RelaySource failedPdf = new RelaySource();
		failedPdf.setKind(RelaySourceKind.FILE);
		failedPdf.setStatus(RelaySourceStatus.FAILED);

		RelaySource pendingYt = new RelaySource();
		pendingYt.setKind(RelaySourceKind.YOUTUBE);
		pendingYt.setStatus(RelaySourceStatus.PENDING);

		assertTrue(SourceQualityService.instagramOnly(List.of(readyIg, failedPdf, pendingYt)));

		RelaySource readyPdf = new RelaySource();
		readyPdf.setKind(RelaySourceKind.FILE);
		readyPdf.setStatus(RelaySourceStatus.READY);
		assertFalse(SourceQualityService.instagramOnly(List.of(readyIg, readyPdf)));
	}

	@Test
	void deterministicInstagramGuidanceCannotBeReplacedByLlmAdvice() {
		String llmAdvice = "Your posts show strong storytelling, but lack a structured framework.";
		String combined = SourceQualityService.ensureInstagramOnlyGuidance(llmAdvice, true);

		assertTrue(combined.startsWith(SourceQualityService.INSTAGRAM_ONLY_FALLBACK));
		assertTrue(combined.contains(llmAdvice));
		// Calling again does not duplicate the deterministic prefix
		assertEquals(combined, SourceQualityService.ensureInstagramOnlyGuidance(combined, true));
		// Non-Instagram warnings are untouched
		assertEquals(llmAdvice, SourceQualityService.ensureInstagramOnlyGuidance(llmAdvice, false));

		// Non-teachable Instagram-only warning preserves the blocking prefix at the start AND appends IG guidance
		String nonTeachable = SourceQualityService.NON_TEACHABLE_WARNING_PREFIX + " Invoice detected.";
		String nonTeachableWithIg = SourceQualityService.ensureInstagramOnlyGuidance(nonTeachable, true);
		assertTrue(nonTeachableWithIg.startsWith(SourceQualityService.NON_TEACHABLE_WARNING_PREFIX));
		assertTrue(nonTeachableWithIg.contains(SourceQualityService.INSTAGRAM_ONLY_FALLBACK));
	}

	@Test
	void instagramCoverageAggregatorDistinguishesCompleteZeroPartialAndLegacyUnknown() {
		// 1) Known zero
		RelaySource zeroIg = new RelaySource();
		zeroIg.setKind(RelaySourceKind.INSTAGRAM);
		zeroIg.setStatus(RelaySourceStatus.READY);
		zeroIg.setInstagramPostCaptionsCount(0);
		InstagramCoverageDto zeroCov = InstagramCoverageAggregator.aggregate(List.of(zeroIg));
		assertNotNull(zeroCov);
		assertEquals("complete", zeroCov.status());
		assertEquals(0, zeroCov.postPageCaptionsRead());
		assertFalse(zeroCov.multipleSources());

		// 2) Legacy unknown (null count -> never invented as 0)
		RelaySource legacyIg = new RelaySource();
		legacyIg.setKind(RelaySourceKind.INSTAGRAM);
		legacyIg.setStatus(RelaySourceStatus.READY);
		legacyIg.setInstagramPostCaptionsCount(null);
		InstagramCoverageDto legacyCov = InstagramCoverageAggregator.aggregate(List.of(legacyIg));
		assertNotNull(legacyCov);
		assertEquals("unknown", legacyCov.status());
		assertEquals(null, legacyCov.postPageCaptionsRead());

		// 3) Mixed known + legacy unknown -> partial
		RelaySource knownIg = new RelaySource();
		knownIg.setKind(RelaySourceKind.INSTAGRAM);
		knownIg.setStatus(RelaySourceStatus.READY);
		knownIg.setInstagramPostCaptionsCount(5);
		InstagramCoverageDto partialCov = InstagramCoverageAggregator.aggregate(List.of(knownIg, legacyIg));
		assertNotNull(partialCov);
		assertEquals("partial", partialCov.status());
		assertEquals(null, partialCov.postPageCaptionsRead());
		assertEquals(5, partialCov.knownPostPageCaptionsRead());
		assertEquals(1, partialCov.knownSourcesCount());
		assertEquals(2, partialCov.readySourcesCount());
		assertTrue(partialCov.multipleSources());

		// 4) Multiple known READY sources + one FAILED source -> sums READY only
		RelaySource knownIg2 = new RelaySource();
		knownIg2.setKind(RelaySourceKind.INSTAGRAM);
		knownIg2.setStatus(RelaySourceStatus.READY);
		knownIg2.setInstagramPostCaptionsCount(7);
		RelaySource failedIg = new RelaySource();
		failedIg.setKind(RelaySourceKind.INSTAGRAM);
		failedIg.setStatus(RelaySourceStatus.FAILED);
		failedIg.setInstagramPostCaptionsCount(null);
		InstagramCoverageDto multiCov = InstagramCoverageAggregator.aggregate(List.of(knownIg, knownIg2, failedIg));
		assertNotNull(multiCov);
		assertEquals("complete", multiCov.status());
		assertEquals(12, multiCov.postPageCaptionsRead());
		assertEquals(2, multiCov.readySourcesCount());
		assertTrue(multiCov.multipleSources());

		// 5) Mapper exposes instagramCoverage at quality gate even when profile is null
		AiPricingService pricing = mock(AiPricingService.class);
		when(pricing.isPricingAvailable()).thenReturn(true);
		when(pricing.estimateRemainingUsd(any(), any(Integer.class), any(Integer.class), any(Integer.class)))
				.thenReturn(java.util.Optional.empty());
		RelayProductMapper mapper = new RelayProductMapper(new ObjectMapper(), pricing);
		RelayProduct product = new RelayProduct();
		product.setId(99L);
		product.setStepStatus("quality_gate");
		RelayProductResponse dto = mapper.toDto(product, List.of(knownIg, knownIg2), null, List.of());
		assertEquals(null, dto.profile());
		assertNotNull(dto.instagramCoverage());
		assertEquals("complete", dto.instagramCoverage().status());
		assertEquals(12, dto.instagramCoverage().postPageCaptionsRead());

		// 6) Unknown/legacy Instagram coverage keeps profile.read.posts null (never contradicts with 0)
		RelaySourceProfile legacyProfile = new RelaySourceProfile();
		legacyProfile.setVideosCount(0);
		legacyProfile.setDocsCount(0);
		legacyProfile.setPostsCount(null);
		legacyProfile.setPassagesCount(6);
		RelayProductResponse legacyDto = mapper.toDto(product, List.of(legacyIg), legacyProfile, List.of());
		assertEquals("unknown", legacyDto.instagramCoverage().status());
		assertEquals(null, legacyDto.instagramCoverage().postPageCaptionsRead());
		assertEquals(null, legacyDto.profile().read().posts());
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
				null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);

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

