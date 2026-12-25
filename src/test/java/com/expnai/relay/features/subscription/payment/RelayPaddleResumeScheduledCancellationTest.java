package com.expnai.relay.features.subscription.payment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

class RelayPaddleResumeScheduledCancellationTest {

	private HttpServer server;
	private final AtomicReference<String> patchBody = new AtomicReference<>("");
	private final AtomicReference<String> patchPath = new AtomicReference<>("");
	private final AtomicReference<String> getResponse = new AtomicReference<>(
			"{\"data\":{\"id\":\"sub_01abc\",\"status\":\"active\","
					+ "\"scheduled_change\":{\"action\":\"cancel\",\"effective_at\":\"2027-01-01T00:00:00Z\"}}}");
	private RelayPaddleCheckoutService paddle;

	@BeforeEach
	void setUp() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/subscriptions/", exchange -> {
			if ("PATCH".equals(exchange.getRequestMethod())) {
				patchPath.set(exchange.getRequestURI().getPath());
				patchBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
				respond(exchange, "{\"data\":{\"id\":\"sub_01abc\",\"status\":\"active\"}}");
			}
			else {
				respond(exchange, getResponse.get());
			}
		});
		server.start();
		paddle = new RelayPaddleCheckoutService(new ObjectMapper());
		ReflectionTestUtils.setField(paddle, "apiKey", "test-key");
		ReflectionTestUtils.setField(paddle, "apiBaseOverride",
				"http://127.0.0.1:" + server.getAddress().getPort());
	}

	@AfterEach
	void tearDown() {
		server.stop(0);
	}

	private static void respond(HttpExchange exchange, String body) throws IOException {
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", "application/json");
		exchange.sendResponseHeaders(200, bytes.length);
		try (OutputStream out = exchange.getResponseBody()) {
			out.write(bytes);
		}
	}

	@Test
	void blankIdThrows() {
		assertThrows(BusinessRuleException.class, () -> paddle.resumeScheduledCancellation(" "));
	}

	@Test
	void patchBodyContainsScheduledChangeNull() {
		paddle.resumeScheduledCancellation("sub_01abc");

		assertEquals("/subscriptions/sub_01abc", patchPath.get());
		assertTrue(patchBody.get().contains("\"scheduled_change\":null"),
				"expected scheduled_change:null in PATCH body, got: " + patchBody.get());
	}

	@Test
	void alreadyCanceledThrowsAndDoesNotPatch() {
		getResponse.set("{\"data\":{\"id\":\"sub_01abc\",\"status\":\"canceled\"}}");

		BusinessRuleException ex = assertThrows(BusinessRuleException.class,
				() -> paddle.resumeScheduledCancellation("sub_01abc"));

		assertTrue(ex.getMessage().contains("already ended"));
		assertTrue(ex.getMessage().contains("Choose a plan again"));
		assertEquals("", patchBody.get());
	}

	@Test
	void noScheduledCancelDoesNotPatch() {
		getResponse.set("{\"data\":{\"id\":\"sub_01abc\",\"status\":\"active\"}}");

		paddle.resumeScheduledCancellation("sub_01abc");

		assertEquals("", patchBody.get());
	}
}
