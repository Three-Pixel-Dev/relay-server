package com.expnai.relay.features.subscription.payment;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import com.expnai.relay.common.exception.BusinessRuleException;

/**
 * Selects Stripe or Paddle checkout strategies.
 * <p>
 * Env:
 * <ul>
 *   <li>{@code RELAY_PAYMENT_PROVIDER} — default provider when the client omits override</li>
 *   <li>{@code RELAY_PAYMENT_PROVIDERS} — optional comma list of enabled providers; when empty,
 *       any provider with credentials present is enabled</li>
 * </ul>
 * The Connections modal can still choose any enabled provider even when the default is the other.
 */
@Component
public class RelayPaymentProviderFactory {

	private final Map<RelayPaymentProvider, RelayPaymentCheckoutStrategy> strategies;
	private final RelayPaymentProvider defaultProvider;
	private final List<RelayPaymentProvider> configuredAllowList;

	public RelayPaymentProviderFactory(
			List<RelayPaymentCheckoutStrategy> strategyList,
			@Value("${relay.payment.provider:stripe}") String defaultProviderRaw,
			@Value("${relay.payment.providers:}") String enabledProvidersRaw) {
		this.strategies = new EnumMap<>(RelayPaymentProvider.class);
		for (RelayPaymentCheckoutStrategy strategy : strategyList) {
			this.strategies.put(strategy.provider(), strategy);
		}
		RelayPaymentProvider parsedDefault = RelayPaymentProvider.fromClient(
				StringUtils.hasText(defaultProviderRaw) ? defaultProviderRaw : "stripe");
		this.defaultProvider = parsedDefault != null ? parsedDefault : RelayPaymentProvider.STRIPE;
		this.configuredAllowList = parseAllowList(enabledProvidersRaw);
	}

	public RelayPaymentProvider defaultProvider() {
		return defaultProvider;
	}

	public List<String> enabledProviderNames() {
		return enabledProviders().stream().map(RelayPaymentProvider::wireName).toList();
	}

	public List<RelayPaymentProvider> enabledProviders() {
		List<RelayPaymentProvider> enabled = new ArrayList<>();
		for (RelayPaymentProvider provider : RelayPaymentProvider.values()) {
			if (isEnabled(provider)) {
				enabled.add(provider);
			}
		}
		return enabled;
	}

	public boolean isEnabled(RelayPaymentProvider provider) {
		RelayPaymentCheckoutStrategy strategy = strategies.get(provider);
		if (strategy == null || !strategy.isConfigured()) {
			return false;
		}
		if (configuredAllowList.isEmpty()) {
			return true;
		}
		return configuredAllowList.contains(provider);
	}

	public boolean anyConfigured() {
		return !enabledProviders().isEmpty();
	}

	/**
	 * Resolve strategy for checkout. Client {@code provider} override wins when that provider is enabled.
	 */
	public RelayPaymentCheckoutStrategy resolve(String clientProviderOverride) {
		RelayPaymentProvider requested = RelayPaymentProvider.fromClient(clientProviderOverride);
		RelayPaymentProvider chosen = requested != null ? requested : defaultProvider;
		if (!isEnabled(chosen)) {
			if (requested != null) {
				throw new BusinessRuleException(
						"Payment provider '" + chosen.wireName() + "' is not enabled. Enabled: "
								+ enabledProviderNames());
			}
			// Default not available — fall back to first enabled.
			List<RelayPaymentProvider> enabled = enabledProviders();
			if (enabled.isEmpty()) {
				throw new BusinessRuleException(
						"No payment provider is configured. Set Stripe and/or Paddle credentials.");
			}
			chosen = enabled.getFirst();
		}
		return strategies.get(chosen);
	}

	public RelayPaymentCheckoutStrategy require(RelayPaymentProvider provider) {
		RelayPaymentCheckoutStrategy strategy = strategies.get(provider);
		if (strategy == null) {
			throw new BusinessRuleException("Payment provider not registered: " + provider);
		}
		if (!isEnabled(provider)) {
			throw new BusinessRuleException("Payment provider not enabled: " + provider.wireName());
		}
		return strategy;
	}

	private static List<RelayPaymentProvider> parseAllowList(String raw) {
		List<RelayPaymentProvider> list = new ArrayList<>();
		if (!StringUtils.hasText(raw)) {
			return list;
		}
		for (String part : raw.split(",")) {
			if (!StringUtils.hasText(part)) {
				continue;
			}
			RelayPaymentProvider provider = RelayPaymentProvider.fromClient(part.trim().toLowerCase(Locale.ROOT));
			if (provider != null && !list.contains(provider)) {
				list.add(provider);
			}
		}
		return list;
	}
}
