package com.expnai.relay.features.promote.music;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.expnai.relay.features.promote.music.OpenverseAudioClient.AudioResult;
import com.expnai.relay.features.promote.music.OpenverseAudioClient.SearchResponse;
import com.expnai.relay.features.promote.render.PromoteRenderProperties;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Tests for the fill-on-startup music library job.
 * No network: fake client, @TempDir storage, no-op sleeper.
 */
class MusicFetchJobTest {

	@TempDir Path tempDir;
	private MusicProperties properties;
	private MusicLibrary library;
	private PromoteRenderProperties renderProperties;
	private FakeOpenverseClient fakeClient;

	@BeforeEach
	void setUp() {
		properties = new MusicProperties();
		properties.setDir(tempDir.resolve("music").toString());
		properties.setFetchMaxTotal(100);
		properties.setEnabled(true);
		properties.setFetchEnabled(true);
		library = new MusicLibrary(properties, new ObjectMapper());
		library.ensureDirectories();
		renderProperties = new PromoteRenderProperties();
		fakeClient = new FakeOpenverseClient();
	}

	private MusicFetchJob newJob() {
		return new MusicFetchJob(properties, library, fakeClient, renderProperties,
				Clock.fixed(Instant.parse("2026-01-15T10:00:00Z"), ZoneId.of("UTC")), p -> true, ms -> {});
	}

	@Test void fillsToTwentyPerMoodFromEmptyLibrary() {
		MusicFetchJob job = newJob();
		job.fillLibrary();
		assertEquals(100, library.totalTrackCount());
		for (String mood : List.of("CALM", "UPBEAT", "INSPIRATIONAL", "TECH", "PLAYFUL")) {
			assertEquals(20, library.countByMood(mood), "mood " + mood);
		}
	}

	@Test void fullLibraryCausesNoClientCalls() {
		for (int i = 0; i < 100; i++) {
			library.addTrack(track("seed-" + i, "CALM", "https://example.com/seed-" + i + ".mp3"), "2026-01-15");
		}
		MusicFetchJob job = newJob();
		job.fillLibrary();
		assertEquals(0, fakeClient.searchCalls.get(), "no searches when library is full");
		assertEquals(0, fakeClient.downloadCalls.get(), "no downloads when library is full");
		assertEquals(100, library.totalTrackCount());
	}

	@Test void calmAlreadyFullFetchesOnlyOtherMoods() {
		for (int i = 0; i < 20; i++) {
			library.addTrack(track("calm-" + i, "CALM", "https://example.com/calm-" + i + ".mp3"), "2026-01-15");
		}
		MusicFetchJob job = newJob();
		job.fillLibrary();
		assertEquals(20, library.countByMood("CALM"), "CALM must not be extended");
		assertEquals(100, library.totalTrackCount());
		for (String mood : List.of("UPBEAT", "INSPIRATIONAL", "TECH", "PLAYFUL")) {
			assertEquals(20, library.countByMood(mood), "mood " + mood);
		}
	}

	@Test void moodWithTooFewResultsEndsShortOthersStillFill() {
		for (String q : MusicFetchJob.MOOD_QUERIES.get(MusicMoodMatcher.Mood.PLAYFUL)) {
			fakeClient.resultCountByQuery.put(q, 3);
		}
		MusicFetchJob job = newJob();
		job.fillLibrary();
		assertEquals(3, library.countByMood("PLAYFUL"), "PLAYFUL ends at 3");
		for (String mood : List.of("CALM", "UPBEAT", "INSPIRATIONAL", "TECH")) {
			assertEquals(20, library.countByMood(mood), "mood " + mood);
		}
		assertEquals(83, library.totalTrackCount());
	}

