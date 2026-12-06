package com.expnai.relay.features.promote.controller;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRange;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.promote.service.PromoteMediaTokenService;
import com.expnai.relay.features.promote.service.PromoteMediaTokenService.MediaTokenPayload;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * Provider-facing signed media fetch endpoint for grounded Higgsfield generation.
 * Validates short-lived (10-minute) HMAC tokens without weakening owner-authenticated endpoints.
 */
@RestController
@RequestMapping("/api/public/promote")
@RequiredArgsConstructor
@Tag(name = "Promote")
public class RelayPromotePublicMediaController {

	private final PromoteMediaTokenService tokenService;
	private final RelayBrandRepository brandRepository;
	private final FileStorageService fileStorageService;
	private final ObjectMapper objectMapper;

	@GetMapping("/media/{token}")
	@Transactional(readOnly = true)
	@Operation(summary = "Fetch a short-lived signed cover or interior page graphic for provider video grounding")
	public ResponseEntity<Resource> fetchSignedMedia(@PathVariable String token) {
		Optional<MediaTokenPayload> verified = tokenService.verify(token);
		if (verified.isEmpty()) {
			return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
					.header(HttpHeaders.CACHE_CONTROL, "no-store")
					.header("X-Robots-Tag", "noindex")
					.build();
		}

		MediaTokenPayload payload = verified.get();
		RelayBrand brand = brandRepository.findByProductId(payload.productId()).orElse(null);
		if (brand == null) {
			return notFound();
		}

		String storageKey = resolveStorageKey(brand, payload);
		if (storageKey == null || storageKey.isBlank()) {
			return notFound();
		}

		Path path;
		try {
			path = fileStorageService.resolvePath(storageKey);
		}
		catch (RuntimeException ex) {
			return notFound();
		}
		if (path == null || !Files.exists(path) || !Files.isRegularFile(path)) {
			return notFound();
		}

		byte[] bytes;
		try {
			bytes = Files.readAllBytes(path);
		}
		catch (IOException ex) {
			return notFound();
		}
		if (bytes.length == 0) {
			return notFound();
		}

		return ResponseEntity.ok()
				.contentType(detectMediaType(storageKey, bytes))
				.header(HttpHeaders.CACHE_CONTROL, "private, no-store")
				.header("X-Robots-Tag", "noindex")
				.body(new ByteArrayResource(bytes));
	}

	private static final MediaType VIDEO_MP4 = MediaType.parseMediaType("video/mp4");
	private static final long VIDEO_RANGE_CHUNK_BYTES = 1_048_576L;

