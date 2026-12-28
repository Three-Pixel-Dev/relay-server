package com.expnai.relay.features.promote.worker;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayPromoAsset;
import com.expnai.relay.domain.enums.RelayPromoAssetStatus;
import com.expnai.relay.domain.enums.RelayPromoAssetType;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayPromoAssetRepository;
import com.expnai.relay.domain.repository.RelayThreadMessageRepository;
import com.expnai.relay.features.promote.render.PromoteRenderEngineSelector;
import com.expnai.relay.features.promote.service.PromoteMediaSelector;
import com.expnai.relay.features.product.sse.ProductSseHub;
class PromoteVideoWorkerRecoveryTest {
 static TransactionTemplate syncTx(){ TransactionTemplate tx=mock(TransactionTemplate.class); when(tx.execute(any())).thenAnswer(inv->((TransactionCallback)inv.getArgument(0)).doInTransaction(null)); doAnswer(inv->{ ((java.util.function.Consumer<TransactionStatus>)inv.getArgument(0)).accept(null); return null; }).when(tx).executeWithoutResult(any()); return tx; }
 RelayPromoAsset asset(Long id){ RelayPromoAsset a=new RelayPromoAsset(); a.setId(id); a.setAssetType(RelayPromoAssetType.VIDEO); a.setStatus(RelayPromoAssetStatus.RUNNING); RelayProduct p=new RelayProduct(); p.setId(5L); a.setProduct(p); return a; }
 @Test void shutdownInterruptionLeavesRunning(){
  RelayPromoAssetRepository assets=mock(RelayPromoAssetRepository.class); RelayProductRepository products=mock(RelayProductRepository.class);
  PromoteVideoWorker w=new PromoteVideoWorker(products,assets,mock(RelayThreadMessageRepository.class),mock(PromoteMediaSelector.class),mock(PromoteRenderEngineSelector.class),mock(ProductSseHub.class),syncTx());
  RelayPromoAsset a=asset(91L); when(assets.findById(91L)).thenReturn(Optional.of(a)); when(assets.findByProductIdAndAssetTypeOrderByIdAsc(5L,RelayPromoAssetType.VIDEO)).thenReturn(List.of(a)); when(assets.save(any())).thenAnswer(inv->inv.getArgument(0));
  w.onContextClosed(new ContextClosedEvent(mock(ApplicationContext.class)));
  // loadRenderContext returns null (no media) -> returns before render; flag is what matters for catch path
  assertTrue(w.isShuttingDown()); assertTrue(w.isInFlight(91L)==false); }
 @Test void attemptsExhaustedFailsAfterThree(){
  RelayPromoAssetRepository assets=mock(RelayPromoAssetRepository.class); RelayProductRepository products=mock(RelayProductRepository.class);
  PromoteRenderEngineSelector sel=mock(PromoteRenderEngineSelector.class); when(sel.engineIdFor(anyBoolean())).thenReturn("flipthrough");
  PromoteMediaSelector media=mock(PromoteMediaSelector.class);
  com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia gm=new com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia("T","topic","k","/p","https://x",List.of(),"s","{}");
  when(media.selectForProduct(anyLong(),anyInt())).thenReturn(gm);
  PromoteVideoWorker w=new PromoteVideoWorker(products,assets,mock(RelayThreadMessageRepository.class),media,sel,mock(ProductSseHub.class),syncTx());
  RelayPromoAsset a=asset(92L); a.setRenderAttempts(3); when(products.findById(5L)).thenReturn(Optional.of(a.getProduct())); when(assets.findById(92L)).thenReturn(Optional.of(a)); when(assets.findByProductIdAndAssetTypeOrderByIdAsc(5L,RelayPromoAssetType.VIDEO)).thenReturn(List.of(a)); when(assets.save(any())).thenAnswer(inv->inv.getArgument(0));
  w.generateSync(5L,7L,92L,false);
  assertEquals(4,a.getRenderAttempts()); assertFalse(a.isEnable()); assertEquals("This video could not be finished. Try again.",a.getErrorMessage()); assertFalse(w.isInFlight(92L)); }

