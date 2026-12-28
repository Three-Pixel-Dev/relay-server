package com.expnai.relay.features.promote.worker;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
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
import com.expnai.relay.features.promote.render.FlipThroughRenderEngine;
import com.expnai.relay.features.promote.render.PromoteRenderEngineSelector;
import com.expnai.relay.features.promote.service.PromoteMediaSelector;
import com.expnai.relay.features.product.sse.ProductSseHub;
class PromoteRecoveryServiceTest {
 PromoteQueue q; PromoteQueue queue(){ if(q==null) q=mock(PromoteQueue.class); return q; }
 static TransactionTemplate syncTx(){ TransactionTemplate tx=mock(TransactionTemplate.class); when(tx.execute(any())).thenAnswer(inv->((TransactionCallback)inv.getArgument(0)).doInTransaction(null)); doAnswer(inv->{ ((java.util.function.Consumer<TransactionStatus>)inv.getArgument(0)).accept(null); return null; }).when(tx).executeWithoutResult(any()); return tx; }
 RelayPromoAsset video(Long id,Long pid,Long uid){ RelayPromoAsset a=new RelayPromoAsset(); a.setId(id); a.setAssetType(RelayPromoAssetType.VIDEO); a.setStatus(RelayPromoAssetStatus.RUNNING); a.setCreatedBy(uid); RelayProduct p=new RelayProduct(); p.setId(pid); a.setProduct(p); return a; }
 @Test void queuesAllStuckInOrder(){
  RelayPromoAssetRepository assets=mock(RelayPromoAssetRepository.class); PromoteVideoWorker w=mock(PromoteVideoWorker.class); PromotePinWorker pins=mock(PromotePinWorker.class); PromoteRenderEngineSelector sel=mock(PromoteRenderEngineSelector.class);
  when(sel.engineIdFor(anyBoolean())).thenReturn(FlipThroughRenderEngine.ENGINE_ID);
  when(w.isInFlight(anyLong())).thenReturn(false); when(w.tryMarkInFlight(anyLong())).thenReturn(true); when(w.isFirstVideoGate(anyLong(),anyLong())).thenReturn(false);
  when(assets.findRunningByTypeOrderByIdAsc(RelayPromoAssetType.VIDEO,RelayPromoAssetStatus.RUNNING)).thenReturn(List.of(video(11L,5L,7L),video(12L,5L,7L),video(13L,5L,7L))); when(assets.findById(anyLong())).thenAnswer(inv->{ RelayPromoAsset a=new RelayPromoAsset(); a.setId(inv.getArgument(0)); a.setStatus(RelayPromoAssetStatus.RUNNING); a.setCreatedBy(7L); RelayProduct pr=new RelayProduct(); pr.setId(5L); a.setProduct(pr); return Optional.of(a); });
  when(assets.findRunningByTypeOrderByIdAsc(RelayPromoAssetType.IMAGE,RelayPromoAssetStatus.RUNNING)).thenReturn(List.of());
  when(assets.findById(anyLong())).thenAnswer(inv->{ RelayPromoAsset a=new RelayPromoAsset(); a.setId(inv.getArgument(0)); a.setStatus(RelayPromoAssetStatus.RUNNING); a.setCreatedBy(7L); RelayProduct pr=new RelayProduct(); pr.setId(5L); a.setProduct(pr); return Optional.of(a); });
  new PromoteRecoveryService(assets,w,pins,sel,syncTx(),queue()).recover(true);
  ArgumentCaptor<Long> ids=ArgumentCaptor.forClass(Long.class); verify(queue(),times(3)).queueVideo(eq(5L),eq(7L),ids.capture(),eq(false)); assertEquals(List.of(11L,12L,13L),ids.getAllValues()); }
 @Test void skipsInFlightAndFresh(){
  RelayPromoAssetRepository assets=mock(RelayPromoAssetRepository.class); PromoteVideoWorker w=mock(PromoteVideoWorker.class); PromotePinWorker pins=mock(PromotePinWorker.class); PromoteRenderEngineSelector sel=mock(PromoteRenderEngineSelector.class);
  when(sel.engineIdFor(anyBoolean())).thenReturn(FlipThroughRenderEngine.ENGINE_ID);
  RelayPromoAsset inF=video(21L,5L,7L); ReflectionTestUtils.setField(inF, "updatedAt", Instant.now().minusSeconds(3600));
  RelayPromoAsset fresh=video(22L,5L,7L); ReflectionTestUtils.setField(fresh, "updatedAt", Instant.now());
  RelayPromoAsset old=video(23L,5L,7L); ReflectionTestUtils.setField(old, "updatedAt", Instant.now().minusSeconds(3600));
  when(assets.findRunningByTypeOrderByIdAsc(RelayPromoAssetType.VIDEO,RelayPromoAssetStatus.RUNNING)).thenReturn(List.of(inF,fresh,old));
  when(assets.findRunningByTypeOrderByIdAsc(RelayPromoAssetType.IMAGE,RelayPromoAssetStatus.RUNNING)).thenReturn(List.of());
  when(w.isInFlight(21L)).thenReturn(true); when(w.isInFlight(22L)).thenReturn(false); when(w.isInFlight(23L)).thenReturn(false);
  when(w.tryMarkInFlight(23L)).thenReturn(true); when(w.isFirstVideoGate(anyLong(),anyLong())).thenReturn(false); when(assets.findById(23L)).thenAnswer(inv->{ RelayPromoAsset a=new RelayPromoAsset(); a.setId(23L); a.setStatus(RelayPromoAssetStatus.RUNNING); a.setCreatedBy(7L); RelayProduct pr=new RelayProduct(); pr.setId(5L); a.setProduct(pr); return Optional.of(a); });
  new PromoteRecoveryService(assets,w,pins,sel,syncTx(),queue()).recover(false);
  verify(queue(),times(1)).queueVideo(eq(5L),eq(7L),eq(23L),eq(false)); verify(queue(),never()).queueVideo(anyLong(),anyLong(),eq(21L),anyBoolean()); verify(queue(),never()).queueVideo(anyLong(),anyLong(),eq(22L),anyBoolean()); }
 @Test void paidWithProviderIdFails(){
  RelayPromoAssetRepository assets=mock(RelayPromoAssetRepository.class); PromoteVideoWorker w=mock(PromoteVideoWorker.class); PromotePinWorker pins=mock(PromotePinWorker.class); PromoteRenderEngineSelector sel=mock(PromoteRenderEngineSelector.class);
  when(sel.engineIdFor(anyBoolean())).thenReturn("higgsfield");
  RelayPromoAsset a=video(31L,5L,7L); a.setProviderRequestId("req_1"); ReflectionTestUtils.setField(a, "updatedAt", Instant.now().minusSeconds(3600));
  when(assets.findRunningByTypeOrderByIdAsc(RelayPromoAssetType.VIDEO,RelayPromoAssetStatus.RUNNING)).thenReturn(List.of(a));
  when(assets.findRunningByTypeOrderByIdAsc(RelayPromoAssetType.IMAGE,RelayPromoAssetStatus.RUNNING)).thenReturn(List.of());
  when(assets.findById(31L)).thenReturn(Optional.of(a)); when(assets.save(any())).thenAnswer(inv->inv.getArgument(0));
  new PromoteRecoveryService(assets,w,pins,sel,syncTx(),queue()).recover(true);
  verify(queue(),never()).queueVideo(anyLong(),anyLong(),anyLong(),anyBoolean());
  verify(w).failAsset(5L,31L,"The server restarted while this video was being made. Try again."); }
 @Test void gateOnlySingleLive(){
  RelayPromoAssetRepository assets=mock(RelayPromoAssetRepository.class);
  PromoteVideoWorker w=new PromoteVideoWorker(mock(RelayProductRepository.class),assets,mock(RelayThreadMessageRepository.class),mock(PromoteMediaSelector.class),mock(PromoteRenderEngineSelector.class),mock(ProductSseHub.class),syncTx());
  RelayPromoAsset only=video(41L,5L,7L);
  when(assets.findByProductIdAndAssetTypeOrderByIdAsc(5L,RelayPromoAssetType.VIDEO)).thenReturn(List.of(only));
  assertTrue(w.isFirstVideoGate(5L,41L)); assertFalse(w.isFirstVideoGate(5L,42L));
  when(assets.findByProductIdAndAssetTypeOrderByIdAsc(5L,RelayPromoAssetType.VIDEO)).thenReturn(List.of(only,video(43L,5L,7L)));
  assertFalse(w.isFirstVideoGate(5L,41L)); }
 @Test void twoRunsNoDoubleQueue(){
  RelayPromoAssetRepository assets=mock(RelayPromoAssetRepository.class); PromoteVideoWorker w=mock(PromoteVideoWorker.class); PromotePinWorker pins=mock(PromotePinWorker.class); PromoteRenderEngineSelector sel=mock(PromoteRenderEngineSelector.class);
  when(sel.engineIdFor(anyBoolean())).thenReturn(FlipThroughRenderEngine.ENGINE_ID);
  RelayPromoAsset a=video(61L,5L,7L); ReflectionTestUtils.setField(a, "updatedAt", Instant.now().minusSeconds(3600));
  when(assets.findRunningByTypeOrderByIdAsc(RelayPromoAssetType.VIDEO,RelayPromoAssetStatus.RUNNING)).thenReturn(List.of(a));
  when(assets.findRunningByTypeOrderByIdAsc(RelayPromoAssetType.IMAGE,RelayPromoAssetStatus.RUNNING)).thenReturn(List.of());
  when(w.isInFlight(61L)).thenReturn(false,true); when(assets.findById(61L)).thenAnswer(inv->{ RelayPromoAsset fresh=new RelayPromoAsset(); fresh.setId(61L); fresh.setStatus(RelayPromoAssetStatus.RUNNING); fresh.setCreatedBy(7L); RelayProduct pr=new RelayProduct(); pr.setId(5L); fresh.setProduct(pr); return Optional.of(fresh); }); when(w.tryMarkInFlight(61L)).thenReturn(true); when(w.isFirstVideoGate(anyLong(),anyLong())).thenReturn(false);
  PromoteRecoveryService svc=new PromoteRecoveryService(assets,w,pins,sel,syncTx(),queue()); svc.recover(true); svc.recover(true);
  verify(queue(),times(1)).queueVideo(eq(5L),eq(7L),eq(61L),eq(false)); }

