package com.expnai.relay.features.partners.controller;

import java.util.Optional;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.expnai.relay.features.gmail.reply.GmailReplyProcessor;
import com.expnai.relay.features.partners.mail.OutreachUnsubscribeTokenService;
import com.expnai.relay.features.partners.mail.OutreachUnsubscribeTokenService.Payload;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * Public one-click unsubscribe (RFC 8058) for Partners outreach. Mail clients POST to the List-Unsubscribe URL;
 * a person opening the link gets a confirm page, so link scanners following GET never unsubscribe anyone.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Partners")
@RequestMapping("/api/public/outreach/unsubscribe")
public class RelayOutreachUnsubscribeController {

	private final OutreachUnsubscribeTokenService tokenService;
	private final GmailReplyProcessor replyProcessor;

	@GetMapping(value = "/{token}", produces = MediaType.TEXT_HTML_VALUE)
	@Operation(summary = "Unsubscribe confirmation page (does not unsubscribe on GET)")
	public ResponseEntity<String> confirmPage(@PathVariable String token) {
		if (tokenService.verify(token).isEmpty()) {
			return page(HttpStatus.NOT_FOUND, "This unsubscribe link is not valid.", null);
		}
		return page(HttpStatus.OK, "Stop receiving these emails?", token);
	}

	@PostMapping(value = "/{token}", produces = MediaType.TEXT_HTML_VALUE)
	@Operation(summary = "One-click unsubscribe (RFC 8058 List-Unsubscribe-Post) and confirm-page submit")
	public ResponseEntity<String> unsubscribe(@PathVariable String token) {
		Optional<Payload> payload = tokenService.verify(token);
		if (payload.isEmpty()) {
			return page(HttpStatus.NOT_FOUND, "This unsubscribe link is not valid.", null);
		}
		replyProcessor.unsubscribeByEmail(payload.get().userId(), payload.get().email(), "ONE_CLICK_UNSUBSCRIBE");
		return page(HttpStatus.OK, "You're unsubscribed. You won't get more emails from this sender.", null);
	}

	private static ResponseEntity<String> page(HttpStatus status, String message, String confirmToken) {
		String form = confirmToken == null ? ""
				: "<form method=\"post\" action=\"" + confirmToken + "\">"
						+ "<button type=\"submit\" style=\"padding:10px 18px;font-size:15px\">Unsubscribe</button></form>";
		String html = "<!DOCTYPE html><html><head><meta charset=\"utf-8\">"
				+ "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>Unsubscribe</title></head>"
				+ "<body style=\"font-family:system-ui,sans-serif;max-width:480px;margin:64px auto;padding:0 16px\">"
				+ "<p style=\"font-size:17px\">" + message + "</p>" + form + "</body></html>";
		return ResponseEntity.status(status).contentType(MediaType.TEXT_HTML).body(html);
	}
}