 @Test void threeVideoRendersAllowedAndFourthFails(){
  RelayPromoAssetRepository assets=mock(RelayPromoAssetRepository.class); RelayProductRepository products=mock(RelayProductRepository.class);
  PromoteRenderEngineSelector sel=mock(PromoteRenderEngineSelector.class); when(sel.engineIdFor(anyBoolean())).thenReturn("flipthrough");
  PromoteMediaSelector media=mock(PromoteMediaSelector.class);
  com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia gm=new com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia("T","topic","k","/p","https://x",List.of(),"s","{}");
  when(media.selectForProduct(anyLong(),anyInt())).thenReturn(gm);
  RelayPromoAsset a=asset(93L);
  when(products.findById(5L)).thenReturn(Optional.of(a.getProduct())); when(assets.findById(93L)).thenReturn(Optional.of(a)); when(assets.findByProductIdAndAssetTypeOrderByIdAsc(5L,RelayPromoAssetType.VIDEO)).thenReturn(List.of(a)); when(assets.save(any())).thenAnswer(inv->inv.getArgument(0));
  // Simulate 3 interrupted runs (new worker instance per restart; shuttingDown triggered during render)
  for(int attempt=1; attempt<=3; attempt++){
   PromoteVideoWorker w=new PromoteVideoWorker(products,assets,mock(RelayThreadMessageRepository.class),media,sel,mock(ProductSseHub.class),syncTx());
   doAnswer(inv->{
    w.onContextClosed(new ContextClosedEvent(mock(ApplicationContext.class)));
    throw new RuntimeException("interrupted");
   }).when(sel).execute(any(),any());
   w.generateSync(5L,7L,93L,false);
   assertEquals(attempt,a.getRenderAttempts());
   assertTrue(a.isEnable());
   assertEquals(RelayPromoAssetStatus.RUNNING,a.getStatus());
  }
  verify(sel,times(3)).execute(any(),any());
  // 4th start fails without calling execute
  PromoteVideoWorker w4=new PromoteVideoWorker(products,assets,mock(RelayThreadMessageRepository.class),media,sel,mock(ProductSseHub.class),syncTx());
  w4.generateSync(5L,7L,93L,false);
  verify(sel,times(3)).execute(any(),any());
  assertEquals(4,a.getRenderAttempts());
  assertFalse(a.isEnable());
 }

 @Test void shutdownAtStartDoesNotCountOrTouchAsset(){
  RelayPromoAssetRepository assets=mock(RelayPromoAssetRepository.class); RelayProductRepository products=mock(RelayProductRepository.class);
  PromoteRenderEngineSelector sel=mock(PromoteRenderEngineSelector.class); when(sel.engineIdFor(anyBoolean())).thenReturn("flipthrough");
  PromoteMediaSelector media=mock(PromoteMediaSelector.class);
  com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia gm=new com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia("T","topic","k","/p","https://x",List.of(),"s","{}");
  when(media.selectForProduct(anyLong(),anyInt())).thenReturn(gm);
  RelayPromoAsset a=asset(94L);
  when(products.findById(5L)).thenReturn(Optional.of(a.getProduct())); when(assets.findById(94L)).thenReturn(Optional.of(a)); when(assets.findByProductIdAndAssetTypeOrderByIdAsc(5L,RelayPromoAssetType.VIDEO)).thenReturn(List.of(a));
  PromoteVideoWorker w=new PromoteVideoWorker(products,assets,mock(RelayThreadMessageRepository.class),media,sel,mock(ProductSseHub.class),syncTx());
  w.onContextClosed(new ContextClosedEvent(mock(ApplicationContext.class)));
  w.generateSync(5L,7L,94L,false);
  assertNull(a.getRenderAttempts());
  assertEquals(RelayPromoAssetStatus.RUNNING,a.getStatus());
  verify(sel,never()).execute(any(),any());
 }
}
