package com.expnai.relay.features.product;

import java.lang.management.ManagementFactory;
import java.time.Instant;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelaySection;
import com.expnai.relay.domain.entity.RelaySource;
import com.expnai.relay.domain.entity.RelayThreadMessage;
import com.expnai.relay.domain.enums.RelaySectionStatus;
import com.expnai.relay.domain.enums.RelaySourceStatus;
import com.expnai.relay.domain.enums.RelayThreadWho;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelaySectionRepository;
import com.expnai.relay.domain.repository.RelaySourceRepository;
import com.expnai.relay.domain.repository.RelayThreadMessageRepository;

import lombok.RequiredArgsConstructor;

/** Resets build steps left "running" by a restart; the seller's paid AI key is not re-spent automatically. */
@Service
@RequiredArgsConstructor
public class BuildStepRecoveryService {

	private static final Logger log = LoggerFactory.getLogger(BuildStepRecoveryService.class);
	public static final String REGENERATE_MESSAGE = "The server restarted while a section was being rewritten. The earlier text is kept. Regenerate it again if you want.";
	public static final String INTERRUPTED_MESSAGE =
			"The server restarted while this step was running. Your finished work is saved. Press Try again to continue.";

	private final RelayProductRepository productRepository;
	private final RelaySourceRepository sourceRepository;
	private final RelaySectionRepository sectionRepository;
	private final RelayThreadMessageRepository threadMessageRepository;
	private final TransactionTemplate transactionTemplate;

	@EventListener(ApplicationReadyEvent.class)
	public void onApplicationReady() {
		try {
			Instant startedAt = Instant.ofEpochMilli(ManagementFactory.getRuntimeMXBean().getStartTime());
			List<RelayProduct> stuck = productRepository.findRunningBefore("running", startedAt);
			if (stuck.isEmpty()) {
				return;
			}
			for (RelayProduct product : stuck) {
				reset(product);
			}
			log.info("Build recovery reset {} product(s) left running: {}",
					stuck.size(), stuck.stream().map(RelayProduct::getId).toList());
		}
		catch (RuntimeException ex) {
			log.warn("Build startup recovery failed: {}", ex.getMessage(), ex);
		}
	}

	private void reset(RelayProduct product) {
		try {
			transactionTemplate.executeWithoutResult(status -> {
				RelayProduct fresh = productRepository.findById(product.getId()).orElse(null);
				if (fresh == null || !"running".equals(fresh.getStepStatus())) {
					return;
				}
				String targetStatus;
				String message = INTERRUPTED_MESSAGE;
				if (fresh.getBuildStep() == 4) {
					List<RelaySection> sections = sectionRepository
							.findByProductIdOrderBySortOrderAscIdAsc(fresh.getId());
					boolean allHaveText = !sections.isEmpty()
							&& sections.stream().allMatch(s -> s.getText() != null && !s.getText().isBlank());
					for (RelaySection s : sections) {
						if (s.getText() != null && !s.getText().isBlank()) {
							if (s.getStatus() != RelaySectionStatus.DONE) {
								s.setStatus(RelaySectionStatus.DONE);
								sectionRepository.save(s);
							}
						}
						else if (s.getStatus() != RelaySectionStatus.TODO) {
							s.setStatus(RelaySectionStatus.TODO);
							sectionRepository.save(s);
						}
					}
					if (allHaveText) {
						targetStatus = (!fresh.isVoiceApproved() && sections.size() == 1) ? "gate" : "review";
					}
					else if (!fresh.isVoiceApproved()
							&& !sections.isEmpty()
							&& sections.get(0).getText() != null
							&& !sections.get(0).getText().isBlank()) {
						targetStatus = "gate";
					}
					else {
						targetStatus = "todo";
					}
					if ("gate".equals(targetStatus) || "review".equals(targetStatus)) {
						message = REGENERATE_MESSAGE;
					}
				}
				else {
					targetStatus = "todo";
				}
				fresh.setStepProgress(null);
				fresh.setStepStatus(targetStatus);
				fresh.setLastErrorCode("INTERRUPTED");
				fresh.setLastErrorMessage(message);
				productRepository.save(fresh);
				RelayThreadMessage msg = new RelayThreadMessage();
				msg.setProduct(fresh);
				msg.setWho(RelayThreadWho.RELAY);
				msg.setText(message);
				threadMessageRepository.save(msg);
				for (RelaySource source : sourceRepository.findByProductIdOrderByCreatedAtAsc(fresh.getId())) {
					if (source.getStatus() == RelaySourceStatus.READING
							|| source.getStatus() == RelaySourceStatus.PENDING) {
						source.setStatus(RelaySourceStatus.PENDING);
						source.setErrorMessage(null);
						sourceRepository.save(source);
					}
				}
			});
		}
		catch (RuntimeException ex) {
			log.warn("Build recovery failed for product {}: {}", product.getId(), ex.getMessage());
		}
	}
}
