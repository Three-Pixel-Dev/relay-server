package com.expnai.relay.features.promote.music;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.expnai.relay.features.promote.music.OpenverseAudioClient.AudioResult;
import com.expnai.relay.features.promote.render.PromoteRenderProperties;

@Component
public class MusicFetchJob {

	private static final Logger log = LoggerFactory.getLogger(MusicFetchJob.class);

	static final List<String> BLOCK_TERMS = List.of(
			"pronunciation", "pronounce", "field recording", "fieldrecording", "field-recording",
			"sfx", "sound effect", "foley", "ambience", "ambiance", "atmosphere",
			"city", "street", "traffic", "rain", "wind", "thunder", "birds",
			"voice", "vocal", "speech", "spoken", "talk", "podcast", "noise",
			"test", "alarm", "siren", "crowd", "applause", "footsteps", "door", "recording of",
			"dark", "horror", "scary", "creepy", "spooky", "suspense", "eerie", "tense",
			"sad", "out of tune", "glitch", "drone", "distorted", "mysterious", "haunted",
			"evil", "funeral", "war");

	static final List<String> ACCEPT_TERMS = List.of(
			"music", "song", "loop", "melody", "piano", "guitar", "beat", "track",
			"synth", "orchestra", "orchestral", "ukulele", "lofi", "lo-fi", "chill",
			"groove", "jazz", "funk", "edm", "techno", "electronic", "cinematic", "instrumental");

	static final Set<String> BLOCKED_CATEGORIES = Set.of("pronunciation", "sound_effect", "podcast", "audiobook");

	static final Map<MusicMoodMatcher.Mood, List<String>> MOOD_QUERIES = new LinkedHashMap<>();
	static {
		MOOD_QUERIES.put(MusicMoodMatcher.Mood.CALM, List.of("calm piano", "lofi", "ambient music", "acoustic guitar", "relaxing music"));
		MOOD_QUERIES.put(MusicMoodMatcher.Mood.UPBEAT, List.of("upbeat", "happy music", "corporate", "positive acoustic", "funk"));
		MOOD_QUERIES.put(MusicMoodMatcher.Mood.INSPIRATIONAL, List.of("inspirational", "cinematic", "motivational", "orchestral", "epic music"));
		MOOD_QUERIES.put(MusicMoodMatcher.Mood.TECH, List.of("electronic music", "synthwave", "techno", "edm", "electro beat"));
		MOOD_QUERIES.put(MusicMoodMatcher.Mood.PLAYFUL, List.of("playful", "ukulele", "whistle", "cartoon music", "happy kids"));
	}

	static final long SEARCH_DELAY_MS = 1000;
	static final long DOWNLOAD_DELAY_MS = 500;

	private final MusicProperties properties;
	private final MusicLibrary library;
	private final OpenverseAudioClient client;
	private final PromoteRenderProperties renderProperties;
	private final Clock clock;
	private final AudioValidator audioValidator;
	private final Sleeper sleeper;
	private final AtomicBoolean fillRunning = new AtomicBoolean(false);
	private volatile boolean rateLimited;

