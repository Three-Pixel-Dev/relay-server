package com.expnai.relay.features.auth.serviceImpl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.security.RelayJwtService;
import com.expnai.relay.common.web.ApiResponse;
import com.expnai.relay.domain.entity.RelaySignupOtp;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.entity.RelayUserSession;
import com.expnai.relay.domain.enums.RelayUserRole;
import com.expnai.relay.domain.repository.RelayPasswordResetTokenRepository;
import com.expnai.relay.domain.repository.RelaySignupOtpRepository;
import com.expnai.relay.domain.repository.RelaySubscriptionRepository;
import com.expnai.relay.domain.repository.RelayUserRepository;
import com.expnai.relay.domain.repository.RelayUserSessionRepository;
import com.expnai.relay.features.auth.dto.request.RelayClientInfo;
import com.expnai.relay.features.auth.dto.request.RelaySignupRequest;
import com.expnai.relay.features.auth.dto.request.RelaySignupRequestOtpRequest;
import com.expnai.relay.features.auth.dto.request.RelaySignupVerifyOtpRequest;
import com.expnai.relay.features.auth.dto.response.RelayAuthMessageResponse;
import com.expnai.relay.features.auth.dto.response.RelayLoginResponse;
import com.expnai.relay.features.auth.mail.RelayAuthMailService;
import com.expnai.relay.features.auth.mapper.RelayAuthMapper;
import com.expnai.relay.features.auth.service.GoogleIdTokenVerifierService;

class RelayAuthServiceSignupOtpTest {

	private final RelayUserRepository userRepository = mock(RelayUserRepository.class);
	private final RelayUserSessionRepository sessionRepository = mock(RelayUserSessionRepository.class);
	private final RelaySubscriptionRepository subscriptionRepository = mock(RelaySubscriptionRepository.class);
	private final RelayPasswordResetTokenRepository passwordResetTokenRepository =
			mock(RelayPasswordResetTokenRepository.class);
	private final RelaySignupOtpRepository signupOtpRepository = mock(RelaySignupOtpRepository.class);
	private final PasswordEncoder passwordEncoder = mock(PasswordEncoder.class);
	private final UserDetailsService userDetailsService = mock(UserDetailsService.class);
	private final RelayJwtService jwtService = mock(RelayJwtService.class);
	private final RelayAuthMailService authMailService = mock(RelayAuthMailService.class);

	private RelayAuthServiceImpl service;

	@BeforeEach
	void setUp() {
		service = new RelayAuthServiceImpl(
				userRepository,
				sessionRepository,
				new com.expnai.relay.features.subscription.service.SubscriptionAccessService(subscriptionRepository),
				passwordResetTokenRepository,
				signupOtpRepository,
				passwordEncoder,
				mock(AuthenticationManager.class),
				userDetailsService,
				jwtService,
				mock(RelayAuthMapper.class),
				mock(GoogleIdTokenVerifierService.class),
				authMailService);
		ReflectionTestUtils.setField(service, "frontendBaseUrl", "https://dev-relay.saungera.com");
		ReflectionTestUtils.setField(service, "passwordResetTtlMinutes", 60L);
		ReflectionTestUtils.setField(service, "signupOtpTtlMinutes", 10L);
		ReflectionTestUtils.setField(service, "signupOtpResendCooldownSeconds", 60L);
		ReflectionTestUtils.setField(service, "signupOtpMaxAttempts", 5);
		when(signupOtpRepository.save(any(RelaySignupOtp.class))).thenAnswer(inv -> inv.getArgument(0));
		when(signupOtpRepository.findByEmailIgnoreCaseAndUsedAtIsNull(anyString())).thenReturn(List.of());
	}

	@Test
	void requestSignupOtp_existingEmail_returnsGenericAndSkipsMail() {
		when(userRepository.existsByEmailIgnoreCase("taken@example.com")).thenReturn(true);

		ApiResponse<RelayAuthMessageResponse> response = service.requestSignupOtp(requestOtp("taken@example.com"));

		assertTrue(response.isSuccess());
		assertTrue(response.getMessage().toLowerCase().contains("if that email"));
		verify(authMailService, never()).sendSignupOtp(anyString(), anyString(), anyLong());
		verify(signupOtpRepository, never()).save(any());
	}

