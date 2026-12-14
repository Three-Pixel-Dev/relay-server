package com.expnai.relay.features.promote.music;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.expnai.relay.features.promote.music.OpenverseAudioClient.AudioResult;

class MusicFetchFilterTest {

	@Test
	void pronunciationClipRejected() {
		AudioResult r = new AudioResult("1", "Pronunciation of hello", "creator", "cc0", "1.0",
				"freesound", 60000, "mp3", "https://example.com/a.mp3", "", List.of("pronunciation"), null);
		assertFalse(MusicFetchJob.isAcceptable(r));
	}

	@Test
	void tooShortLoopRejected() {
		AudioResult r = new AudioResult("2", "Short loop", "creator", "cc0", "1.0",
				"freesound", 20000, "mp3", "https://example.com/b.mp3", "", List.of("music", "loop"), null);
		assertFalse(MusicFetchJob.isAcceptable(r));
	}

	@Test
	void cityAmbienceRejected() {
		AudioResult r = new AudioResult("3", "City street ambience", "creator", "cc0", "1.0",
				"freesound", 600000, "mp3", "https://example.com/c.mp3", "", List.of("ambience", "city"), null);
		assertFalse(MusicFetchJob.isAcceptable(r));
	}

	@Test
	void ccByLicenseRejected() {
		AudioResult r = new AudioResult("4", "Nice song", "creator", "by", "4.0",
				"freesound", 120000, "mp3", "https://example.com/d.mp3", "", List.of("music"), null);
		assertFalse(MusicFetchJob.isAcceptable(r));
	}

	@Test
	void validUpbeatAcousticGuitarAccepted() {
		AudioResult r = new AudioResult("5", "Upbeat Acoustic Guitar", "creator", "cc0", "1.0",
				"freesound", 120000, "mp3", "https://example.com/e.mp3", "", List.of("guitar", "upbeat", "music"), null);
		assertTrue(MusicFetchJob.isAcceptable(r));
	}

	@Test
	void nonHttpsUrlRejected() {
		AudioResult r = new AudioResult("6", "Song", "creator", "cc0", "1.0",
				"freesound", 120000, "mp3", "http://example.com/f.mp3", "", List.of("music"), null);
		assertFalse(MusicFetchJob.isAcceptable(r));
	}

	@Test
	void soundEffectCategoryRejected() {
		AudioResult r = new AudioResult("7", "Door creak", "creator", "cc0", "1.0",
				"freesound", 60000, "mp3", "https://example.com/g.mp3", "", List.of("music"), "sound_effect");
		assertFalse(MusicFetchJob.isAcceptable(r));
	}

	@Test
	void pdmLicenseAccepted() {
		AudioResult r = new AudioResult("8", "Piano melody", "creator", "pdm", "1.0",
				"wikimedia_audio", 90000, "ogg", "https://example.com/h.ogg", "", List.of("piano", "melody"), null);
		assertTrue(MusicFetchJob.isAcceptable(r));
	}

	@Test
	void darkCreepyTitlesRejected() {
		List<String> blockedTitles = List.of(
				"Silent Hill inspired out of tune guitar",
				"Piano suspenses",
				"Cosmic dark synthwave",
				"mysterious electronic music",
				"Haunted forest ambience track",
				"Eerie drone loop",
				"Sad funeral march",
				"Scary horror glitch beat",
				"Tense war soundtrack",
				"Spooky distorted melody");
		for (String title : blockedTitles) {
			AudioResult r = new AudioResult("blk-" + title.hashCode(), title, "creator", "cc0", "1.0",
					"freesound", 120000, "mp3", "https://example.com/blk.mp3", "", List.of("music"), null);
			assertFalse(MusicFetchJob.isAcceptable(r), "Expected rejection for title: " + title);
		}
	}

	@Test
	void upbeatAcousticGuitarWithOrchestraAccepted() {
		AudioResult r = new AudioResult("pos-1", "Upbeat Acoustic Guitar With Orchestra", "creator", "cc0", "1.0",
				"freesound", 120000, "mp3", "https://example.com/pos1.mp3", "", List.of("guitar", "orchestra", "music"), null);
		assertTrue(MusicFetchJob.isAcceptable(r));
	}

	@Test
	void ukuleleQuietBackgroundMelodyAccepted() {
		AudioResult r = new AudioResult("pos-2", "Ukulele quiet background melody", "creator", "cc0", "1.0",
				"freesound", 90000, "mp3", "https://example.com/pos2.mp3", "", List.of("ukulele", "melody"), null);
		assertTrue(MusicFetchJob.isAcceptable(r));
	}
}