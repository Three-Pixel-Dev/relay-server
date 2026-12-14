package com.expnai.relay.features.promote.music;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

/**
 * Thread-safe manifest of downloaded CC0/public-domain music tracks.
 * <p>
 * Manual removal: set {@code "enabled": false} in {@code tracks.json} or delete the file.
 * Tracks whose file is missing on disk are treated as disabled regardless of the flag.
 */
@Component
public class MusicLibrary {

	private static final Logger log = LoggerFactory.getLogger(MusicLibrary.class);
	private static final String MANIFEST_FILE = "tracks.json";

	private final MusicProperties properties;
	private final ObjectMapper objectMapper;
	private final Object lock = new Object();

	public MusicLibrary(MusicProperties properties, ObjectMapper objectMapper) {
		this.properties = properties;
		this.objectMapper = objectMapper.copy().enable(SerializationFeature.INDENT_OUTPUT);
	}

	public record Track(
			String openverseId,
			String mood,
			String title,
			String creator,
			String license,
			String licenseVersion,
			String source,
			String foreignLandingUrl,
			String sourceUrl,
			String file,
			long durationMs,
			String downloadedAt,
			boolean enabled) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record Manifest(List<Track> tracks, String lastFetchDate, int fetchedOnLastDate) {
		Manifest {
			if (tracks == null) tracks = List.of();
			if (lastFetchDate == null) lastFetchDate = "";
		}
	}

	public Path getDir() {
		return Paths.get(properties.getDir()).toAbsolutePath().normalize();
	}

	public Path getManifestPath() {
		return getDir().resolve(MANIFEST_FILE);
	}

	public void ensureDirectories() {
		Path dir = getDir();
		try {
			Files.createDirectories(dir);
			for (MusicMoodMatcher.Mood mood : MusicMoodMatcher.Mood.values()) {
				if (mood == MusicMoodMatcher.Mood.DEFAULT) continue;
				Files.createDirectories(dir.resolve(mood.name().toLowerCase()));
			}
		} catch (IOException ex) {
			log.warn("Could not create music directories at {}: {}. Music will be disabled.", dir, ex.getMessage());
			properties.setEnabled(false);
		}
	}

	public List<Track> enabledTracks(String mood) {
		synchronized (lock) {
			Manifest manifest = readManifest();
			List<Track> result = new ArrayList<>();
			for (Track t : manifest.tracks()) {
				if (!t.enabled()) continue;
				if (mood != null && !mood.equalsIgnoreCase(t.mood())) continue;
				Path filePath = getDir().resolve(t.file());
				if (!Files.exists(filePath)) continue;
				result.add(t);
			}
			return Collections.unmodifiableList(result);
		}
	}

	public int totalTrackCount() {
		synchronized (lock) {
			return readManifest().tracks().size();
		}
	}

	public int countByMood(String mood) {
		synchronized (lock) {
			int count = 0;
			for (Track t : readManifest().tracks()) {
				if (mood.equalsIgnoreCase(t.mood())) count++;
			}
			return count;
		}
	}

	public boolean containsByIdOrUrl(String openverseId, String sourceUrl) {
		synchronized (lock) {
			for (Track t : readManifest().tracks()) {
				if (openverseId != null && openverseId.equals(t.openverseId())) return true;
				if (sourceUrl != null && sourceUrl.equals(t.sourceUrl())) return true;
			}
			return false;
		}
	}

	public FetchState getFetchState() {
		synchronized (lock) {
			Manifest m = readManifest();
			return new FetchState(m.lastFetchDate(), m.fetchedOnLastDate());
		}
	}

	public record FetchState(String lastFetchDate, int fetchedOnLastDate) {}

	public void addTrack(Track track, String todayStr) {
		synchronized (lock) {
			Manifest current = readManifest();
			List<Track> updated = new ArrayList<>(current.tracks());
			updated.add(track);
			int fetchedToday = todayStr.equals(current.lastFetchDate())
					? current.fetchedOnLastDate() + 1
					: 1;
			writeManifest(new Manifest(updated, todayStr, fetchedToday));
		}
	}

	public void updateFetchBookkeeping(String todayStr, int fetchedToday) {
		synchronized (lock) {
			Manifest current = readManifest();
			writeManifest(new Manifest(current.tracks(), todayStr, fetchedToday));
		}
	}

	private Manifest readManifest() {
		Path path = getManifestPath();
		if (!Files.exists(path)) {
			return new Manifest(List.of(), "", 0);
		}
		try {
			return objectMapper.readValue(path.toFile(), new TypeReference<Manifest>() {});
		} catch (IOException ex) {
			log.warn("Failed to read music manifest at {}: {}", path, ex.getMessage());
			return new Manifest(List.of(), "", 0);
		}
	}

	private void writeManifest(Manifest manifest) {
		Path path = getManifestPath();
		Path temp = path.resolveSibling(MANIFEST_FILE + ".tmp");
		try {
			objectMapper.writeValue(temp.toFile(), manifest);
			try {
				Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (AtomicMoveNotSupportedException ex) {
				Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
			}
		} catch (IOException ex) {
			log.error("Failed to write music manifest at {}: {}", path, ex.getMessage());
			try { Files.deleteIfExists(temp); } catch (IOException ignored) {}
		}
	}
}