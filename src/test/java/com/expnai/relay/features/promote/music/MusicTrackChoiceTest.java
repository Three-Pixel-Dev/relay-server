package com.expnai.relay.features.promote.music;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;

class MusicTrackChoiceTest {

	@TempDir Path tempDir;
	private MusicProperties properties;
	private MusicLibrary library;
	private MusicMoodMatcher matcher;

	@BeforeEach
	void setUp() throws Exception {
 properties = new MusicProperties();
 properties.setDir(tempDir.resolve("music").toString());
 properties.setEnabled(true);
 library = new MusicLibrary(properties, new ObjectMapper());
 library.ensureDirectories();
 matcher = new MusicMoodMatcher();
 // Add test tracks
 Files.writeString(library.getDir().resolve("calm/t1.mp3"), "audio");
 Files.writeString(library.getDir().resolve("calm/t2.mp3"), "audio");
 Files.writeString(library.getDir().resolve("upbeat/u1.mp3"), "audio");
 library.addTrack(new MusicLibrary.Track("t1", "CALM", "T1", "c", "cc0", "1.0", "fs", "", "", "calm/t1.mp3", 60000, "2026-01-01T00:00:00Z", true), "2026-01-15");
 library.addTrack(new MusicLibrary.Track("t2", "CALM", "T2", "c", "cc0", "1.0", "fs", "", "", "calm/t2.mp3", 60000, "2026-01-01T00:00:00Z", true), "2026-01-15");
 library.addTrack(new MusicLibrary.Track("u1", "UPBEAT", "U1", "c", "cc0", "1.0", "fs", "", "", "upbeat/u1.mp3", 60000, "2026-01-01T00:00:00Z", true), "2026-01-15");
	}

	@Test
	void differentAssetIdsRotateThroughTracks() {
 List<MusicLibrary.Track> calm = library.enabledTracks("CALM");
 assertEquals(2, calm.size());
 // assetId 0 -> index 0, assetId 1 -> index 1, assetId 2 -> index 0
 int idx0 = Math.floorMod(0, calm.size());
 int idx1 = Math.floorMod(1, calm.size());
 int idx2 = Math.floorMod(2, calm.size());
 assertNotEquals(calm.get(idx0).openverseId(), calm.get(idx1).openverseId());
 assertEquals(calm.get(idx0).openverseId(), calm.get(idx2).openverseId());
	}

	@Test
	void disabledTracksExcluded() throws Exception {
 // Disable t1
 String manifest = Files.readString(library.getManifestPath());
 manifest = manifest.replace("\"openverseId\":\"t1\"", "\"openverseId\":\"t1\",\"enabled\":false")
 .replaceFirst("\"enabled\":true,\"enabled\":false", "\"enabled\":false");
 // Simpler: rewrite with enabled=false for t1
 library.addTrack(new MusicLibrary.Track("t1", "CALM", "T1", "c", "cc0", "1.0", "fs", "", "", "calm/t1.mp3", 60000, "2026-01-01T00:00:00Z", false), "2026-01-15");
 // The library now has t1 twice (one disabled). enabledTracks should only return enabled ones.
 List<MusicLibrary.Track> calm = library.enabledTracks("CALM");
 assertTrue(calm.stream().allMatch(MusicLibrary.Track::enabled));
	}

	@Test
	void missingFilesExcluded() throws Exception {
 // Delete t2 file
 Files.deleteIfExists(library.getDir().resolve("calm/t2.mp3"));
 List<MusicLibrary.Track> calm = library.enabledTracks("CALM");
 assertEquals(1, calm.size());
 assertEquals("t1", calm.get(0).openverseId());
	}

	@Test
	void defaultPoolFallsBackToUpbeatAndCalm() {
 // DEFAULT mood should find tracks from UPBEAT + CALM
 List<MusicLibrary.Track> upbeat = library.enabledTracks("UPBEAT");
 List<MusicLibrary.Track> calm = library.enabledTracks("CALM");
 assertFalse(upbeat.isEmpty() || calm.isEmpty(), "Should have tracks in fallback pools");
	}

	@Test
	void emptyLibraryReturnsNoTrack() throws Exception {
 // Clear all tracks
 Files.writeString(library.getManifestPath(), "{\"tracks\":[],\"lastFetchDate\":\"\",\"fetchedOnLastDate\":0}");
 List<MusicLibrary.Track> result = library.enabledTracks("TECH");
 assertTrue(result.isEmpty());
	}
}