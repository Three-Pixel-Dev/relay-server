package com.expnai.relay.features.product.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationContext;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelaySection;
import com.expnai.relay.domain.enums.RelaySectionStatus;
import com.expnai.relay.domain.repository.RelayCitationRepository;
import com.expnai.relay.domain.repository.RelayPassageRepository;
import com.expnai.relay.domain.repository.RelayPocketRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelaySectionRepository;
import com.expnai.relay.domain.repository.RelaySourceProfileRepository;
import com.expnai.relay.domain.repository.RelaySourceRepository;
import com.expnai.relay.domain.repository.RelayThreadMessageRepository;
import com.expnai.relay.features.ai.ManuscriptLlmService;
import com.expnai.relay.features.product.mapper.RelayProductMapper;
import com.expnai.relay.features.product.serviceImpl.RelayProductServiceImpl;
import com.expnai.relay.features.product.sse.ProductSseHub;
import com.expnai.relay.features.retrieval.PassageRetrievalService;
import com.fasterxml.jackson.databind.ObjectMapper;

class ManuscriptRegenerateRecoveryTest {

	@Test
	void restoreRegenerateStateReturnsAtOnceWhenShuttingDown() {
		RelayProductRepository products = mock(RelayProductRepository.class);
		RelaySectionRepository sections = mock(RelaySectionRepository.class);
		RelayThreadMessageRepository threads = mock(RelayThreadMessageRepository.class);
		ProductSseHub sse = mock(ProductSseHub.class);
		PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
		TransactionTemplate tx = new TransactionTemplate(txManager);

		ManuscriptGenerationWorker worker = new ManuscriptGenerationWorker(
				products,
				mock(RelaySourceRepository.class),
				mock(RelayPassageRepository.class),
				mock(RelaySourceProfileRepository.class),
				mock(RelayPocketRepository.class),
				sections,
				mock(RelayCitationRepository.class),
				threads,
				mock(PassageRetrievalService.class),
				mock(ManuscriptLlmService.class),
				mock(ManuscriptBudgetService.class),
				mock(RelayProductMapper.class),
				sse,
				tx,
				new ObjectMapper());

		worker.onContextClosed(new ContextClosedEvent(mock(ApplicationContext.class)));
		ReflectionTestUtils.invokeMethod(worker, "restoreRegenerateState",
				5L, 10L, "review", "STEP_ERROR", "boom");

		verify(txManager, never()).getTransaction(any());
		verify(products, never()).save(any());
		verify(sections, never()).save(any());
		verify(threads, never()).save(any());
		verify(sse, never()).publish(any(), any(), any(), any(boolean.class));
	}

	@Test
	void regenerateRejectionRestoresStatusSectionAndMessageInRequiresNewTx() {
		RelayProductRepository products = mock(RelayProductRepository.class);
		RelaySectionRepository sections = mock(RelaySectionRepository.class);
		RelayThreadMessageRepository threads = mock(RelayThreadMessageRepository.class);
		PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
		when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
		TransactionTemplate tx = new TransactionTemplate(txManager);

		RelayProduct product = new RelayProduct();
		product.setId(5L);
		product.setStepStatus("running");
		product.setStepProgress("[\"Regenerating...\"]");
		when(products.findById(5L)).thenReturn(Optional.of(product));
		when(products.save(any())).thenAnswer(inv -> inv.getArgument(0));

		RelaySection section = new RelaySection();
		section.setId(10L);
		section.setStatus(RelaySectionStatus.TODO);
		section.setText("Existing section prose.");
		when(sections.findById(10L)).thenReturn(Optional.of(section));
		when(sections.save(any())).thenAnswer(inv -> inv.getArgument(0));

		RelayProductServiceImpl service = new RelayProductServiceImpl(
				products, null, null, null, null, sections, null, null, null, null,
				threads, null, null, null, null, null, null, null, null, null,
				null, null, null, null, null, null, null, null, null, null,
				null, null, tx);

		Runnable rejecting = () -> {
			throw new TaskRejectedException("pool full");
		};
		ReflectionTestUtils.invokeMethod(service, "queueRegenerateOrRestore", 5L, 10L, "review", rejecting);

		ArgumentCaptor<TransactionDefinition> defCaptor = ArgumentCaptor.forClass(TransactionDefinition.class);
		verify(txManager).getTransaction(defCaptor.capture());
		assertEquals(TransactionDefinition.PROPAGATION_REQUIRES_NEW, defCaptor.getValue().getPropagationBehavior());
		assertEquals("review", product.getStepStatus());
		assertEquals(RelaySectionStatus.DONE, section.getStatus());
		verify(threads).save(any());
	}
}
