package com.expnai.relay.features.promote.higgsfield;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelaySection;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelaySectionRepository;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.promote.higgsfield.HiggsfieldClient.Credentials;
import com.expnai.relay.features.promote.higgsfield.HiggsfieldClient.StatusResult;
import com.expnai.relay.features.promote.higgsfield.HiggsfieldClient.SubmitResult;
import com.expnai.relay.features.promote.service.PromoteMediaSelector;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia;
import com.expnai.relay.features.promote.service.PromoteMediaTokenService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

class PromoteMediaSelectorAndHiggsfieldTest {

	private record Seen(String method, String path, String auth, String body) {
	}

	private record MockReply(int status, String body) {
	}

	private final ObjectMapper mapper = new ObjectMapper();
	private final List<Seen> seen = new CopyOnWriteArrayList<>();
	private HttpServer server;
	private HiggsfieldClient client;
	private volatile Function<Seen, MockReply> responder = req -> new MockReply(200, "{}");

	@TempDir
	Path tempDir;

	@BeforeEach
	void start() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			Seen req = new Seen(
					exchange.getRequestMethod(),
					exchange.getRequestURI().getPath(),
					exchange.getRequestHeaders().getFirst("Authorization"),
					body);
			seen.add(req);
			MockReply reply = responder.apply(req);
			byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(reply.status(), bytes.length == 0 ? -1 : bytes.length);
			if (bytes.length > 0) {
				exchange.getResponseBody().write(bytes);
			}
			exchange.close();
		});
		server.start();
		String base = "http://127.0.0.1:" + server.getAddress().getPort();
		client = new HiggsfieldClient(
				mapper,
				base + "/alibaba/wan-3.0/text-to-video",
				base + "/requests/",
				HttpClient.newHttpClient(),
				5L);
	}

	@AfterEach
	void stop() {
		server.stop(0);
	}

	@Test
	void mediaSelectorSelectsCoverAndThreeRepresentativePagesAndBuildsSafePrompt() throws Exception {
		RelayProductRepository products = mock(RelayProductRepository.class);
		RelayBrandRepository brands = mock(RelayBrandRepository.class);
		RelaySectionRepository sections = mock(RelaySectionRepository.class);
		FileStorageService storage = mock(FileStorageService.class);

		RelayProduct product = mock(RelayProduct.class);
		when(product.getId()).thenReturn(5L);
		when(product.getName()).thenReturn("Calm Walk Guide");
		when(product.getInput()).thenReturn("Helping reactive dogs walk calmly");
		when(products.findById(5L)).thenReturn(Optional.of(product));

		Path coverFile = tempDir.resolve("cover.png");
		Files.write(coverFile, new byte[] { 1, 2, 3, 4 });
		Path pageGraphic = tempDir.resolve("p1.png");
		Files.write(pageGraphic, new byte[] { 5, 6, 7, 8 });

		RelayBrand brand = new RelayBrand();
		brand.setTitle("Calm Walk Blueprint");
		brand.setCoverVariant(0);
		brand.setCoverImageKeysJson("[\"products/5/graphics/cover.png\"]");
		brand.setPageGraphicsJson("{\"11\":\"products/5/graphics/p1.png\"}");
		when(brands.findByProductId(5L)).thenReturn(Optional.of(brand));
		when(storage.resolvePath("products/5/graphics/cover.png")).thenReturn(coverFile);
		when(storage.resolvePath("products/5/graphics/p1.png")).thenReturn(pageGraphic);

		List<RelaySection> allSections = new ArrayList<>();
		for (int i = 1; i <= 5; i++) {
			RelaySection s = new RelaySection();
			s.setId(10L + i);
			s.setTitle("Section " + i);
			s.setText("Practical steps for section " + i + " to help dog owners build calm habits.");
			allSections.add(s);
		}
		when(sections.findByProductIdOrderBySortOrderAscIdAsc(5L)).thenReturn(allSections);

		PromoteMediaTokenService tokenService = new PromoteMediaTokenService(mapper, "test-secret");
		PromoteMediaSelector selector = new PromoteMediaSelector(
				products, brands, sections, storage, tokenService, mapper);
		ReflectionTestUtils.setField(selector, "publicApiUrl", "https://api.example.com");

		GroundedMedia media = selector.selectForProduct(5L);
		assertEquals("cover + 3 pages", media.summary());
		assertEquals(3, media.pages().size());
		assertEquals("Section 1", media.pages().get(0).title());
		assertEquals("Section 3", media.pages().get(1).title());
		assertEquals("Section 5", media.pages().get(2).title());
		assertTrue(media.coverPublicUrl().startsWith("https://api.example.com/api/public/promote/media/"));
		assertEquals("/api/products/5/brand/covers/0", media.ownerCoverPath());
		assertEquals(1, media.pagePublicUrls().size());
		assertTrue(media.pagePublicUrls().get(0).startsWith("https://api.example.com/api/public/promote/media/"));
		assertEquals("/api/products/5/brand/pages/11", media.pages().get(0).ownerPagePath());
		assertTrue(media.sourceMediaJson().contains("cover + 3 pages"));

		String prompt = PromoteMediaSelector.buildGroundedPrompt(media, "3 things inside");
		assertTrue(prompt.contains("9:16"));
		assertTrue(prompt.contains("20 seconds"));
		assertTrue(prompt.contains("no watermarks"));
		assertTrue(prompt.contains("Section 1"));
		assertTrue(prompt.contains("Section 3"));
		assertTrue(prompt.contains("Section 5"));
	}

	@Test
	void mediaSelectorFailsExplicitlyWhenCoverOrSectionsMissing() {
		RelayProductRepository products = mock(RelayProductRepository.class);
		RelayBrandRepository brands = mock(RelayBrandRepository.class);
		RelaySectionRepository sections = mock(RelaySectionRepository.class);
		FileStorageService storage = mock(FileStorageService.class);

		RelayProduct product = mock(RelayProduct.class);
		when(product.getId()).thenReturn(5L);
		when(products.findById(5L)).thenReturn(Optional.of(product));
		when(brands.findByProductId(5L)).thenReturn(Optional.empty());
		when(sections.findByProductIdOrderBySortOrderAscIdAsc(5L)).thenReturn(List.of());

		PromoteMediaTokenService tokenService = new PromoteMediaTokenService(mapper, "test-secret");
		PromoteMediaSelector selector = new PromoteMediaSelector(
				products, brands, sections, storage, tokenService, mapper);
		ReflectionTestUtils.setField(selector, "publicApiUrl", "https://api.example.com");
		BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> selector.selectForProduct(5L));
		assertTrue(ex.getMessage().toLowerCase().contains("cover"));
	}

	@Test
	void higgsfieldSubmitGroundedVideoAndPollProgression() throws Exception {
		AtomicInteger polls = new AtomicInteger(0);
		responder = req -> {
			if ("POST".equals(req.method())) {
				return new MockReply(200, "{\"request_id\":\"req_123\"}");
			}
			int n = polls.incrementAndGet();
			if (n == 1) {
				return new MockReply(200, "{\"status\":\"in_progress\"}");
			}
			return new MockReply(200, "{\"status\":\"completed\",\"video\":{\"url\":\"https://cdn.higgsfield.ai/v1.mp4\"}}");
		};

		Credentials creds = new Credentials("kid", "ksec");
		SubmitResult sub = client.submitGroundedVideo(
				creds,
				"Vertical 9:16 grounded flip-through",
				20,
				"https://api.example.com/api/products/5/brand/covers/0",
				List.of("https://api.example.com/api/products/5/brand/page-graphics/11"));
		assertEquals("req_123", sub.requestId());

		JsonNode body = mapper.readTree(seen.get(0).body());
		assertEquals("Key kid:ksec", seen.get(0).auth());
		assertEquals("9:16", body.get("aspect_ratio").asText());
		assertEquals(20, body.get("duration").asInt());
		assertEquals("https://api.example.com/api/products/5/brand/covers/0", body.get("image_url").asText());
		assertEquals(1, body.get("reference_images").size());

		List<String> transitions = new ArrayList<>();
		StatusResult done = client.waitForCompletion(creds, sub.statusUrl(), Duration.ofSeconds(5), transitions::add);
		assertTrue(done.completed());
		assertEquals("https://cdn.higgsfield.ai/v1.mp4", done.videoUrl());
		assertEquals(List.of("in_progress", "completed"), transitions);
	}

	@Test
	void higgsfieldRejectsNsfwCanceledAndNonHttpsCompletedUrls() {
		Credentials creds = new Credentials("kid", "ksec");

		responder = req -> new MockReply(200, "{\"status\":\"nsfw\"}");
		BusinessRuleException nsfw = assertThrows(BusinessRuleException.class,
				() -> client.waitForCompletion(creds, "http://127.0.0.1:" + server.getAddress().getPort() + "/requests/1/status", Duration.ofSeconds(2)));
		assertTrue(nsfw.getMessage().toLowerCase().contains("nsfw"));

		responder = req -> new MockReply(200, "{\"status\":\"completed\",\"video\":{\"url\":\"http://insecure.example.com/v.mp4\"}}");
		BusinessRuleException badUrl = assertThrows(BusinessRuleException.class,
				() -> client.waitForCompletion(creds, "http://127.0.0.1:" + server.getAddress().getPort() + "/requests/2/status", Duration.ofSeconds(2)));
		assertTrue(badUrl.getMessage().toLowerCase().contains("https"));

		assertFalse(HiggsfieldClient.isPlayableHttpsUrl("higgsfield:req_1"));
		assertFalse(HiggsfieldClient.isPlayableHttpsUrl("http://example.com/v.mp4"));
		assertTrue(HiggsfieldClient.isPlayableHttpsUrl("https://cdn.higgsfield.ai/v.mp4"));
	}
}