	@Test
	void requestSignupOtp_newEmail_sendsCode() {
		when(userRepository.existsByEmailIgnoreCase("new@example.com")).thenReturn(false);
		when(signupOtpRepository.findFirstByEmailIgnoreCaseAndUsedAtIsNullOrderByCreatedAtDesc("new@example.com"))
				.thenReturn(Optional.empty());

		ApiResponse<RelayAuthMessageResponse> response = service.requestSignupOtp(requestOtp("new@example.com"));

		assertTrue(response.isSuccess());
		ArgumentCaptor<String> otpCaptor = ArgumentCaptor.forClass(String.class);
		verify(authMailService).sendSignupOtp(eq("new@example.com"), otpCaptor.capture(), eq(10L));
		assertEquals(6, otpCaptor.getValue().length());
		verify(signupOtpRepository).save(any(RelaySignupOtp.class));
	}

	@Test
	void requestSignupOtp_cooldown_rejectsResend() {
		when(userRepository.existsByEmailIgnoreCase("new@example.com")).thenReturn(false);
		RelaySignupOtp recent = new RelaySignupOtp();
		recent.setEmail("new@example.com");
		recent.setLastSentAt(Instant.now());
		when(signupOtpRepository.findFirstByEmailIgnoreCaseAndUsedAtIsNullOrderByCreatedAtDesc("new@example.com"))
				.thenReturn(Optional.of(recent));

		BusinessRuleException ex = assertThrows(
				BusinessRuleException.class,
				() -> service.requestSignupOtp(requestOtp("new@example.com")));
		assertTrue(ex.getMessage().toLowerCase().contains("wait"));
		verify(authMailService, never()).sendSignupOtp(anyString(), anyString(), anyLong());
	}

	@Test
	void verifySignupOtp_wrongCode_fails() {
		when(signupOtpRepository.findFirstByEmailIgnoreCaseAndUsedAtIsNullOrderByCreatedAtDesc("new@example.com"))
				.thenReturn(Optional.of(otpRow("new@example.com", "111111", Instant.now().plusSeconds(600), 0)));

		RelaySignupVerifyOtpRequest req = new RelaySignupVerifyOtpRequest();
		req.setEmail("new@example.com");
		req.setOtp("000000");

		BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> service.verifySignupOtp(req));
		assertTrue(ex.getMessage().toLowerCase().contains("invalid"));
	}

	@Test
	void signup_validOtp_createsAccount() {
		when(userRepository.existsByEmailIgnoreCase("new@example.com")).thenReturn(false);
		RelaySignupOtp row = otpRow("new@example.com", "424242", Instant.now().plusSeconds(600), 0);
		when(signupOtpRepository.findFirstByEmailIgnoreCaseAndUsedAtIsNullOrderByCreatedAtDesc("new@example.com"))
				.thenReturn(Optional.of(row));
		when(passwordEncoder.encode("password12")).thenReturn("hashed");
		when(userRepository.save(any(RelayUser.class))).thenAnswer(inv -> {
			RelayUser user = inv.getArgument(0);
			user.setId(7L);
			return user;
		});
		when(sessionRepository.save(any(RelayUserSession.class))).thenAnswer(inv -> {
			RelayUserSession session = inv.getArgument(0);
			session.setId(9L);
			return session;
		});
		when(userDetailsService.loadUserByUsername("new@example.com"))
				.thenReturn(User.withUsername("new@example.com").password("hashed").roles("USER").build());
		when(jwtService.generateAccessToken(any(), anyLong(), anyLong())).thenReturn("access");
		when(jwtService.generateRefreshToken(any(), anyLong(), anyLong())).thenReturn("refresh");

		RelaySignupRequest req = new RelaySignupRequest();
		req.setEmail("new@example.com");
		req.setOtp("424242");
		req.setPassword("password12");
		req.setName("Ada");

		ApiResponse<RelayLoginResponse> response = service.signup(req, new RelayClientInfo("test-agent", "127.0.0.1"));

		assertTrue(response.isSuccess());
		assertEquals(201, response.getCode());
		assertEquals("access", response.getData().accessToken());
		assertTrue(row.getUsedAt() != null);
	}

	private static RelaySignupRequestOtpRequest requestOtp(String email) {
		RelaySignupRequestOtpRequest req = new RelaySignupRequestOtpRequest();
		req.setEmail(email);
		return req;
	}

	private static RelaySignupOtp otpRow(String email, String rawOtp, Instant expiresAt, int attempts) {
		RelaySignupOtp otp = new RelaySignupOtp();
		otp.setEmail(email);
		otp.setCodeHash(sha256(rawOtp));
		otp.setExpiresAt(expiresAt);
		otp.setAttemptCount(attempts);
		otp.setLastSentAt(Instant.now().minusSeconds(120));
		return otp;
	}

	private static String sha256(String value) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(hash);
		}
		catch (Exception ex) {
			throw new IllegalStateException(ex);
		}
	}
}