	@GetMapping("/videos/{productId}/{assetId}/{sig}")
	@Operation(summary = "Stream a locally rendered cinematic promo MP4 verified by HMAC signature")
	public ResponseEntity<Resource> fetchRenderedVideo(
			@PathVariable Long productId,
			@PathVariable Long assetId,
			@PathVariable String sig,
			@RequestHeader(value = HttpHeaders.RANGE, required = false) String rangeHeader) {
		if (productId == null || assetId == null
				|| !tokenService.verifyVideoAccessSig(productId, assetId, sig)) {
			return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
					.header(HttpHeaders.CACHE_CONTROL, "no-store")
					.header("X-Robots-Tag", "noindex")
					.build();
		}
		String storageKey = "products/" + productId + "/exports/promo-" + assetId + ".mp4";
		Path path;
		try {
			path = fileStorageService.resolvePath(storageKey);
		}
		catch (RuntimeException ex) {
			return notFound();
		}
		if (path == null || !Files.exists(path) || !Files.isRegularFile(path)) {
			return notFound();
		}
		try {
			long contentLength = Files.size(path);
			if (contentLength <= 0L) {
				return notFound();
			}
			if (rangeHeader != null && !rangeHeader.isBlank()) {
				List<HttpRange> ranges;
				try {
					ranges = HttpRange.parseRanges(rangeHeader);
				}
				catch (IllegalArgumentException ex) {
					return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
							.header(HttpHeaders.CONTENT_RANGE, "bytes */" + contentLength)
							.header(HttpHeaders.ACCEPT_RANGES, "bytes")
							.header("X-Robots-Tag", "noindex")
							.build();
				}
				if (!ranges.isEmpty()) {
					HttpRange range = ranges.get(0);
					long start = range.getRangeStart(contentLength);
					long end = range.getRangeEnd(contentLength);
					if (start < 0L || start >= contentLength || end < start) {
						return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
								.header(HttpHeaders.CONTENT_RANGE, "bytes */" + contentLength)
								.header(HttpHeaders.ACCEPT_RANGES, "bytes")
								.header("X-Robots-Tag", "noindex")
								.build();
					}
					long requestedLength = end - start + 1L;
					int regionLength = (int) Math.min(VIDEO_RANGE_CHUNK_BYTES, requestedLength);
					long actualEnd = start + regionLength - 1L;
					byte[] chunk = readFileSlice(path, start, regionLength);
					return ResponseEntity.status(HttpStatus.PARTIAL_CONTENT)
							.contentType(VIDEO_MP4)
							.contentLength(chunk.length)
							.header(HttpHeaders.ACCEPT_RANGES, "bytes")
							.header(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + actualEnd + "/" + contentLength)
							.header(HttpHeaders.CACHE_CONTROL, "private, max-age=3600")
							.header("X-Robots-Tag", "noindex")
							.body(new ByteArrayResource(chunk));
				}
			}
			return ResponseEntity.ok()
					.contentType(VIDEO_MP4)
					.contentLength(contentLength)
					.header(HttpHeaders.ACCEPT_RANGES, "bytes")
					.header(HttpHeaders.CACHE_CONTROL, "private, max-age=3600")
					.header("X-Robots-Tag", "noindex")
					.body(new FileSystemResource(path));
		}
		catch (IOException ex) {
			return notFound();
		}
	}

	private static byte[] readFileSlice(Path path, long start, int length) throws IOException {
		byte[] buffer = new byte[length];
		try (SeekableByteChannel channel = Files.newByteChannel(path, StandardOpenOption.READ)) {
			channel.position(start);
			ByteBuffer dst = ByteBuffer.wrap(buffer);
			while (dst.hasRemaining()) {
				int read = channel.read(dst);
				if (read < 0) {
					break;
				}
			}
		}
		return buffer;
	}

	private String resolveStorageKey(RelayBrand brand, MediaTokenPayload payload) {
		try {
			if (PromoteMediaTokenService.KIND_COVER.equals(payload.kind())) {
				if (brand.getCoverImageKeysJson() == null || brand.getCoverImageKeysJson().isBlank()) {
					return null;
				}
				List<String> keys = objectMapper.readValue(
						brand.getCoverImageKeysJson(), new TypeReference<List<String>>() {
						});
				int idx = (int) payload.targetId();
				if (keys == null || idx < 0 || idx >= keys.size()) {
					return null;
				}
				return keys.get(idx);
			}
			if (PromoteMediaTokenService.KIND_PAGE.equals(payload.kind())) {
				if (brand.getPageGraphicsJson() == null || brand.getPageGraphicsJson().isBlank()) {
					return null;
				}
				Map<String, String> graphics = objectMapper.readValue(
						brand.getPageGraphicsJson(), new TypeReference<Map<String, String>>() {
						});
				if (graphics == null) {
					return null;
				}
				return graphics.get(String.valueOf(payload.targetId()));
			}
		}
		catch (Exception ignored) {
		}
		return null;
	}

	private static ResponseEntity<Resource> notFound() {
		return ResponseEntity.status(HttpStatus.NOT_FOUND)
				.header(HttpHeaders.CACHE_CONTROL, "no-store")
				.header("X-Robots-Tag", "noindex")
				.build();
	}

	private static MediaType detectMediaType(String filename, byte[] bytes) {
		if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8 && (bytes[2] & 0xFF) == 0xFF) {
			return MediaType.IMAGE_JPEG;
		}
		if (bytes.length >= 12 && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
				&& bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P') {
			return MediaType.parseMediaType("image/webp");
		}
		String lower = filename.toLowerCase(Locale.ROOT);
		if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
			return MediaType.IMAGE_JPEG;
		}
		if (lower.endsWith(".webp")) {
			return MediaType.parseMediaType("image/webp");
		}
		return MediaType.IMAGE_PNG;
	}
}
