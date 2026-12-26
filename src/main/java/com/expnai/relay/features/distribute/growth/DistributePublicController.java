package com.expnai.relay.features.distribute.growth;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.exception.ResourceNotFoundException;
import com.expnai.relay.common.web.ApiResponse;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelaySection;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.features.distribute.discovery.RelayDiscoveryService;
import com.expnai.relay.features.whop.service.WhopChannelCheckoutService;

import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/** Pages anyone can open: a product's sample page, the weekly storefront and the email links. */
@RestController
@RequestMapping("/api/public/distribute")
@RequiredArgsConstructor
@Tag(name = "Distribute public")
public class DistributePublicController {

	private final RelayProductRepository products;
	private final DistributeProductReader reader;
	private final DistributeEventService events;
	private final SubscriberService subscribers;
	private final DiscoveryIssueService discovery;
	private final DistributeLinks links;

	public record ProductPage(String title, String author, String preview, List<String> contents,
			String checkoutUrl, boolean sample, String sampleUrl, String coverUrl) {
	}

	/** A featured product as the storefront shows it; coverUrl is null when there is no cover image. */
	public record StorefrontItem(Long productId, String title, String author, String link, String coverUrl,
			String preview) {
	}

	public record SignupRequest(String email, Boolean consent, String source) {
	}

	@Transactional
	@GetMapping("/products/{productId}")
	public ApiResponse<ProductPage> product(@PathVariable Long productId,
			@RequestParam(required = false) String src) {
		RelayProduct product = publicProduct(productId);
		List<RelaySection> sections = reader.writtenSections(productId);
		boolean sample = reader.channel(productId, "leads") != null && !sections.isEmpty();
		events.record(productId, src, "view");
		return ApiResponse.ok("OK", new ProductPage(
				reader.title(product),
				reader.author(product),
				sections.isEmpty() ? "" : DistributeProductReader.excerpt(sections.get(0).getText(), 280),
				sections.stream().map(RelaySection::getTitle).limit(12).toList(),
				links.buy(linkedChannel(productId, src), reader.checkoutUrl(productId)),
				sample,
				sample ? links.sample(productId) : null,
				coverUrl(productId)));
	}

	@Transactional
	@GetMapping("/products/{productId}/sample.pdf")
	public ResponseEntity<byte[]> sample(@PathVariable Long productId) {
		RelayProduct product = publicProduct(productId);
		List<RelaySection> sections = reader.writtenSections(productId);
		if (reader.channel(productId, "leads") == null || sections.isEmpty()) {
			throw new ResourceNotFoundException("This sample is not available.");
		}
		byte[] pdf = LeadSamplePdf.render(reader.title(product), reader.author(product),
				sections.get(0).getTitle(), DistributeProductReader.excerpt(sections.get(0).getText(), 2200));
		return ResponseEntity.ok()
				.contentType(MediaType.APPLICATION_PDF)
				.header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"sample.pdf\"")
				.body(pdf);
	}

	@Transactional
	@GetMapping("/products/{productId}/cover")
	public ResponseEntity<Resource> cover(@PathVariable Long productId) {
		publicProduct(productId);
		Path cover = reader.cover(productId);
		if (cover == null) {
			throw new ResourceNotFoundException("This cover is not available.");
		}
		return ResponseEntity.ok()
				.contentType(MediaType.IMAGE_PNG)
				.cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePublic())
				.body(new FileSystemResource(cover));
	}

	@PostMapping("/products/{productId}/signup")
	public ApiResponse<Void> signup(@PathVariable Long productId, @RequestBody SignupRequest request) {
		subscribe(productId, request);
		return ApiResponse.ok("Check your email to confirm.", null);
	}

	@Transactional
	@GetMapping("/storefront")
	public ApiResponse<Map<String, Object>> storefront() {
		String week = RelayDiscoveryService.currentWeekKey();
		return ApiResponse.ok("OK", Map.of("week", week,
				"items", discovery.items(week).stream().map(this::storefrontItem).toList()));
	}

	private StorefrontItem storefrontItem(DiscoveryIssueService.Item item) {
		Long id = item.productId();
		List<RelaySection> sections = reader.writtenSections(id);
		return new StorefrontItem(id, item.title(), item.author(), item.link(),
				coverUrl(id),
				sections.isEmpty() ? "" : DistributeProductReader.excerpt(sections.get(0).getText(), 220));
	}

	private String coverUrl(Long productId) {
		return reader.cover(productId) != null ? links.cover(productId) : null;
	}

	@PostMapping("/storefront/subscribe")
	public ApiResponse<Void> subscribeWeekly(@RequestBody SignupRequest request) {
		subscribe(SubscriberService.DISCOVERY, request);
		return ApiResponse.ok("Check your email to confirm.", null);
	}

	@PostMapping("/email/confirm/{token}")
	public ApiResponse<Map<String, Object>> confirm(@PathVariable String token) {
		Long productId = subscribers.confirm(token);
		return ApiResponse.ok("Confirmed", Map.of(
				"productId", productId,
				"sampleUrl", productId == SubscriberService.DISCOVERY ? "" : links.sample(productId)));
	}

	@PostMapping("/email/unsubscribe/{token}")
	public ApiResponse<Void> unsubscribe(@PathVariable String token) {
		subscribers.unsubscribe(token);
		return ApiResponse.ok("Unsubscribed", null);
	}

	private void subscribe(Long productId, SignupRequest request) {
		if (request == null || !Boolean.TRUE.equals(request.consent())) {
			throw new BusinessRuleException("Tick the box to agree to receive the emails.");
		}
		subscribers.signup(productId, request.email(), request.source());
	}

	/** The channel named in the page address, when it has its own checkout link. */
	private RelayChannel linkedChannel(Long productId, String src) {
		return src != null && WhopChannelCheckoutService.CHANNELS.contains(src) ? reader.channel(productId, src) : null;
	}

	private RelayProduct publicProduct(Long productId) {
		if (!reader.isPublic(productId)) {
			throw new ResourceNotFoundException("This page is not available.");
		}
		return products.findById(productId)
				.orElseThrow(() -> new ResourceNotFoundException("This page is not available."));
	}
}
