package com.expnai.relay.features.promote.render;

import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;

import lombok.RequiredArgsConstructor;

/**
 * Resolves a user's personal ElevenLabs API key from {@link RelayServiceConnection}
 * ({@code service_id = "elevenlabs"}). Keys are decrypted server-side only and never exposed to the frontend.
 */
@Service
@RequiredArgsConstructor
public class RelayElevenLabsCredentialService {

	private static final Logger log = LoggerFactory.getLogger(RelayElevenLabsCredentialService.class);
	public static final String SERVICE_ID = "elevenlabs";

	private final RelayServiceConnectionRepository connectionRepository;
	private final CredentialEncryptionService credentialEncryptionService;

	public Optional<String> findApiKey(Long userId) {
		if (userId == null) {
			return Optional.empty();
		}
		Optional<RelayServiceConnection> conn = connectionRepository
				.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
						userId, SERVICE_ID, RelayServiceStatus.CONNECTED);
		if (conn.isEmpty()) {
			return Optional.empty();
		}
		String raw = conn.get().getEncryptedCredential();
		if (raw == null || raw.isBlank()) {
			return Optional.empty();
		}
		try {
			String decrypted = credentialEncryptionService.decrypt(raw);
			if (decrypted == null || decrypted.isBlank()) {
				return Optional.empty();
			}
			return Optional.of(decrypted.trim());
		}
		catch (RuntimeException ex) {
			log.warn("Stored ElevenLabs API key for user {} could not be decrypted: {}", userId, ex.getMessage());
			return Optional.empty();
		}
	}
}
