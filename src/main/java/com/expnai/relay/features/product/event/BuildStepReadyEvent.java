package com.expnai.relay.features.product.event;

public record BuildStepReadyEvent(Long productId, int step) {
}
