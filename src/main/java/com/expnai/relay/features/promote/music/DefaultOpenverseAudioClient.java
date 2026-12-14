package com.expnai.relay.features.promote.music;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Live Openverse audio API client using java.net.http.HttpClient.
 */
@Component
public class DefaultOpenverseAudioClient implements OpenverseAudioClient {

	private static final Logger log = LoggerFactory.getLogger(DefaultOpenverseAudioClient.class);
	private static final String BASE_URL = "https://api.openverse.org/v1/audio/";
	private static final String USER_AGENT = "RelayPromoMusic/1.0";
	private static final long MAX_DOWNLOAD_BYTES = 15L * 1024 * 1024;

	private final HttpClient httpClient;
	private final ObjectMapper objectMapper;

	public DefaultOpenverseAudioClient(ObjectMapper objectMapper) {
		this.objectMapper = objectMapper;
		this.httpClient = HttpClient.newBuilder()
				.version(HttpClient.Version.HTTP_1_1)
				.connectTimeout(Duration.ofSeconds(15))
				.followRedirects(HttpClient.Redirect.NORMAL)
				.build();
	}

	@Override
	public SearchResponse search(String query, int page) throws IOException {
		String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8);
		String url = BASE_URL + "?q=" + encoded + "&license=cc0,pdm&page_size=20&page=" + page;
		HttpRequest request = HttpRequest.newBuilder()
				.uri(URI.create(url))
				.header("User-Agent", USER_AGENT)
				.timeout(Duration.ofSeconds(30))
				.GET()
				.build();
		try {
			HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
			if (response.statusCode() == 429) {
				throw new RateLimitException("Openverse rate limit hit (429)");
			}
			if (response.statusCode() >= 400) {
				throw new IOException("Openverse search failed: HTTP " + response.statusCode());
			}
			JsonNode root = objectMapper.readTree(response.body());
			int resultCount = root.path("result_count").asInt(0);
			JsonNode resultsNode = root.path("results");
			List<AudioResult> results = new ArrayList<>();
			if (resultsNode.isArray()) {
				for (JsonNode node : resultsNode) {
					List<String> tags = new ArrayList<>();
					JsonNode tagsNode = node.path("tags");
					if (tagsNode.isArray()) {
						for (JsonNode t : tagsNode) {
							String name = t.path("name").asText(null);
							if (name != null) tags.add(name);
						}
					}
					results.add(new AudioResult(
							node.path("id").asText(""),
							node.path("title").asText(""),
							node.path("creator").asText(""),
							node.path("license").asText(""),
							node.path("license_version").asText(""),
							node.path("source").asText(""),
							node.path("duration").asLong(0),
							node.path("filetype").asText(""),
							node.path("url").asText(""),
							node.path("foreign_landing_url").asText(""),
							tags,
							node.path("category").asText(null)));
				}
			}
			return new SearchResponse(results, resultCount);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IOException("Openverse search interrupted", ex);
		}
	}

	@Override
	public void download(String url, Path target) throws IOException {
		HttpRequest request = HttpRequest.newBuilder()
				.uri(URI.create(url))
				.header("User-Agent", USER_AGENT)
				.timeout(Duration.ofSeconds(30))
				.GET()
				.build();
		try {
			HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
			if (response.statusCode() == 429) {
				throw new RateLimitException("Openverse rate limit hit during download (429)");
			}
			if (response.statusCode() >= 400) {
				throw new IOException("Download failed: HTTP " + response.statusCode());
			}
			Path temp = target.resolveSibling(target.getFileName() + ".dltmp");
			try (InputStream in = response.body()) {
				long written = 0;
				byte[] buf = new byte[16384];
				try (var out = Files.newOutputStream(temp)) {
					int read;
					while ((read = in.read(buf)) != -1) {
						written += read;
						if (written > MAX_DOWNLOAD_BYTES) {
							throw new IOException("Download exceeds 15MB cap");
						}
						out.write(buf, 0, read);
					}
				}
				Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
			} catch (IOException ex) {
				try { Files.deleteIfExists(temp); } catch (IOException ignored) {}
				throw ex;
			}
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IOException("Download interrupted", ex);
		}
	}

	static class RateLimitException extends IOException {
		RateLimitException(String msg) { super(msg); }
	}
}