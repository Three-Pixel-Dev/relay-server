package com.expnai.relay.features.distribute.growth;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** What people type into search about a niche, from Google's suggestion list. */
@Component
public class BuyerSearchTerms {

	private static final Logger log = LoggerFactory.getLogger(BuyerSearchTerms.class);

	private final ObjectMapper objectMapper;
	private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();

	public BuyerSearchTerms(ObjectMapper objectMapper) {
		this.objectMapper = objectMapper;
	}

	/** Empty when nothing is found or the service cannot be reached. */
	public List<String> suggest(String niche) {
		if (niche == null || niche.isBlank()) {
			return List.of();
		}
		try {
			HttpRequest request = HttpRequest.newBuilder()
					.uri(URI.create("https://suggestqueries.google.com/complete/search?client=firefox&hl=en&q="
							+ URLEncoder.encode(niche.trim(), StandardCharsets.UTF_8)))
					.timeout(Duration.ofSeconds(6))
					.GET()
					.build();
			HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
			if (response.statusCode() != 200) {
				return List.of();
			}
			return parse(objectMapper.readTree(response.body()), niche);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return List.of();
		}
		catch (Exception ex) {
			log.warn("Buyer search terms unavailable: {}", ex.getMessage());
			return List.of();
		}
	}

	static List<String> parse(JsonNode root, String niche) {
		List<String> terms = new ArrayList<>();
		for (JsonNode term : root.path(1)) {
			String text = term.asText("").trim();
			if (!text.isEmpty() && !text.equalsIgnoreCase(niche.trim())) {
				terms.add(text.toLowerCase(Locale.ROOT));
			}
		}
		return terms;
	}
}