	@Test void rateLimitMidFillStopsAndSecondCallContinues() {
		fakeClient.rateLimitAfterDownloads = 7;
		MusicFetchJob job = newJob();
		job.fillLibrary();
		assertEquals(7, library.totalTrackCount(), "fill stops on 429 and keeps downloaded tracks");
		fakeClient.rateLimitAfterDownloads = Integer.MAX_VALUE;
		job.fillLibrary();
		assertEquals(100, library.totalTrackCount(), "second fill continues to full");
	}

	@Test void scheduledRunReturnsQuicklyAndRunsFillInNamedBackgroundThread() throws Exception {
		fakeClient.blockOnFirstSearch = new CountDownLatch(1);
		MusicFetchJob job = newJob();
		long start = System.nanoTime();
		job.run();
		long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
		assertTrue(elapsedMs < 500, "run() must return quickly, took " + elapsedMs + "ms");
		assertTrue(fakeClient.firstSearchArrived.await(5, TimeUnit.SECONDS),
				"background fill should reach the (blocked) search");
		Thread fillThread = findThread("music-library-fill");
		assertNotNull(fillThread, "a thread named music-library-fill should be running the fill");
		fakeClient.blockOnFirstSearch.countDown();
		fillThread.join(15000);
		assertFalse(fillThread.isAlive(), "background fill thread should finish");
		assertTrue(library.totalTrackCount() > 0);
	}

	private static Thread findThread(String name) {
		for (Thread t : Thread.getAllStackTraces().keySet()) {
			if (name.equals(t.getName())) return t;
		}
		return null;
	}

	@Test void concurrentFillRunsOnlyOnce() throws Exception {
		fakeClient.blockOnFirstSearch = new CountDownLatch(1);
		MusicFetchJob job = newJob();
		Thread filler = new Thread(job::fillLibrary, "filler-a");
		filler.start();
		assertTrue(fakeClient.firstSearchArrived.await(10, TimeUnit.SECONDS), "first fill should start searching");
		int searchesWhenBlocked = fakeClient.searchCalls.get();
		job.fillLibrary(); // second concurrent call must return immediately via the guard
		assertEquals(searchesWhenBlocked, fakeClient.searchCalls.get(), "second concurrent fill must not search");
		fakeClient.blockOnFirstSearch.countDown();
		filler.join(15000);
		assertFalse(filler.isAlive(), "filler thread should finish");
		assertTrue(library.totalTrackCount() > 0);
	}

	@Test void respectsMaxTotalLimit() {
		properties.setFetchMaxTotal(5);
		MusicFetchJob job = newJob();
		job.fillLibrary();
		assertEquals(5, library.totalTrackCount());
	}

	@Test void dedupesByIdAndUrl() {
		MusicFetchJob job = newJob();
		List<AudioResult> results = new ArrayList<>();
		results.add(validResult("dup-id", "https://example.com/dup.mp3"));
		results.add(validResult("dup-id", "https://example.com/dup.mp3"));
		results.add(validResult("unique-id", "https://example.com/unique.mp3"));
		fakeClient.fixedResults = results;
		job.fillLibrary();
		assertEquals(2, library.totalTrackCount());
	}

	@Test void writesValidTracksJson() throws Exception {
		MusicFetchJob job = newJob();
		fakeClient.fixedResults = List.of(
				validResult("id-a", "https://example.com/a.mp3"),
				validResult("id-b", "https://example.com/b.mp3"),
				validResult("id-c", "https://example.com/c.mp3"));
		job.fillLibrary();
		Path manifestPath = library.getManifestPath();
		assertTrue(Files.exists(manifestPath));
		String content = Files.readString(manifestPath);
		assertTrue(content.contains("\"tracks\""));
		assertTrue(content.contains("\"openverseId\""));
	}

	@Test void skipsInvalidAudioFiles() {
		MusicFetchJob job = new MusicFetchJob(properties, library, fakeClient, renderProperties,
				Clock.fixed(Instant.parse("2026-01-15T10:00:00Z"), ZoneId.of("UTC")), p -> false, ms -> {});
		fakeClient.fixedResults = List.of(
				validResult("id-a", "https://example.com/a.mp3"),
				validResult("id-b", "https://example.com/b.mp3"));
		job.fillLibrary();
		assertEquals(0, library.totalTrackCount());
	}

