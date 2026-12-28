package com.expnai.relay.features.product;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelaySection;
import com.expnai.relay.domain.entity.RelaySource;
import com.expnai.relay.domain.enums.RelaySectionStatus;
import com.expnai.relay.domain.enums.RelaySourceStatus;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelaySectionRepository;
import com.expnai.relay.domain.repository.RelaySourceRepository;
import com.expnai.relay.domain.repository.RelayThreadMessageRepository;
class BuildStepRecoveryServiceTest {
 static TransactionTemplate syncTx(){ TransactionTemplate tx=mock(TransactionTemplate.class); when(tx.execute(any())).thenAnswer(inv->((TransactionCallback)inv.getArgument(0)).doInTransaction(null)); doAnswer(inv->{ ((java.util.function.Consumer<TransactionStatus>)inv.getArgument(0)).accept(null); return null; }).when(tx).executeWithoutResult(any()); return tx; }
 RelayProduct running(Long id){ RelayProduct p=new RelayProduct(); p.setId(id); p.setStepStatus("running"); p.setStepProgress("[\"x\"]"); return p; }
 @Test void resetsRunningToTodoWithInterruptedMessage(){
  RelayProductRepository products=mock(RelayProductRepository.class); RelaySourceRepository sources=mock(RelaySourceRepository.class); RelaySectionRepository sections=mock(RelaySectionRepository.class); RelayThreadMessageRepository threads=mock(RelayThreadMessageRepository.class);
  RelayProduct p=running(5L); when(products.findRunningBefore(eq("running"),any())).thenReturn(List.of(p)); when(products.findById(5L)).thenReturn(Optional.of(p)); when(products.save(any())).thenAnswer(inv->inv.getArgument(0));
  when(sections.findByProductIdOrderBySortOrderAscIdAsc(5L)).thenReturn(List.of());
  RelaySource s=new RelaySource(); s.setStatus(RelaySourceStatus.READING); when(sources.findByProductIdOrderByCreatedAtAsc(5L)).thenReturn(List.of(s));
  new BuildStepRecoveryService(products,sources,sections,threads,syncTx()).onApplicationReady();
  assertEquals("todo",p.getStepStatus()); assertNull(p.getStepProgress()); assertEquals("INTERRUPTED",p.getLastErrorCode()); assertTrue(p.getLastErrorMessage().contains("server restarted"));
  assertEquals(RelaySourceStatus.PENDING,s.getStatus()); verify(threads).save(any()); }
 @Test void regenerateSectionRestoresGateWhenOnlyFirstDone(){
  RelayProductRepository products=mock(RelayProductRepository.class); RelaySourceRepository sources=mock(RelaySourceRepository.class); RelaySectionRepository sections=mock(RelaySectionRepository.class); RelayThreadMessageRepository threads=mock(RelayThreadMessageRepository.class);
  RelayProduct p=running(6L); p.setBuildStep(4); when(products.findRunningBefore(eq("running"),any())).thenReturn(List.of(p)); when(products.findById(6L)).thenReturn(Optional.of(p)); when(products.save(any())).thenAnswer(inv->inv.getArgument(0));
  RelaySection done=new RelaySection(); done.setStatus(RelaySectionStatus.DONE); done.setText("first text"); RelaySection todo=new RelaySection(); todo.setStatus(RelaySectionStatus.TODO); RelaySection live=new RelaySection(); live.setStatus(RelaySectionStatus.LIVE);
  when(sections.findByProductIdOrderBySortOrderAscIdAsc(6L)).thenReturn(List.of(done,todo,live)); when(sources.findByProductIdOrderByCreatedAtAsc(6L)).thenReturn(List.of());
  new BuildStepRecoveryService(products,sources,sections,threads,syncTx()).onApplicationReady();
  assertEquals("gate",p.getStepStatus()); assertEquals(RelaySectionStatus.TODO,live.getStatus()); }
 @Test void regenerateSectionRestoresReviewWhenAllOthersDone(){
  RelayProductRepository products=mock(RelayProductRepository.class); RelaySourceRepository sources=mock(RelaySourceRepository.class); RelaySectionRepository sections=mock(RelaySectionRepository.class); RelayThreadMessageRepository threads=mock(RelayThreadMessageRepository.class);
  RelayProduct p=running(7L); p.setBuildStep(4); when(products.findRunningBefore(eq("running"),any())).thenReturn(List.of(p)); when(products.findById(7L)).thenReturn(Optional.of(p)); when(products.save(any())).thenAnswer(inv->inv.getArgument(0));
  RelaySection d1=new RelaySection(); d1.setStatus(RelaySectionStatus.DONE); d1.setText("one"); RelaySection d2=new RelaySection(); d2.setStatus(RelaySectionStatus.DONE); d2.setText("two"); RelaySection live=new RelaySection(); live.setStatus(RelaySectionStatus.LIVE); live.setText("three");
  when(sections.findByProductIdOrderBySortOrderAscIdAsc(7L)).thenReturn(List.of(d1,d2,live)); when(sources.findByProductIdOrderByCreatedAtAsc(7L)).thenReturn(List.of());
  new BuildStepRecoveryService(products,sources,sections,threads,syncTx()).onApplicationReady();
  assertEquals("review",p.getStepStatus()); assertEquals(RelaySectionStatus.DONE,live.getStatus()); assertEquals("three",live.getText());
  assertEquals(BuildStepRecoveryService.REGENERATE_MESSAGE,p.getLastErrorMessage()); }

