package com.expnai.relay.features.promote.music;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.expnai.relay.features.promote.music.OpenverseAudioClient.AudioResult;
import com.expnai.relay.features.promote.music.OpenverseAudioClient.SearchResponse;
import com.expnai.relay.features.promote.render.PromoteRenderProperties;
import com.fasterxml.jackson.databind.ObjectMapper;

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
		properties.setFetchPerDay(20);
		properties.setFetchMaxTotal(100);
		properties.setEnabled(true);
		properties.setFetchEnabled(true);
		library = new MusicLibrary(properties, new ObjectMapper());
		library.ensureDirectories();
		renderProperties = new PromoteRenderProperties();
		fakeClient = new FakeOpenverseClient();
	}

	@Test void respectsPerDayLimit() {
		Clock clock = Clock.fixed(Instant.parse("2026-01-15T10:00:00Z"), ZoneId.of("UTC"));
		MusicFetchJob job = new MusicFetchJob(properties, library, fakeClient, renderProperties, clock, p -> true);
		fakeClient.resultsToReturn = generateValidResults(30);
		job.run();
		assertEquals(20, library.totalTrackCount());
	}

	@Test void respectsMaxTotalLimit() {
		properties.setFetchMaxTotal(5);
		properties.setFetchPerDay(100);
		Clock clock = Clock.fixed(Instant.parse("2026-01-15T10:00:00Z"), ZoneId.of("UTC"));
		MusicFetchJob job = new MusicFetchJob(properties, library, fakeClient, renderProperties, clock, p -> true);
		fakeClient.resultsToReturn = generateValidResults(50);
		job.run();
		assertEquals(5, library.totalTrackCount());
	}

	@Test void distributesAcrossMoods() {
		Clock clock = Clock.fixed(Instant.parse("2026-01-15T10:00:00Z"), ZoneId.of("UTC"));
		MusicFetchJob job = new MusicFetchJob(properties, library, fakeClient, renderProperties, clock, p -> true);
		fakeClient.resultsToReturn = generateValidResults(20);
		job.run();
		assertTrue(library.countByMood("CALM") > 0 || library.countByMood("UPBEAT") > 0);
	}

	@Test void dedupesByIdAndUrl() {
		Clock clock = Clock.fixed(Instant.parse("2026-01-15T10:00:00Z"), ZoneId.of("UTC"));
		MusicFetchJob job = new MusicFetchJob(properties, library, fakeClient, renderProperties, clock, p -> true);
		List<AudioResult> results = new ArrayList<>();
		results.add(validResult("dup-id", "https://example.com/dup.mp3"));
		results.add(validResult("dup-id", "https://example.com/dup.mp3"));
		results.add(validResult("unique-id", "https://example.com/unique.mp3"));
		fakeClient.resultsToReturn = results;
		job.run();
		assertEquals(2, library.totalTrackCount());
	}

	@Test void stopsOn429() {
		Clock clock = Clock.fixed(Instant.parse("2026-01-15T10:00:00Z"), ZoneId.of("UTC"));
		MusicFetchJob job = new MusicFetchJob(properties, library, fakeClient, renderProperties, clock, p -> true);
		fakeClient.throwRateLimit = true;
		job.run();
		assertEquals(0, library.totalTrackCount());
	}

	@Test void writesValidTracksJson() throws Exception {
 Clock clock = Clock.fixed(Instant.parse("2026-01-15T10:00:00Z"), ZoneId.of("UTC"));
 MusicFetchJob job = new MusicFetchJob(properties, library, fakeClient, renderProperties, clock, p -> true);
 fakeClient.resultsToReturn = generateValidResults(3);
 job.run();
 Path manifestPath = library.getManifestPath();
 assertTrue(Files.exists(manifestPath));
 String content = Files.readString(manifestPath);
 assertTrue(content.contains("\"tracks\""));
 assertTrue(content.contains("\"openverseId\""));
	}

	@Test void skipsInvalidAudioFiles() {
 Clock clock = Clock.fixed(Instant.parse("2026-01-15T10:00:00Z"), ZoneId.of("UTC"));
 MusicFetchJob job = new MusicFetchJob(properties, library, fakeClient, renderProperties, clock, p -> false);
 fakeClient.resultsToReturn = generateValidResults(5);
 job.run();
 assertEquals(0, library.totalTrackCount());
	}

	@Test void doesNotRunWhenDisabled() {
 properties.setEnabled(false);
 Clock clock = Clock.fixed(Instant.parse("2026-01-15T10:00:00Z"), ZoneId.of("UTC"));
 MusicFetchJob job = new MusicFetchJob(properties, library, fakeClient, renderProperties, clock, p -> true);
 fakeClient.resultsToReturn = generateValidResults(10);
 job.run();
 assertEquals(0, library.totalTrackCount());
	}

	@Test void doesNotRunWhenFetchDisabled() {
 properties.setFetchEnabled(false);
 Clock clock = Clock.fixed(Instant.parse("2026-01-15T10:00:00Z"), ZoneId.of("UTC"));
 MusicFetchJob job = new MusicFetchJob(properties, library, fakeClient, renderProperties, clock, p -> true);
 fakeClient.resultsToReturn = generateValidResults(10);
 job.run();
 assertEquals(0, library.totalTrackCount());
	}

	private List<AudioResult> generateValidResults(int count) {
 List<AudioResult> results = new ArrayList<>();
 for (int i = 0; i < count; i++) {
 results.add(validResult("id-" + i, "https://example.com/track-" + i + ".mp3"));
 }
 return results;
	}

	private AudioResult validResult(String id, String url) {
 return new AudioResult(id, "Upbeat Acoustic Guitar", "creator", "cc0", "1.0",
 "freesound", 120000, "mp3", url, "", List.of("guitar", "music", "upbeat"), null);
	}

	static class FakeOpenverseClient implements OpenverseAudioClient {
 List<AudioResult> resultsToReturn = List.of();
 boolean throwRateLimit = false;

 @Override
 public SearchResponse search(String query, int page) throws IOException {
 if (throwRateLimit) throw new DefaultOpenverseAudioClient.RateLimitException("429");
 return new SearchResponse(resultsToReturn, resultsToReturn.size());
 }

 @Override
 public void download(String url, Path target) throws IOException {
 if (throwRateLimit) throw new DefaultOpenverseAudioClient.RateLimitException("429");
 Files.createDirectories(target.getParent());
 Files.writeString(target, "fake audio data");
 }
	}
}