	@Autowired
	public MusicFetchJob(MusicProperties properties, MusicLibrary library,
			OpenverseAudioClient client, PromoteRenderProperties renderProperties) {
		this(properties, library, client, renderProperties, Clock.systemDefaultZone(), null,
				ms -> {
					try { Thread.sleep(ms); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
				});
	}

	MusicFetchJob(MusicProperties properties, MusicLibrary library,
			OpenverseAudioClient client, PromoteRenderProperties renderProperties,
			Clock clock, AudioValidator audioValidator, Sleeper sleeper) {
		this.properties = properties;
		this.library = library;
		this.client = client;
		this.renderProperties = renderProperties;
		this.clock = clock;
		this.audioValidator = audioValidator != null ? audioValidator : this::ffprobeValidate;
		this.sleeper = sleeper != null ? sleeper : ms -> {};
	}

	@FunctionalInterface
	interface AudioValidator {
		boolean isValid(Path file) throws IOException, InterruptedException;
	}

	@FunctionalInterface
	interface Sleeper {
		void sleep(long millis);
	}

	/** Fill-on-startup entry point: runs once in a background thread, non-blocking. */
	@EventListener(ApplicationReadyEvent.class)
	public void onApplicationReady() {
		startFillInBackground("startup");
	}

	@Scheduled(cron = "0 15 * * * *")
	public void run() {
		startFillInBackground("hourly retry");
	}

	/**
	 * Returns immediately unless a background fill is needed; never runs the fill on the
	 * caller's thread so the shared scheduler thread is never blocked.
	 */
	private void startFillInBackground(String reason) {
		if (!properties.isEnabled() || !properties.isFetchEnabled()) return;
		int totalTracks = library.totalTrackCount();
		if (totalTracks >= properties.getFetchMaxTotal()) {
			log.info("Music library full ({} tracks), skipping {}", totalTracks, reason);
			return;
		}
		if (fillRunning.get()) return;
		Thread t = new Thread(this::fillLibrary, "music-library-fill");
		t.setDaemon(true);
		t.start();
		log.info("Music library fill started in background ({})", reason);
	}

	/** Fills the library to max-total, evenly across moods. Returns immediately when full or already running. */
	void fillLibrary() {
		if (!properties.isEnabled() || !properties.isFetchEnabled()) return;
		int totalTracks = library.totalTrackCount();
		if (totalTracks >= properties.getFetchMaxTotal()) {
			log.info("Music library full ({} tracks), skipping", totalTracks);
			return;
		}
		if (!fillRunning.compareAndSet(false, true)) return;
		try {
			doFill(totalTracks);
		} finally {
			fillRunning.set(false);
		}
	}

	private void doFill(int totalAtStart) {
		int maxTotal = properties.getFetchMaxTotal();
		int targetPerMood = Math.max(1, maxTotal / 5);
		String todayStr = LocalDate.now(clock).format(DateTimeFormatter.ISO_LOCAL_DATE);
		rateLimited = false;
		Map<MusicMoodMatcher.Mood, Integer> accepted = new LinkedHashMap<>();
		LinkedHashSet<MusicMoodMatcher.Mood> active = new LinkedHashSet<>(computeMoodOrder());
		int remaining = maxTotal - totalAtStart;
		while (remaining > 0 && !active.isEmpty() && !rateLimited) {
			boolean progress = false;
			for (Iterator<MusicMoodMatcher.Mood> it = active.iterator();
					it.hasNext() && remaining > 0 && !rateLimited; ) {
				MusicMoodMatcher.Mood mood = it.next();
				int need = targetPerMood - library.countByMood(mood.name());
				if (need <= 0) {
					it.remove();
					continue;
				}
				int batch = Math.min(4, Math.min(need, remaining));
				int got = fetchForMood(mood, batch, todayStr);
				accepted.merge(mood, got, Integer::sum);
				remaining -= got;
				if (got > 0) progress = true;
				if (got < batch) it.remove(); // mood ran out of acceptable results
			}
			if (!progress) break;
		}
		int totalAccepted = accepted.values().stream().mapToInt(Integer::intValue).sum();
		log.info("Music fill complete: accepted={} ({}), total library size={}", totalAccepted, accepted, library.totalTrackCount());
	}
	private List<MusicMoodMatcher.Mood> computeMoodOrder() {
		List<Map.Entry<MusicMoodMatcher.Mood, Integer>> entries = new ArrayList<>();
		for (MusicMoodMatcher.Mood m : new MusicMoodMatcher.Mood[]{
				MusicMoodMatcher.Mood.CALM, MusicMoodMatcher.Mood.UPBEAT,
				MusicMoodMatcher.Mood.INSPIRATIONAL, MusicMoodMatcher.Mood.TECH,
				MusicMoodMatcher.Mood.PLAYFUL}) {
			entries.add(Map.entry(m, library.countByMood(m.name())));
		}
		entries.sort(Comparator.comparingInt(Map.Entry::getValue));
		return entries.stream().map(Map.Entry::getKey).collect(Collectors.toList());
	}

	private int fetchForMood(MusicMoodMatcher.Mood mood, int budget, String todayStr) {
		List<String> queries = MOOD_QUERIES.get(mood);
		int accepted = 0;
		for (String query : queries) {
			if (accepted >= budget || rateLimited) break;
			for (int page = 1; page <= 10 && accepted < budget && !rateLimited; page++) {
				sleeper.sleep(SEARCH_DELAY_MS);
				try {
					OpenverseAudioClient.SearchResponse resp = client.search(query, page);
					if (resp.results() == null || resp.results().isEmpty()) break;
					for (AudioResult r : resp.results()) {
						if (accepted >= budget || rateLimited) break;
						if (!isAcceptable(r)) continue;
						if (library.containsByIdOrUrl(r.id(), r.url())) continue;
						Path target = resolveTrackPath(mood, r);
						sleeper.sleep(DOWNLOAD_DELAY_MS);
						try {
							client.download(r.url(), target);
						} catch (DefaultOpenverseAudioClient.RateLimitException ex) {
							log.warn("Rate limited during download, stopping this fill (hourly retry resumes)");
							rateLimited = true;
							return accepted;
						} catch (IOException ex) {
							log.warn("Download failed for {}: {}", r.id(), ex.getMessage());
							continue;
						}
						try {
							if (!audioValidator.isValid(target)) {
								log.warn("Audio validation failed for {}, removing", r.id());
								Files.deleteIfExists(target);
								continue;
							}
						} catch (Exception ex) {
							log.warn("Audio validation error for {}: {}", r.id(), ex.getMessage());
							try { Files.deleteIfExists(target); } catch (IOException ignored) {}
							continue;
						}
						MusicLibrary.Track track = new MusicLibrary.Track(
								r.id(), mood.name(), r.title(), r.creator(),
								r.license(), r.licenseVersion(), r.source(),
								r.foreignLandingUrl(), r.url(),
								mood.name().toLowerCase() + "/" + target.getFileName().toString(),
								r.durationMs(), java.time.Instant.now().toString(), true);
						library.addTrack(track, todayStr);
						accepted++;
					}
				} catch (DefaultOpenverseAudioClient.RateLimitException ex) {
					log.warn("Rate limited during search, stopping this fill (hourly retry resumes)");
					rateLimited = true;
					return accepted;
				} catch (IOException ex) {
					log.warn("Search failed for query '{}' page {}: {}", query, page, ex.getMessage());
					break;
				}
			}
		}
		return accepted;
	}

	private Path resolveTrackPath(MusicMoodMatcher.Mood mood, AudioResult r) {
		String ext = inferExtension(r);
		return library.getDir().resolve(mood.name().toLowerCase()).resolve(r.id() + "." + ext);
	}

	private String inferExtension(AudioResult r) {
		if (r.filetype() != null && !r.filetype().isBlank()) return r.filetype().toLowerCase(Locale.ROOT);
		String url = r.url();
		if (url != null) {
			String lower = url.toLowerCase(Locale.ROOT);
			if (lower.endsWith(".ogg")) return "ogg";
			if (lower.endsWith(".wav")) return "wav";
		}
		return "mp3";
	}

	static boolean isAcceptable(AudioResult r) {
		String license = r.license();
		if (license == null || (!"cc0".equalsIgnoreCase(license) && !"pdm".equalsIgnoreCase(license))) return false;
		if (r.durationMs() < 45_000 || r.durationMs() > 300_000) return false;
		String url = r.url();
		if (url == null || !url.startsWith("https://")) return false;
		String urlLower = url.toLowerCase(Locale.ROOT);
		String ft = r.filetype() != null ? r.filetype().toLowerCase(Locale.ROOT) : "";
		boolean validExt = urlLower.endsWith(".mp3") || urlLower.endsWith(".ogg") || urlLower.endsWith(".wav")
				|| ft.equals("mp3") || ft.equals("ogg") || ft.equals("wav");
		if (!validExt) return false;
		if (r.category() != null && BLOCKED_CATEGORIES.contains(r.category().toLowerCase(Locale.ROOT))) return false;
		String combined = buildSearchableText(r);
		for (String block : BLOCK_TERMS) { if (combined.contains(block)) return false; }
		for (String accept : ACCEPT_TERMS) { if (combined.contains(accept)) return true; }
		return false;
	}

	private static String buildSearchableText(AudioResult r) {
		StringBuilder sb = new StringBuilder();
		if (r.title() != null) sb.append(r.title().toLowerCase(Locale.ROOT)).append(' ');
		if (r.tags() != null) {
			for (String tag : r.tags()) {
				if (tag != null) sb.append(tag.toLowerCase(Locale.ROOT)).append(' ');
			}
		}
		return sb.toString();
	}

	private boolean ffprobeValidate(Path file) throws IOException, InterruptedException {
		String ffprobeBin = deriveFfprobeBin();
		ProcessBuilder pb = new ProcessBuilder(ffprobeBin, "-v", "error",
				"-show_entries", "format=duration", "-of", "default=noprint_wrappers=1:nokey=1",
				file.toAbsolutePath().toString());
		pb.redirectErrorStream(true);
		Process proc = pb.start();
		String output;
		try (BufferedReader reader = new BufferedReader(new InputStreamReader(proc.getInputStream()))) {
			output = reader.lines().collect(Collectors.joining("\n")).trim();
		}
		boolean finished = proc.waitFor(30, java.util.concurrent.TimeUnit.SECONDS);
		if (!finished) { proc.destroyForcibly(); return false; }
		if (proc.exitValue() != 0) return false;
		try { return Double.parseDouble(output) >= 30.0; } catch (NumberFormatException ex) { return false; }
	}

	private String deriveFfprobeBin() {
		String ffmpeg = renderProperties.getFfmpegBin();
		if (ffmpeg != null && ffmpeg.contains("ffmpeg")) return ffmpeg.replace("ffmpeg", "ffprobe");
		return "ffprobe";
	}
}