 @Test void lastSectionUnfinishedResetsToTodo(){
  RelayProductRepository products=mock(RelayProductRepository.class); RelaySourceRepository sources=mock(RelaySourceRepository.class); RelaySectionRepository sections=mock(RelaySectionRepository.class); RelayThreadMessageRepository threads=mock(RelayThreadMessageRepository.class);
  RelayProduct p=running(8L); p.setBuildStep(4); p.setVoiceApproved(true);
  when(products.findRunningBefore(eq("running"),any())).thenReturn(List.of(p)); when(products.findById(8L)).thenReturn(Optional.of(p)); when(products.save(any())).thenAnswer(inv->inv.getArgument(0));
  RelaySection d1=new RelaySection(); d1.setStatus(RelaySectionStatus.DONE); d1.setText("one");
  RelaySection d2=new RelaySection(); d2.setStatus(RelaySectionStatus.DONE); d2.setText("two");
  RelaySection liveEmpty=new RelaySection(); liveEmpty.setStatus(RelaySectionStatus.LIVE); liveEmpty.setText("");
  when(sections.findByProductIdOrderBySortOrderAscIdAsc(8L)).thenReturn(List.of(d1,d2,liveEmpty)); when(sources.findByProductIdOrderByCreatedAtAsc(8L)).thenReturn(List.of());
  new BuildStepRecoveryService(products,sources,sections,threads,syncTx()).onApplicationReady();
  assertEquals("todo",p.getStepStatus()); assertEquals(RelaySectionStatus.TODO,liveEmpty.getStatus());
  assertEquals(BuildStepRecoveryService.INTERRUPTED_MESSAGE,p.getLastErrorMessage()); }

 @Test void regenerateSingleSectionUnapprovedRestoresGateWithTextKept(){
  RelayProductRepository products=mock(RelayProductRepository.class); RelaySourceRepository sources=mock(RelaySourceRepository.class); RelaySectionRepository sections=mock(RelaySectionRepository.class); RelayThreadMessageRepository threads=mock(RelayThreadMessageRepository.class);
  RelayProduct p=running(9L); p.setBuildStep(4); p.setVoiceApproved(false);
  when(products.findRunningBefore(eq("running"),any())).thenReturn(List.of(p)); when(products.findById(9L)).thenReturn(Optional.of(p)); when(products.save(any())).thenAnswer(inv->inv.getArgument(0));
  RelaySection only=new RelaySection(); only.setStatus(RelaySectionStatus.LIVE); only.setText("earlier voice text");
  when(sections.findByProductIdOrderBySortOrderAscIdAsc(9L)).thenReturn(List.of(only)); when(sources.findByProductIdOrderByCreatedAtAsc(9L)).thenReturn(List.of());
  new BuildStepRecoveryService(products,sources,sections,threads,syncTx()).onApplicationReady();
  assertEquals("gate",p.getStepStatus()); assertEquals(RelaySectionStatus.DONE,only.getStatus()); assertEquals("earlier voice text",only.getText());
  assertEquals(BuildStepRecoveryService.REGENERATE_MESSAGE,p.getLastErrorMessage()); }

 @Test void oneFailingProductDoesNotStopOthers(){
  RelayProductRepository products=mock(RelayProductRepository.class); RelaySourceRepository sources=mock(RelaySourceRepository.class); RelaySectionRepository sections=mock(RelaySectionRepository.class); RelayThreadMessageRepository threads=mock(RelayThreadMessageRepository.class);
  RelayProduct bad=running(10L); RelayProduct good=running(11L);
  when(products.findRunningBefore(eq("running"),any())).thenReturn(List.of(bad,good));
  when(products.findById(10L)).thenThrow(new RuntimeException("boom"));
  when(products.findById(11L)).thenReturn(Optional.of(good)); when(products.save(any())).thenAnswer(inv->inv.getArgument(0));
  when(sources.findByProductIdOrderByCreatedAtAsc(11L)).thenReturn(List.of());
  new BuildStepRecoveryService(products,sources,sections,threads,syncTx()).onApplicationReady();
  assertEquals("todo",good.getStepStatus()); }

 @Test void onApplicationReadySwallowsRuntimeException(){
  RelayProductRepository products=mock(RelayProductRepository.class);
  when(products.findRunningBefore(eq("running"),any())).thenThrow(new RuntimeException("db down"));
  BuildStepRecoveryService svc=new BuildStepRecoveryService(products,mock(RelaySourceRepository.class),mock(RelaySectionRepository.class),mock(RelayThreadMessageRepository.class),syncTx());
  assertDoesNotThrow(svc::onApplicationReady); }
}
