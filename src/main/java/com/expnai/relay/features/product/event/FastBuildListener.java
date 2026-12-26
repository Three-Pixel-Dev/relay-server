package com.expnai.relay.features.product.event;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.expnai.relay.features.product.service.RelayProductService;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class FastBuildListener {

	private static final Logger log = LoggerFactory.getLogger(FastBuildListener.class);

	private final RelayProductService productService;

	@EventListener
	public void onBuildStepReady(BuildStepReadyEvent event) {
		if (event == null || event.productId() == null) {
			return;
		}
		try {
			productService.continueFastBuild(event.productId());
		}
		catch (Exception ex) {
			log.warn("Fast build continuation failed for product {} step {}: {}",
					event.productId(), event.step(), ex.getMessage(), ex);
		}
	}
}
