package com.expnai.relay.features.auth.mail;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.util.HtmlUtils;

import com.expnai.relay.common.exception.BadGatewayException;
import com.expnai.relay.common.exception.BusinessRuleException;

import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class RelayAuthMailService {

	private static final Logger log = LoggerFactory.getLogger(RelayAuthMailService.class);

	private final JavaMailSender mailSender;

	@Value("${spring.mail.username:}")
	private String mailUsername;

	@Value("${spring.mail.password:}")
	private String mailPassword;

	@Value("${relay.mail.from:}")
	private String mailFrom;

	public boolean isConfigured() {
		return StringUtils.hasText(mailUsername) && StringUtils.hasText(mailPassword);
	}

	public String fromAddress() {
		if (StringUtils.hasText(mailFrom)) {
			return mailFrom.trim();
		}
		return mailUsername != null ? mailUsername.trim() : "";
	}

	/** Sends a password-reset email (no Partners unsubscribe footer). */
	public void sendPasswordReset(String to, String resetUrl) {
		send(
				to,
				"Reset your RelayGuy password",
				buildPasswordResetBody(resetUrl),
				buildPasswordResetHtml(resetUrl),
				"Password reset email");
	}

	/** Sends a signup verification OTP (same SMTP path as password reset). */
	public void sendSignupOtp(String to, String otp, long ttlMinutes) {
		send(
				to,
				"Your RelayGuy signup code",
				buildSignupOtpBody(otp, ttlMinutes),
				null,
				"Signup OTP email");
	}

	/** Sends plain text, plus an HTML version when {@code html} is given. */
	private void send(String to, String subject, String text, String html, String logLabel) {
		if (!isConfigured()) {
			throw new BusinessRuleException(
					"Mailbox SMTP is not configured. Set SPRING_MAIL_USERNAME and SPRING_MAIL_PASSWORD.");
		}
		String from = fromAddress();
		if (!StringUtils.hasText(from)) {
			throw new BusinessRuleException("Mailbox From address is empty. Set RELAY_MAIL_FROM or SPRING_MAIL_USERNAME.");
		}
		try {
			MimeMessage message = mailSender.createMimeMessage();
			MimeMessageHelper helper = new MimeMessageHelper(message, html != null, "UTF-8");
			helper.setFrom(from);
			helper.setTo(to);
			helper.setSubject(subject);
			if (html != null) {
				helper.setText(text, html);
			}
			else {
				helper.setText(text, false);
			}
			mailSender.send(message);
			log.info("{} sent to recipient domain={}", logLabel, domainOf(to));
		}
		catch (MailException | jakarta.mail.MessagingException ex) {
			log.warn("{} failed for domain={}: {}", logLabel, domainOf(to), ex.getClass().getSimpleName());
			throw new BadGatewayException("Failed to send " + logLabel.toLowerCase() + ".");
		}
	}

	private static String buildPasswordResetBody(String resetUrl) {
		return """
				Reset your RelayGuy password

				We received a request to reset the password for your RelayGuy account.
				Open this link to choose a new password (expires in 1 hour):

				%s

				If you did not request this, you can ignore this email.
				""".formatted(resetUrl).stripTrailing() + "\n";
	}

	private static String buildPasswordResetHtml(String resetUrl) {
		return """
				<!DOCTYPE html>
				<html lang="en">
				<body style="margin:0;padding:0;background-color:#f5f5f4;">
				<table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="background-color:#f5f5f4;">
				<tr><td align="center" style="padding:32px 16px;">
				<table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="max-width:480px;background-color:#ffffff;border-radius:12px;">
				<tr><td style="padding:32px;font-family:Arial,Helvetica,sans-serif;color:#111111;">
				<p style="margin:0 0 24px;font-size:16px;font-weight:bold;">RelayGuy</p>
				<h1 style="margin:0 0 12px;font-size:22px;line-height:1.3;">Reset your password</h1>
				<p style="margin:0 0 24px;font-size:15px;line-height:1.5;">We received a request to reset the password for your RelayGuy account. This button works for 1 hour.</p>
				<table role="presentation" cellpadding="0" cellspacing="0">
				<tr><td style="background-color:#111111;border-radius:8px;">
				<a href="{{resetUrl}}" style="display:inline-block;padding:12px 24px;font-size:15px;font-weight:bold;color:#ffffff;text-decoration:none;">Reset password</a>
				</td></tr>
				</table>
				<p style="margin:24px 0 0;font-size:13px;line-height:1.5;color:#666666;">If you did not request this, you can ignore this email.</p>
				</td></tr>
				</table>
				</td></tr>
				</table>
				</body>
				</html>
				""".replace("{{resetUrl}}", HtmlUtils.htmlEscape(resetUrl));
	}

	private static String buildSignupOtpBody(String otp, long ttlMinutes) {
		return """
				Your RelayGuy signup code

				Use this code to finish creating your RelayGuy account:

				%s

				This code expires in %d minutes. If you did not request it, you can ignore this email.
				""".formatted(otp, ttlMinutes).stripTrailing() + "\n";
	}

	private static String domainOf(String email) {
		if (email == null) {
			return "";
		}
		int at = email.lastIndexOf('@');
		return at >= 0 ? email.substring(at + 1) : "";
	}
}