	@Test void doesNotRunWhenDisabled() {
		properties.setEnabled(false);
		MusicFetchJob job = newJob();
		job.fillLibrary();
		assertEquals(0, library.totalTrackCount());
		assertEquals(0, fakeClient.searchCalls.get());
	}

	@Test void doesNotRunWhenFetchDisabled() {
		properties.setFetchEnabled(false);
		MusicFetchJob job = newJob();
		job.fillLibrary();
		assertEquals(0, library.totalTrackCount());
		assertEquals(0, fakeClient.searchCalls.get());
	}

	private MusicLibrary.Track track(String id, String mood, String url) {
		return new MusicLibrary.Track(id, mood, "Title " + id, "creator", "cc0", "1.0", "freesound", "", url,
				mood.toLowerCase() + "/" + id + ".mp3", 120000, "2026-01-01T00:00:00Z", true);
	}

	private AudioResult validResult(String id, String url) {
		return new AudioResult(id, "Upbeat Acoustic Guitar", "creator", "cc0", "1.0",
				"freesound", 120000, "mp3", url, "", List.of("guitar", "music", "upbeat"), null);
	}

	/** Deterministic fake: unique acceptable results per query (default 120), no network. */
	static class FakeOpenverseClient implements OpenverseAudioClient {
		final AtomicInteger searchCalls = new AtomicInteger();
		final AtomicInteger downloadCalls = new AtomicInteger();
		final Map<String, Integer> resultCountByQuery = new HashMap<>();
		List<AudioResult> fixedResults = null;
		int rateLimitAfterDownloads = Integer.MAX_VALUE;
		CountDownLatch blockOnFirstSearch = null;
		final CountDownLatch firstSearchArrived = new CountDownLatch(1);

		@Override
		public SearchResponse search(String query, int page) throws IOException {
			searchCalls.incrementAndGet();
			firstSearchArrived.countDown();
			if (blockOnFirstSearch != null && searchCalls.get() == 1) {
				try {
					blockOnFirstSearch.await(30, TimeUnit.SECONDS);
				} catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
				}
			}
			if (fixedResults != null) {
				return new SearchResponse(fixedResults, fixedResults.size());
			}
			int count = resultCountByQuery.getOrDefault(query, 120);
			int start = (page - 1) * 20;
			List<AudioResult> results = new ArrayList<>();
			String key = query.replaceAll("[^a-zA-Z0-9]", "");
			if (count < 120) {
				// Poor query: same few results every page/query, so dedup caps the mood.
				if (page == 1) {
					for (int i = 0; i < count; i++) {
						results.add(new AudioResult("poor-" + i, "Upbeat Acoustic Guitar", "creator", "cc0",
								"1.0", "freesound", 120000, "mp3", "https://example.com/poor-" + i + ".mp3", "",
								List.of("guitar", "music", "upbeat"), null));
					}
				}
				return new SearchResponse(results, count);
			}
			for (int i = start; i < Math.min(count, start + 20); i++) {
				results.add(new AudioResult("id-" + key + "-" + i, "Upbeat Acoustic Guitar", "creator", "cc0",
						"1.0", "freesound", 120000, "mp3", "https://example.com/" + key + "-" + i + ".mp3", "",
						List.of("guitar", "music", "upbeat"), null));
			}
			return new SearchResponse(results, count);
		}

		@Override
		public void download(String url, Path target) throws IOException {
			downloadCalls.incrementAndGet();
			if (downloadCalls.get() > rateLimitAfterDownloads) {
				throw new DefaultOpenverseAudioClient.RateLimitException("429");
			}
			Files.createDirectories(target.getParent());
			Files.writeString(target, "fake audio data");
		}
	}
}