 @Test void pinRecoveryQueuesNormalAndRegenerate(){
  RelayPromoAssetRepository assets=mock(RelayPromoAssetRepository.class); PromoteVideoWorker w=mock(PromoteVideoWorker.class); PromotePinWorker pins=mock(PromotePinWorker.class); PromoteRenderEngineSelector sel=mock(PromoteRenderEngineSelector.class);
  RelayPromoAsset marker=new RelayPromoAsset(); marker.setId(71L); marker.setAssetType(RelayPromoAssetType.IMAGE); marker.setStatus(RelayPromoAssetStatus.RUNNING); marker.setCreatedBy(7L); ReflectionTestUtils.setField(marker, "updatedAt", Instant.now().minusSeconds(3600)); RelayProduct prod=new RelayProduct(); prod.setId(5L); marker.setProduct(prod);
  RelayPromoAsset done=new RelayPromoAsset(); done.setId(72L); done.setAssetType(RelayPromoAssetType.IMAGE); done.setStatus(RelayPromoAssetStatus.DONE);
  when(assets.findRunningByTypeOrderByIdAsc(RelayPromoAssetType.VIDEO,RelayPromoAssetStatus.RUNNING)).thenReturn(List.of());
  when(assets.findRunningByTypeOrderByIdAsc(RelayPromoAssetType.IMAGE,RelayPromoAssetStatus.RUNNING)).thenReturn(List.of(marker));
  when(assets.findByProductIdAndAssetTypeOrderByIdAsc(5L,RelayPromoAssetType.IMAGE)).thenReturn(List.of(marker,done));
  when(pins.isInFlight(5L)).thenReturn(false); when(assets.findById(71L)).thenReturn(Optional.of(marker));
  new PromoteRecoveryService(assets,w,pins,sel,syncTx(),queue()).recover(true);
  verify(queue(),times(1)).queuePins(eq(5L),eq(7L),eq(true)); }
 @Test void pinRecoveryAttemptsCapRemovesMarker(){
  RelayPromoAssetRepository assets=mock(RelayPromoAssetRepository.class); PromoteVideoWorker w=mock(PromoteVideoWorker.class); PromotePinWorker pins=mock(PromotePinWorker.class); PromoteRenderEngineSelector sel=mock(PromoteRenderEngineSelector.class);
  RelayPromoAsset marker=new RelayPromoAsset(); marker.setId(81L); marker.setAssetType(RelayPromoAssetType.IMAGE); marker.setStatus(RelayPromoAssetStatus.RUNNING); marker.setCreatedBy(7L); marker.setRenderAttempts(3); ReflectionTestUtils.setField(marker, "updatedAt", Instant.now().minusSeconds(3600)); RelayProduct prod=new RelayProduct(); prod.setId(5L); marker.setProduct(prod);
  when(assets.findRunningByTypeOrderByIdAsc(RelayPromoAssetType.VIDEO,RelayPromoAssetStatus.RUNNING)).thenReturn(List.of());
  when(assets.findRunningByTypeOrderByIdAsc(RelayPromoAssetType.IMAGE,RelayPromoAssetStatus.RUNNING)).thenReturn(List.of(marker));
  when(assets.findByProductIdAndAssetTypeOrderByIdAsc(5L,RelayPromoAssetType.IMAGE)).thenReturn(List.of(marker));
  when(pins.isInFlight(5L)).thenReturn(false); when(assets.findById(81L)).thenReturn(Optional.of(marker));
  new PromoteRecoveryService(assets,w,pins,sel,syncTx(),queue()).recover(true);
  verify(queue(),never()).queuePins(anyLong(),anyLong(),anyBoolean()); verify(pins).failPins(5L); }

 @Test void onApplicationReadySwallowsRuntimeException(){
  RelayPromoAssetRepository assets=mock(RelayPromoAssetRepository.class);
  when(assets.findRunningByTypeOrderByIdAsc(any(),any())).thenThrow(new RuntimeException("db down"));
  PromoteRecoveryService svc=new PromoteRecoveryService(assets,mock(PromoteVideoWorker.class),mock(PromotePinWorker.class),mock(PromoteRenderEngineSelector.class),syncTx(),queue());
  assertDoesNotThrow(svc::onApplicationReady);
 }
}
