package com.expnai.relay.features.whop.serviceImpl;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.exception.InvalidSessionException;
import com.expnai.relay.common.exception.ResourceConflictException;
import com.expnai.relay.common.exception.ResourceNotFoundException;
import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.common.web.ApiResponse;
import com.expnai.relay.domain.entity.RelayAuditEvent;
import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.entity.RelayListing;
import com.expnai.relay.domain.entity.RelayPartnership;
import com.expnai.relay.domain.entity.RelayPocket;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelaySection;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayThreadMessage;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.enums.RelayListingStatus;
import com.expnai.relay.domain.enums.RelayProductStage;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.enums.RelayThreadWho;
import com.expnai.relay.domain.repository.RelayAuditEventRepository;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayListingRepository;
import com.expnai.relay.domain.repository.RelayPartnershipRepository;
import com.expnai.relay.domain.repository.RelayPocketRepository;
import com.expnai.relay.domain.repository.RelayProductFileRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelaySectionRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayThreadMessageRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.auth.security.RelayUserPrincipal;
import com.expnai.relay.features.product.dto.response.RelayProductResponse;
import com.expnai.relay.features.product.service.RelayProductService;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.whop.client.WhopApiClient;
import com.expnai.relay.features.whop.client.WhopBuyerOAuthClient;
import com.expnai.relay.features.whop.client.WhopApiClient.WhopAccount;
import com.expnai.relay.features.whop.client.WhopApiClient.WhopPlan;
import com.expnai.relay.features.whop.client.WhopApiClient.WhopProduct;
import com.expnai.relay.features.whop.client.WhopApiClient.WhopProductRequest;
import com.expnai.relay.features.whop.client.WhopApiClient.WhopUploadedFile;
import com.expnai.relay.features.whop.client.WhopApiClient.WhopWebhook;
import com.expnai.relay.features.whop.dto.request.RelayWhopDraftRequest;
import com.expnai.relay.features.whop.dto.request.RelayWhopPublishRequest;
import com.expnai.relay.features.whop.dto.response.RelayWhopAccessLinkSyncResponse;
import com.expnai.relay.features.whop.dto.response.RelayWhopDraftResponse;
import com.expnai.relay.features.whop.service.RelayWhopCommerceReader;
import com.expnai.relay.features.whop.service.RelayWhopService;
import com.expnai.relay.features.whop.service.WhopListingContentBuilder;
import com.expnai.relay.features.whop.service.WhopListingContentBuilder.SamplePreview;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class RelayWhopServiceImpl implements RelayWhopService {

	private static final Logger log = LoggerFactory.getLogger(RelayWhopServiceImpl.class);
	private static final SecureRandom RANDOM = new SecureRandom();
	private static final String SERVICE_ID = RelayWhopCommerceReader.PLATFORM;
	private static final List<String> WEBHOOK_EVENTS = List.of("payment.succeeded");
	private static final BigDecimal DEFAULT_AFFILIATE_PERCENT = BigDecimal.ZERO;
	private static final BigDecimal MAX_AFFILIATE_PERCENT = BigDecimal.valueOf(100);
	private static final long PUBLISH_LOCK_LEASE_SECONDS = 120L;

	private final ConcurrentHashMap<Long, ReentrantLock> inFlightPublishLocks = new ConcurrentHashMap<>();

	private final WhopApiClient whopApiClient;
	private final WhopBuyerOAuthClient whopBuyerOAuthClient;
	private final CredentialEncryptionService credentialEncryptionService;
	private final RelayServiceConnectionRepository connectionRepository;
	private final RelayProductRepository productRepository;
	private final RelayProductFileRepository productFileRepository;
	private final RelayBrandRepository brandRepository;
	private final RelaySectionRepository sectionRepository;
	private final RelayPocketRepository pocketRepository;
	private final RelayWhopProductRepository whopProductRepository;
	private final RelayListingRepository listingRepository;
	private final RelayPartnershipRepository partnershipRepository;
	private final RelayThreadMessageRepository threadMessageRepository;
	private final RelayAuditEventRepository auditEventRepository;
	private final RelayProductService productService;
	private final FileStorageService fileStorageService;
	private final ObjectMapper objectMapper;
	private final TransactionTemplate transactionTemplate;

	@Value("${relay.public-api-url:}")
	private String publicApiUrl;

	@Override
	public void connect(RelayServiceConnection connection, String apiKey) {
		String key = apiKey == null ? "" : apiKey.trim();
		if (key.length() < 8) {
			throw new BusinessRuleException("Paste your Whop API key.");
		}
		String previousKey = decryptQuietly(connection.getEncryptedCredential());
		WhopAccount account = whopApiClient.getCurrentAccount(key);

		String baseUrl = publicBaseUrl();
		if (baseUrl != null) {
			if (connection.getWebhookExternalId() != null && previousKey != null) {
				deleteWebhookQuietly(previousKey, connection.getWebhookExternalId());
			}
			String token = randomToken();
			WhopWebhook webhook = whopApiClient.createWebhook(
					key, baseUrl + "/api/webhooks/whop/" + token, "RelayGuy sales", WEBHOOK_EVENTS);
			connection.setWebhookToken(token);
			connection.setWebhookExternalId(webhook.id());
			connection.setEncryptedWebhookSecret(credentialEncryptionService.encrypt(webhook.secret()));
		}
		else {
			log.warn("RELAY_PUBLIC_API_URL is not set; Whop sales webhook was not registered");
		}

		connection.setEncryptedCredential(credentialEncryptionService.encrypt(key));
		connection.setExternalAccountId(account.id());
		connection.setLabel(account.title() != null ? account.title() : "Connected");
		connection.setStatus(RelayServiceStatus.CONNECTED);
	}

	@Override
	public void disconnect(RelayServiceConnection connection) {
		String key = decryptQuietly(connection.getEncryptedCredential());
		if (key != null && connection.getWebhookExternalId() != null) {
			deleteWebhookQuietly(key, connection.getWebhookExternalId());
		}
		connection.setWebhookToken(null);
		connection.setWebhookExternalId(null);
		connection.setEncryptedWebhookSecret(null);
		connection.setExternalAccountId(null);
	}

	@Override
	public ApiResponse<RelayWhopDraftResponse> getDraft(Long productId) {
		Long userId = currentUserId();
		RelayWhopDraftResponse response = transactionTemplate.execute(status -> buildDraftResponse(userId, productId));
		return ApiResponse.ok("Whop draft loaded", response);
	}

	@Override
	public ApiResponse<RelayWhopDraftResponse> saveDraft(Long productId, RelayWhopDraftRequest request) {
		Long userId = currentUserId();
		RelayWhopDraftResponse response = transactionTemplate.execute(status -> {
			RelayProduct product = productRepository.findByIdAndUserId(productId, userId)
					.orElseThrow(() -> new ResourceNotFoundException("Product not found"));
			RelayWhopProduct whop = whopProductRepository.findByProductId(productId).orElse(null);
			if (whop != null && whop.getCheckoutUrl() != null) {
				throw new BusinessRuleException(
						"This product is already live on Whop. Post-publish editing is not enabled.");
			}

			BigDecimal affiliate = validateAffiliate(request.getAffiliatePercent());
			if (request.getPrice() != null && request.getPrice().compareTo(BigDecimal.ONE) < 0) {
				throw new BusinessRuleException("Price must be at least 1.00.");
			}
			if (request.getCurrency() != null && !request.getCurrency().isBlank()
					&& request.getCurrency().trim().length() != 3) {
				throw new BusinessRuleException("Currency must be a 3-letter code such as USD.");
			}

			List<String> sectionTitles = WhopListingContentBuilder.extractSectionTitles(
					sectionRepository.findByProductIdOrderBySortOrderAscIdAsc(productId));
			if (request.getDescription() != null) {
				WhopListingContentBuilder.validateAndBuildWhopDescription(
						request.getDescription(), sectionTitles, deliveryUrlForLimit(whop));
			}

			RelayListing listing = listingRepository
					.findFirstByProductIdAndPlatformIgnoreCase(productId, SERVICE_ID)
					.orElseGet(RelayListing::new);
			listing.setProduct(product);
			listing.setPlatform(SERVICE_ID);
			listing.setStatus(RelayListingStatus.DRAFT);
			if (request.getTitle() != null) {
				listing.setTitle(clampOptional(request.getTitle(), 80));
			}
			if (request.getHeadline() != null) {
				listing.setHeadline(clampOptional(request.getHeadline(), 80));
			}
			if (request.getDescription() != null) {
				listing.setDescription(clampOptional(request.getDescription(), WhopListingContentBuilder.WHOP_DESCRIPTION_LIMIT));
			}
			if (request.getPrice() != null) {
				listing.setPrice(request.getPrice().setScale(2, RoundingMode.HALF_UP));
			}
			listing.setAffiliateRate(affiliate);
			listing.setAffiliateVerified(null);
			listingRepository.save(listing);

			return buildDraftResponse(userId, productId);
		});
		return ApiResponse.ok("Whop draft saved", response);
	}

	@Override
	public ApiResponse<RelayProductResponse> publish(Long productId, RelayWhopPublishRequest request) {
		Long userId = currentUserId();
		ReentrantLock productLock = inFlightPublishLocks.computeIfAbsent(productId, k -> new ReentrantLock());
		if (!productLock.tryLock()) {
			throw new ResourceConflictException("Publishing to Whop is already in progress for this product.");
		}
		PublishPlan plan = null;
		try {
			try {
				plan = transactionTemplate.execute(status -> prepare(userId, productId, request));
			}
			catch (DataIntegrityViolationException ex) {
				throw new ResourceConflictException("Publishing to Whop is already in progress for this product.");
			}
			if (plan == null) {
				throw new IllegalStateException("Publish preparation returned nothing");
			}
			if (plan.alreadyLive()) {
				syncAccessLinkBestEffort(productId, plan);
				transactionTemplate.executeWithoutResult(status -> ensureDistributeStage(productId));
				return productService.getProduct(productId);
			}

			List<WhopUploadedFile> gallery = uploadGalleryMedia(plan);
			String redirect = publicBaseUrl() + "/api/public/deliveries/" + plan.deliveryToken();
			String descriptionWithFooter = WhopListingContentBuilder.withAccessFooter(plan.whopDescription(), redirect);
			WhopProductRequest productRequest = new WhopProductRequest(
					plan.title(),
					plan.headline(),
					descriptionWithFooter,
					redirect,
					plan.affiliatePercent(),
					gallery,
					plan.accountId());

			String externalProductId = plan.externalProductId();
			String productRoute = null;
			Boolean affiliateVerified;
			if (externalProductId == null) {
				// If an earlier attempt crashed after Whop created the product but before Relay saved
				// externalProductId, adopt the existing Whop product by its unique delivery redirect URL.
				Optional<WhopProduct> adopted = plan.retryingWithoutExternalId()
						? whopApiClient.findExistingProductByRedirectUrl(plan.apiKey(), redirect)
						: Optional.empty();
				if (adopted.isPresent()) {
					externalProductId = adopted.get().id();
					WhopProduct synced = whopApiClient.updateProduct(plan.apiKey(), externalProductId, productRequest);
					productRoute = synced.route() != null && !synced.route().isBlank() ? synced.route() : adopted.get().route();
					affiliateVerified = synced.affiliateVerified();
				}
				else {
					WhopProduct created = whopApiClient.createProduct(plan.apiKey(), productRequest);
					externalProductId = created.id();
					productRoute = created.route();
					affiliateVerified = created.affiliateVerified();
				}
				String savedProductId = externalProductId;
				String savedRoute = normalizeRoute(productRoute);
				Boolean savedVerified = affiliateVerified;
				Long rowId = plan.whopRowId();
				transactionTemplate.executeWithoutResult(status -> {
					RelayWhopProduct row = whopProductRepository.findById(rowId).orElseThrow();
					row.setExternalProductId(savedProductId);
					if (shouldReplaceRoute(row.getProductRoute(), savedRoute)) {
						row.setProductRoute(savedRoute);
					}
					row.setAffiliateVerified(savedVerified);
					row.setLastPublishError(null);
					whopProductRepository.save(row);
				});
			}
			else {
				// Retry after incomplete setup: sync the existing Whop product without creating a duplicate.
				WhopProduct updated = whopApiClient.updateProduct(plan.apiKey(), externalProductId, productRequest);
				String savedRoute = normalizeRoute(updated.route());
				affiliateVerified = updated.affiliateVerified();
				Boolean savedVerified = affiliateVerified;
				Long rowId = plan.whopRowId();
				transactionTemplate.executeWithoutResult(status -> {
					RelayWhopProduct row = whopProductRepository.findById(rowId).orElseThrow();
					if (shouldReplaceRoute(row.getProductRoute(), savedRoute)) {
						row.setProductRoute(savedRoute);
					}
					row.setAffiliateVerified(savedVerified);
					whopProductRepository.save(row);
				});
			}

			// Reuse an existing matching one-time plan if a previous attempt crashed after Whop created it.
			Optional<WhopPlan> existingPlan = (plan.externalProductId() != null || plan.retryingWithoutExternalId())
					? whopApiClient.findExistingOneTimePlan(plan.apiKey(), plan.accountId(), externalProductId, plan.price(), plan.currency())
					: Optional.empty();
			WhopPlan whopPlan = existingPlan.isPresent()
					? existingPlan.get()
					: whopApiClient.createPlan(plan.apiKey(), plan.accountId(), externalProductId, plan.title(), plan.price(), plan.currency());
			PublishPlan finalPlan = plan;
			Boolean finalVerified = affiliateVerified;
			transactionTemplate.executeWithoutResult(status -> complete(finalPlan, whopPlan, finalVerified));
			return productService.getProduct(productId);
		}
		catch (RuntimeException ex) {
			if (plan != null && !plan.alreadyLive()) {
				recordPublishFailureQuietly(plan.whopRowId(), ex.getMessage());
			}
			throw ex;
		}
		finally {
			if (plan != null && !plan.alreadyLive()) {
				releasePublishLockQuietly(plan.whopRowId());
			}
			productLock.unlock();
		}
	}

	@Override
	public ApiResponse<RelayWhopAccessLinkSyncResponse> syncAccessLink(Long productId) {
		Long userId = currentUserId();
		AccessLinkSyncTarget target = transactionTemplate.execute(status -> {
			productRepository.findByIdAndUserId(productId, userId)
					.orElseThrow(() -> new ResourceNotFoundException("Product not found"));
			RelayWhopProduct whop = whopProductRepository.findByProductId(productId).orElse(null);
			if (whop == null
					|| whop.getCheckoutUrl() == null || whop.getCheckoutUrl().isBlank()
					|| whop.getExternalProductId() == null || whop.getExternalProductId().isBlank()) {
				throw new BusinessRuleException("This product isn't live on Whop yet.");
			}
			RelayServiceConnection connection = connectionRepository
					.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
							userId, SERVICE_ID, RelayServiceStatus.CONNECTED)
					.orElseThrow(() -> new BusinessRuleException("Connect Whop first."));
			if (whop.getExternalCompanyId() != null
					&& connection.getExternalAccountId() != null
					&& !whop.getExternalCompanyId().equals(connection.getExternalAccountId())) {
				throw new BusinessRuleException(
						"This product is published under a different Whop account ("
								+ whop.getExternalCompanyId() + ").");
			}
			String apiKey = decryptQuietly(connection.getEncryptedCredential());
			if (apiKey == null) {
				throw new BusinessRuleException("Your Whop connection has no API key. Reconnect Whop in Connections.");
			}
			String deliveryUrl = buildDeliveryUrl(whop.getDeliveryToken());
			if (deliveryUrl == null) {
				throw new BusinessRuleException("Buyer access link is not available for this product yet.");
			}
			return new AccessLinkSyncTarget(apiKey, whop.getExternalProductId(), deliveryUrl);
		});
		if (target == null) {
			throw new IllegalStateException("Access link sync preparation returned nothing");
		}
		syncDescriptionAccessFooter(target.apiKey(), target.externalProductId(), target.deliveryUrl());
		return ApiResponse.ok(
				"Access link synced to Whop listing",
				new RelayWhopAccessLinkSyncResponse(target.deliveryUrl(), true));
	}

	private RelayWhopDraftResponse buildDraftResponse(Long userId, Long productId) {
		RelayProduct product = productRepository.findByIdAndUserId(productId, userId)
				.orElseThrow(() -> new ResourceNotFoundException("Product not found"));
		RelayListing listing = listingRepository.findFirstByProductIdAndPlatformIgnoreCase(productId, SERVICE_ID)
				.orElse(null);
		RelayWhopProduct whop = whopProductRepository.findByProductId(productId).orElse(null);
		RelayBrand brand = brandRepository.findByProductId(productId).orElse(null);
		List<RelaySection> sections = sectionRepository.findByProductIdOrderBySortOrderAscIdAsc(productId);
		RelayPocket pocket = product.getChosenPocket() != null
				? pocketRepository.findById(product.getChosenPocket().getId()).orElse(null)
				: null;

		boolean hasSavedDraft = listing != null;
		boolean isLive = whop != null && whop.getCheckoutUrl() != null;
		boolean incompleteSetup = whop != null && whop.getExternalProductId() != null && whop.getCheckoutUrl() == null;

		String defaultTitle = resolveDefaultTitle(brand, product);
		String defaultHeadline = pocket != null && pocket.getHeadline() != null && !pocket.getHeadline().isBlank()
				? WhopListingContentBuilder.clamp(pocket.getHeadline(), 80)
				: "";
		String defaultDescription = pocket != null && pocket.getProblem() != null && !pocket.getProblem().isBlank()
				? WhopListingContentBuilder.clamp(pocket.getProblem(), 900)
				: "";

		String title = listing != null && listing.getTitle() != null && !listing.getTitle().isBlank()
				? listing.getTitle()
				: defaultTitle;
		String headline = listing != null && listing.getHeadline() != null
				? listing.getHeadline()
				: defaultHeadline;
		String description = listing != null && listing.getDescription() != null
				? listing.getDescription()
				: defaultDescription;
		BigDecimal price = listing != null && listing.getPrice() != null
				? listing.getPrice()
				: extractSuggestedPrice(product);
		BigDecimal affiliate = listing != null && listing.getAffiliateRate() != null
				? listing.getAffiliateRate()
				: (whop != null && whop.getAffiliateRate() != null ? whop.getAffiliateRate() : DEFAULT_AFFILIATE_PERCENT);

		List<String> sectionTitles = WhopListingContentBuilder.extractSectionTitles(sections);
		SamplePreview sample = WhopListingContentBuilder.buildSamplePreview(sections);
		String limitDeliveryUrl = deliveryUrlForLimit(whop);
		String whopDescriptionPreview = WhopListingContentBuilder.buildWhopDescription(
				description, sectionTitles, limitDeliveryUrl);
		int maxIntroLength = WhopListingContentBuilder.maxIntroLengthForSections(sectionTitles, limitDeliveryUrl);
		String deliveryUrl = isLive ? buildDeliveryUrl(whop.getDeliveryToken()) : null;

		String coverKey = resolveSelectedCoverKey(brand);
		boolean coverReadable = coverKey != null && isStoredFileReadable(coverKey);
		String coverImageUrl = coverReadable ? resolveSelectedCoverUrl(productId, brand) : null;
		boolean hasCoverImage = coverImageUrl != null;

		Boolean affiliateVerified = whop != null && whop.getAffiliateVerified() != null
				? whop.getAffiliateVerified()
				: (listing != null ? listing.getAffiliateVerified() : null);

		return new RelayWhopDraftResponse(
				title,
				headline,
				description,
				price,
				"USD",
				affiliate,
				hasSavedDraft,
				isLive,
				whop != null ? whop.getCheckoutUrl() : null,
				deliveryUrl,
				whop != null ? whop.getExternalProductId() : null,
				affiliateVerified,
				incompleteSetup,
				whop != null ? whop.getLastPublishError() : null,
				sectionTitles,
				sample.title(),
				sample.excerpt(),
				sample.note(),
				coverImageUrl,
				hasCoverImage,
				whopDescriptionPreview,
				WhopListingContentBuilder.WHOP_DESCRIPTION_LIMIT,
				maxIntroLength,
				whopBuyerOAuthClient.isConfigured());
	}

	private PublishPlan prepare(Long userId, Long productId, RelayWhopPublishRequest request) {
		RelayProduct product = productRepository.findByIdAndUserId(productId, userId)
				.orElseThrow(() -> new ResourceNotFoundException("Product not found"));
		if (productFileRepository.findByProductIdOrderByIdAsc(productId).isEmpty()) {
			throw new BusinessRuleException("Finish the Ready step first. There are no files to sell yet.");
		}
		RelayServiceConnection connection = connectionRepository
				.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
						userId, SERVICE_ID, RelayServiceStatus.CONNECTED)
				.orElseThrow(() -> new BusinessRuleException("Connect Whop in Connections first."));
		String apiKey = decryptQuietly(connection.getEncryptedCredential());
		if (apiKey == null) {
			throw new BusinessRuleException("Your Whop connection has no API key. Reconnect Whop in Connections.");
		}
		if (publicBaseUrl() == null) {
			throw new BusinessRuleException(
					"Publishing is not configured on this server yet (public API URL is missing).");
		}

		RelayWhopProduct existing = whopProductRepository.findByProductId(productId).orElse(null);
		if (existing != null && existing.getCheckoutUrl() != null) {
			// Guard against account switching pretending an already-live product was transferred.
			if (existing.getExternalCompanyId() != null
					&& connection.getExternalAccountId() != null
					&& !existing.getExternalCompanyId().equals(connection.getExternalAccountId())) {
				throw new BusinessRuleException(
						"This product is already published under a different Whop account ("
								+ existing.getExternalCompanyId()
								+ "). Account migration requires a separate decision.");
			}
			return PublishPlan.live(existing.getId(), apiKey, existing.getExternalProductId(), existing.getDeliveryToken());
		}
		if (existing != null
				&& existing.getExternalProductId() != null
				&& existing.getExternalCompanyId() != null
				&& connection.getExternalAccountId() != null
				&& !existing.getExternalCompanyId().equals(connection.getExternalAccountId())) {
			throw new BusinessRuleException(
					"This product was started under a different Whop account ("
							+ existing.getExternalCompanyId()
							+ "). Reconnect that Whop account or complete an explicit account migration first.");
		}

		if (existing != null
				&& existing.getPublishLockedUntil() != null
				&& existing.getPublishLockedUntil().isAfter(Instant.now())) {
			throw new ResourceConflictException("Publishing to Whop is already in progress for this product.");
		}

		RelayListing savedListing = listingRepository
				.findFirstByProductIdAndPlatformIgnoreCase(productId, SERVICE_ID)
				.orElse(null);
		RelayBrand brand = brandRepository.findByProductId(productId).orElse(null);
		List<RelaySection> sections = sectionRepository.findByProductIdOrderBySortOrderAscIdAsc(productId);
		List<String> sectionTitles = WhopListingContentBuilder.extractSectionTitles(sections);
		SamplePreview sample = WhopListingContentBuilder.buildSamplePreview(sections);

		String title = resolveTitle(request, savedListing, brand, product);
		String headline = resolveHeadline(request, savedListing);
		String rawDescription = resolveDescription(request, savedListing);
		String whopDescription = WhopListingContentBuilder.validateAndBuildWhopDescription(
				rawDescription, sectionTitles, deliveryUrlForLimit(existing));

		if (request.getPrice() == null || request.getPrice().compareTo(BigDecimal.ONE) < 0) {
			throw new BusinessRuleException("Price must be at least 1.00.");
		}
		BigDecimal price = request.getPrice().setScale(2, RoundingMode.HALF_UP);
		String currency = request.getCurrency() == null || request.getCurrency().isBlank()
				? "USD"
				: request.getCurrency().trim().toUpperCase(Locale.ROOT);
		if (currency.length() != 3) {
			throw new BusinessRuleException("Currency must be a 3-letter code such as USD.");
		}

		BigDecimal affiliate = request.getAffiliatePercent() != null
				? validateAffiliate(request.getAffiliatePercent())
				: (savedListing != null && savedListing.getAffiliateRate() != null
						? validateAffiliate(savedListing.getAffiliateRate())
						: DEFAULT_AFFILIATE_PERCENT);

		String coverStorageKey = resolveSelectedCoverKey(brand);
		byte[] templateCoverBytes = null;
		if (coverStorageKey == null || !isStoredFileReadable(coverStorageKey)) {
			coverStorageKey = null;
			templateCoverBytes = decodeTemplateCoverPng(request.getTemplateCoverPng());
			if (templateCoverBytes == null) {
				throw new BusinessRuleException(
						"A cover image is required before publishing to Whop. "
								+ "Pick a cover in Build -> Brand so the Whop listing matches your preview.");
			}
		}

		Instant now = Instant.now();
		Instant lockUntil = now.plusSeconds(PUBLISH_LOCK_LEASE_SECONDS);
		boolean retryingWithoutExternalId = false;
		RelayWhopProduct row = existing;
		if (row == null) {
			row = new RelayWhopProduct();
			row.setProduct(product);
			row.setDeliveryToken(randomToken());
			row.setExternalCompanyId(connection.getExternalAccountId());
			row.setPublishLockedUntil(lockUntil);
			row = whopProductRepository.saveAndFlush(row);
		}
		else {
			int acquired = whopProductRepository.acquirePublishLock(row.getId(), now, lockUntil);
			if (acquired == 0) {
				throw new ResourceConflictException("Publishing to Whop is already in progress for this product.");
			}
			retryingWithoutExternalId = row.getExternalProductId() == null;
		}
		row.setAffiliateRate(affiliate);
		RelayPartnership partnership = partnershipRepository.findFirstByProductId(productId).orElse(null);
		if (partnership != null) {
			row.setPartnerShare(BigDecimal.valueOf(partnership.getSplitPercent()));
		}
		whopProductRepository.save(row);

		// Persist the approved pre-publish draft fields so retries and previews stay consistent.
		RelayListing listing = savedListing != null ? savedListing : new RelayListing();
		listing.setProduct(product);
		listing.setPlatform(SERVICE_ID);
		listing.setTitle(title);
		listing.setHeadline(headline);
		listing.setDescription(rawDescription);
		listing.setPrice(price);
		listing.setAffiliateRate(affiliate);
		if (listing.getStatus() == null) {
			listing.setStatus(RelayListingStatus.DRAFT);
		}
		listingRepository.save(listing);

		return new PublishPlan(
				false,
				retryingWithoutExternalId,
				row.getId(),
				apiKey,
				row.getExternalProductId(),
				row.getDeliveryToken(),
				title,
				headline,
				rawDescription,
				whopDescription,
				price,
				currency,
				affiliate,
				coverStorageKey,
				templateCoverBytes,
				sample,
				connection.getExternalAccountId());
	}

	private List<WhopUploadedFile> uploadGalleryMedia(PublishPlan plan) {
		List<WhopUploadedFile> uploaded = new ArrayList<>();
		if (plan.coverStorageKey() != null && !plan.coverStorageKey().isBlank()) {
			byte[] coverBytes = readStoredBytesRequired(plan.coverStorageKey());
			String mime = detectImageMimeType(plan.coverStorageKey(), coverBytes);
			String ext = "image/jpeg".equals(mime) ? ".jpg" : ("image/webp".equals(mime) ? ".webp" : ".png");
			uploaded.add(whopApiClient.uploadImage(plan.apiKey(), "cover" + ext, mime, coverBytes));
		}
		else if (plan.templateCoverBytes() != null && plan.templateCoverBytes().length > 0) {
			uploaded.add(whopApiClient.uploadImage(plan.apiKey(), "cover.png", "image/png", plan.templateCoverBytes()));
		}
		if (plan.samplePreview() != null && plan.samplePreview().hasContent()) {
			byte[] samplePng = WhopListingContentBuilder.renderSamplePagePng(plan.title(), plan.samplePreview());
			if (samplePng != null && samplePng.length > 0) {
				uploaded.add(whopApiClient.uploadImage(plan.apiKey(), "sample-page.png", "image/png", samplePng));
			}
		}
		return uploaded;
	}

	private void complete(PublishPlan plan, WhopPlan whopPlan, Boolean affiliateVerified) {
		RelayWhopProduct row = whopProductRepository.findById(plan.whopRowId()).orElseThrow();
		RelayProduct product = row.getProduct();
		row.setExternalPlanId(whopPlan.id());
		row.setCheckoutUrl(whopPlan.purchaseUrl());
		row.setAffiliateRate(plan.affiliatePercent());
		row.setAffiliateVerified(affiliateVerified);
		row.setLastPublishError(null);
		row.setPublishLockedUntil(null);
		whopProductRepository.save(row);

		RelayListing listing = listingRepository
				.findFirstByProductIdAndPlatformIgnoreCase(product.getId(), SERVICE_ID)
				.orElseGet(RelayListing::new);
		listing.setProduct(product);
		listing.setPlatform(SERVICE_ID);
		listing.setTitle(plan.title());
		listing.setHeadline(plan.headline());
		listing.setDescription(plan.rawDescription());
		listing.setPrice(plan.price());
		listing.setAffiliateRate(plan.affiliatePercent());
		listing.setAffiliateVerified(affiliateVerified);
		listing.setStatus(RelayListingStatus.LIVE);
		listing.setExternalId(row.getExternalProductId());
		listing.setUrl(whopPlan.purchaseUrl());
		listingRepository.save(listing);

		boolean stageChanged = ensureDistributeStage(product);
		RelayThreadMessage message = new RelayThreadMessage();
		message.setProduct(product);
		message.setWho(RelayThreadWho.RELAY);
		message.setText(stageChanged
				? "Live on Whop. Checkout link: " + whopPlan.purchaseUrl()
						+ ". Next: **Distribute**. RelayGuy runs the channels that bring people; you approve once a week."
				: "Live on Whop. Checkout link: " + whopPlan.purchaseUrl());
		threadMessageRepository.save(message);

		RelayAuditEvent audit = new RelayAuditEvent();
		audit.setUser(product.getUser());
		audit.setProduct(product);
		audit.setAction("WHOP_PUBLISH");
		audit.setDetail("Published to Whop product " + row.getExternalProductId() + " at "
				+ plan.price() + " " + plan.currency() + " (affiliate " + plan.affiliatePercent() + "%)");
		auditEventRepository.save(audit);
	}

	private void recordPublishFailureQuietly(Long whopRowId, String errorMessage) {
		if (whopRowId == null) {
			return;
		}
		try {
			transactionTemplate.executeWithoutResult(status -> whopProductRepository.findById(whopRowId).ifPresent(row -> {
				String clean = errorMessage == null ? "Whop publish failed" : errorMessage.trim();
				if (clean.length() > 500) {
					clean = clean.substring(0, 500) + "…";
				}
				row.setLastPublishError(clean);
				whopProductRepository.save(row);
			}));
		}
		catch (RuntimeException ex) {
			log.warn("Could not persist Whop publish error for row {}", whopRowId);
		}
	}

	private static final int PRODUCT_ROUTE_MAX_LENGTH = 255;

	private static String normalizeRoute(String route) {
		if (route == null || route.isBlank()) {
			return null;
		}
		String trimmed = route.trim();
		while (trimmed.startsWith("/")) {
			trimmed = trimmed.substring(1);
		}
		while (trimmed.endsWith("/")) {
			trimmed = trimmed.substring(0, trimmed.length() - 1);
		}
		if (trimmed.isEmpty() || trimmed.length() > PRODUCT_ROUTE_MAX_LENGTH) {
			return null;
		}
		return trimmed;
	}

	/** True when the stored route is a full "<shop>/<product>" route (or an absolute URL). */
	private static boolean isCompleteRoute(String route) {
		return route != null && !route.isBlank()
				&& (route.contains("/") || route.startsWith("http://") || route.startsWith("https://"));
	}

	/** A stored full route is never overwritten by a bare product slug; a longer incoming route wins. */
	private static boolean shouldReplaceRoute(String stored, String incoming) {
		if (incoming == null) {
			return false;
		}
		if (stored == null || stored.isBlank()) {
			return true;
		}
		if (isCompleteRoute(stored) && !isCompleteRoute(incoming)) {
			return false;
		}
		return true;
	}

	private boolean ensureDistributeStage(Long productId) {
		RelayProduct product = productRepository.findById(productId).orElse(null);
		return product != null && ensureDistributeStage(product);
	}

	private boolean ensureDistributeStage(RelayProduct product) {
		if (product.getStage() == RelayProductStage.DISTRIBUTE) {
			return false;
		}
		product.setStage(RelayProductStage.DISTRIBUTE);
		productRepository.save(product);
		return true;
	}

	private static BigDecimal validateAffiliate(BigDecimal raw) {
		if (raw == null) {
			return DEFAULT_AFFILIATE_PERCENT;
		}
		if (raw.compareTo(BigDecimal.ZERO) < 0 || raw.compareTo(MAX_AFFILIATE_PERCENT) > 0) {
			throw new BusinessRuleException("Affiliate commission must be between 0 and 100.");
		}
		return raw.setScale(2, RoundingMode.HALF_UP);
	}

	private static String resolveDefaultTitle(RelayBrand brand, RelayProduct product) {
		String title = brand != null ? brand.getTitle() : null;
		if (title == null || title.isBlank()) {
			title = product.getName();
		}
		if (title == null || title.isBlank()) {
			title = "RelayGuy product";
		}
		return WhopListingContentBuilder.clamp(title, 80);
	}

	private static String resolveTitle(
			RelayWhopPublishRequest request,
			RelayListing savedListing,
			RelayBrand brand,
			RelayProduct product) {
		String title = request.getTitle();
		if (title == null || title.isBlank()) {
			title = savedListing != null ? savedListing.getTitle() : null;
		}
		if (title == null || title.isBlank()) {
			title = resolveDefaultTitle(brand, product);
		}
		return WhopListingContentBuilder.clamp(title, 80);
	}

	private static String resolveHeadline(RelayWhopPublishRequest request, RelayListing savedListing) {
		String headline = request.getHeadline();
		if (headline == null) {
			headline = savedListing != null ? savedListing.getHeadline() : null;
		}
		return clampOptional(headline, 80);
	}

	private static String resolveDescription(RelayWhopPublishRequest request, RelayListing savedListing) {
		String description = request.getDescription();
		if (description == null) {
			description = savedListing != null ? savedListing.getDescription() : null;
		}
		return clampOptional(description, WhopListingContentBuilder.WHOP_DESCRIPTION_LIMIT);
	}

	private BigDecimal extractSuggestedPrice(RelayProduct product) {
		if (product == null
				|| product.getProductType() == null
				|| product.getTypePriceSuggestionsJson() == null
				|| product.getTypePriceSuggestionsJson().isBlank()) {
			return null;
		}
		try {
			JsonNode root = objectMapper.readTree(product.getTypePriceSuggestionsJson());
			JsonNode entry = root.path(product.getProductType().getCode().toLowerCase(Locale.ROOT));
			JsonNode median = entry.path("median");
			if (median.isNumber() && median.decimalValue().compareTo(BigDecimal.ONE) >= 0) {
				return median.decimalValue().setScale(2, RoundingMode.HALF_UP);
			}
		}
		catch (Exception ignored) {
		}
		return null;
	}

	private String resolveSelectedCoverKey(RelayBrand brand) {
		if (brand == null || brand.getCoverImageKeysJson() == null || brand.getCoverImageKeysJson().isBlank()) {
			return null;
		}
		try {
			List<String> keys = objectMapper.readValue(
					brand.getCoverImageKeysJson(), new TypeReference<List<String>>() {
					});
			if (keys == null || keys.isEmpty()) {
				return null;
			}
			int idx = brand.getCoverVariant() != null ? brand.getCoverVariant() : 0;
			if (idx >= 0 && idx < keys.size() && keys.get(idx) != null && !keys.get(idx).isBlank()) {
				return keys.get(idx);
			}
			for (String key : keys) {
				if (key != null && !key.isBlank()) {
					return key;
				}
			}
		}
		catch (Exception ex) {
			log.warn("Could not parse coverImageKeysJson for Whop publish: {}", ex.getMessage());
		}
		return null;
	}

	private String resolveSelectedCoverUrl(Long productId, RelayBrand brand) {
		if (brand == null || brand.getCoverImageKeysJson() == null || brand.getCoverImageKeysJson().isBlank()) {
			return null;
		}
		try {
			List<String> keys = objectMapper.readValue(
					brand.getCoverImageKeysJson(), new TypeReference<List<String>>() {
					});
			if (keys == null || keys.isEmpty()) {
				return null;
			}
			int idx = brand.getCoverVariant() != null ? brand.getCoverVariant() : 0;
			if (idx >= 0 && idx < keys.size() && keys.get(idx) != null && !keys.get(idx).isBlank()) {
				return "/api/products/" + productId + "/brand/covers/" + idx;
			}
			for (int i = 0; i < keys.size(); i++) {
				if (keys.get(i) != null && !keys.get(i).isBlank()) {
					return "/api/products/" + productId + "/brand/covers/" + i;
				}
			}
		}
		catch (Exception ignored) {
		}
		return null;
	}

	private void releasePublishLockQuietly(Long whopRowId) {
		if (whopRowId == null) {
			return;
		}
		try {
			transactionTemplate.executeWithoutResult(status -> whopProductRepository.findById(whopRowId).ifPresent(row -> {
				if (row.getPublishLockedUntil() != null) {
					row.setPublishLockedUntil(null);
					whopProductRepository.save(row);
				}
			}));
		}
		catch (RuntimeException ex) {
			log.warn("Could not release Whop publish lock for row {}", whopRowId);
		}
	}

	private boolean isStoredFileReadable(String storageKey) {
		if (storageKey == null || storageKey.isBlank() || fileStorageService == null) {
			return false;
		}
		try {
			Path path = fileStorageService.resolvePath(storageKey);
			return path != null && Files.exists(path) && Files.isRegularFile(path) && Files.size(path) > 0;
		}
		catch (Exception ex) {
			return false;
		}
	}

	private byte[] readStoredBytesRequired(String storageKey) {
		if (storageKey == null || storageKey.isBlank() || fileStorageService == null) {
			throw new BusinessRuleException("The selected cover image could not be read from storage.");
		}
		try {
			Path path = fileStorageService.resolvePath(storageKey);
			if (path == null || !Files.exists(path) || !Files.isRegularFile(path)) {
				throw new BusinessRuleException(
						"The selected cover image is missing from storage. Re-select or regenerate the cover before publishing.");
			}
			byte[] bytes = Files.readAllBytes(path);
			if (bytes.length == 0) {
				throw new BusinessRuleException(
						"The selected cover image file is empty. Re-select or regenerate the cover before publishing.");
			}
			return bytes;
		}
		catch (BusinessRuleException ex) {
			throw ex;
		}
		catch (Exception ex) {
			throw new BusinessRuleException(
					"The selected cover image could not be read from storage. Re-select or regenerate the cover before publishing.");
		}
	}

	private static final int MAX_TEMPLATE_COVER_BYTES = 5 * 1024 * 1024;

	/** Decodes the client-rendered template cover; returns null when absent, throws when invalid. */
	private static byte[] decodeTemplateCoverPng(String base64) {
		if (base64 == null || base64.isBlank()) {
			return null;
		}
		String payload = base64.trim();
		int comma = payload.indexOf(',');
		if (payload.startsWith("data:") && comma > 0) {
			payload = payload.substring(comma + 1);
		}
		byte[] bytes;
		try {
			bytes = java.util.Base64.getDecoder().decode(payload);
		}
		catch (IllegalArgumentException ex) {
			throw new BusinessRuleException("The cover image sent with the publish request is not valid base64.");
		}
		boolean isPng = bytes.length > 8
				&& (bytes[0] & 0xFF) == 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G';
		if (!isPng) {
			throw new BusinessRuleException("The cover image sent with the publish request must be a PNG.");
		}
		if (bytes.length > MAX_TEMPLATE_COVER_BYTES) {
			throw new BusinessRuleException("The cover image sent with the publish request is too large.");
		}
		return bytes;
	}

	private static String detectImageMimeType(String filename, byte[] bytes) {
		if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8 && (bytes[2] & 0xFF) == 0xFF) {
			return "image/jpeg";
		}
		if (bytes.length >= 12 && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
				&& bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P') {
			return "image/webp";
		}
		String lower = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
		if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
			return "image/jpeg";
		}
		if (lower.endsWith(".webp")) {
			return "image/webp";
		}
		return "image/png";
	}

	private static String clampOptional(String raw, int maxLen) {
		if (raw == null) {
			return null;
		}
		String trimmed = raw.trim();
		if (trimmed.isEmpty()) {
			return "";
		}
		return trimmed.length() > maxLen ? trimmed.substring(0, maxLen) : trimmed;
	}

	private void syncAccessLinkBestEffort(Long productId, PublishPlan plan) {
		if (plan.apiKey() == null || plan.apiKey().isBlank()
				|| plan.externalProductId() == null || plan.externalProductId().isBlank()) {
			return;
		}
		String deliveryUrl = buildDeliveryUrl(plan.deliveryToken());
		if (deliveryUrl == null) {
			return;
		}
		try {
			syncDescriptionAccessFooter(plan.apiKey(), plan.externalProductId(), deliveryUrl);
		}
		catch (RuntimeException ex) {
			log.warn("Best-effort Whop access link sync failed for product {}: {}", productId, ex.getMessage());
		}
	}

	private void syncDescriptionAccessFooter(String apiKey, String externalProductId, String deliveryUrl) {
		String current = whopApiClient.getProductDescription(apiKey, externalProductId);
		String updated = WhopListingContentBuilder.withAccessFooter(current, deliveryUrl);
		String currentNormalized = current == null
				? ""
				: current.replace("\r\n", "\n").replace("\r", "\n").replaceAll("\n{3,}", "\n\n").trim();
		if (!updated.equals(currentNormalized)) {
			whopApiClient.updateProduct(apiKey, externalProductId, Map.of("description", updated));
		}
	}

	private String buildDeliveryUrl(String deliveryToken) {
		String base = publicBaseUrl();
		if (base == null || deliveryToken == null || deliveryToken.isBlank()) {
			return null;
		}
		return base + "/api/public/deliveries/" + deliveryToken.trim();
	}

	private String deliveryUrlForLimit(RelayWhopProduct whop) {
		if (whop != null && whop.getDeliveryToken() != null && !whop.getDeliveryToken().isBlank()) {
			String real = buildDeliveryUrl(whop.getDeliveryToken());
			if (real != null) {
				return real;
			}
		}
		String base = publicBaseUrl();
		if (base != null) {
			return base + "/api/public/deliveries/" + "0".repeat(48);
		}
		return null;
	}

	private String publicBaseUrl() {
		String url = publicApiUrl == null ? "" : publicApiUrl.trim();
		if (url.isEmpty() || !url.startsWith("http")) {
			return null;
		}
		return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
	}

	private String decryptQuietly(String stored) {
		if (stored == null || stored.isBlank()) {
			return null;
		}
		try {
			String value = credentialEncryptionService.decrypt(stored);
			return value == null || value.isBlank() ? null : value.trim();
		}
		catch (RuntimeException ex) {
			log.warn("Could not decrypt stored Whop credential");
			return null;
		}
	}

	private void deleteWebhookQuietly(String apiKey, String webhookId) {
		try {
			whopApiClient.deleteWebhook(apiKey, webhookId);
		}
		catch (RuntimeException ex) {
			log.warn("Could not remove previous Whop webhook {}: {}", webhookId, ex.getMessage());
		}
	}

	private static String randomToken() {
		byte[] bytes = new byte[24];
		RANDOM.nextBytes(bytes);
		return HexFormat.of().formatHex(bytes);
	}

	private static Long currentUserId() {
		Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		if (authentication == null || !(authentication.getPrincipal() instanceof RelayUserPrincipal principal)) {
			throw new InvalidSessionException("Not authenticated");
		}
		return principal.getId();
	}

	private record AccessLinkSyncTarget(String apiKey, String externalProductId, String deliveryUrl) {
	}

	private record PublishPlan(
			boolean alreadyLive,
			boolean retryingWithoutExternalId,
			Long whopRowId,
			String apiKey,
			String externalProductId,
			String deliveryToken,
			String title,
			String headline,
			String rawDescription,
			String whopDescription,
			BigDecimal price,
			String currency,
			BigDecimal affiliatePercent,
			String coverStorageKey,
			byte[] templateCoverBytes,
			SamplePreview samplePreview,
			String accountId) {

		static PublishPlan live(Long whopRowId, String apiKey, String externalProductId, String deliveryToken) {
			return new PublishPlan(true, false, whopRowId, apiKey, externalProductId, deliveryToken, null, null, null, null, null, null, null, null, null, null, null);
		}
	}
}
