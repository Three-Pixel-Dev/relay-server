package com.expnai.relay.features.distribute.growth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayDistributeJob;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayDistributeJobRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.features.distribute.dto.PostedPinResponse;
import com.fasterxml.jackson.databind.ObjectMapper;

class PinScheduleServicePostedPinsTest {

	private final ObjectMapper mapper = new ObjectMapper();

	private PinScheduleService service(RelayDistributeJobRepository jobRepo, RelayChannelRepository channelRepo,
			RelayProductRepository productRepo, DistributeProductReader reader) {
		return new PinScheduleService(mock(DistributeJobService.class), jobRepo, reader, null, productRepo,
				channelRepo, null, null, null, null, null, null, mapper);
	}

	private RelayProduct product() {
		RelayProduct product = new RelayProduct();
		product.setId(5L);
		product.setName("Guide");
		return product;
	}

	private RelayDistributeJob job(String result, Instant updatedAt) throws Exception {
		RelayDistributeJob job = new RelayDistributeJob();
		job.setResult(result);
		Field updatedAtField = job.getClass().getSuperclass().getDeclaredField("updatedAt");
		updatedAtField.setAccessible(true);
		updatedAtField.set(job, updatedAt);
		return job;
	}

	private RelayChannel channel(String settingsJson) {
		RelayChannel channel = new RelayChannel();
		channel.setChannelType("pinterest");
		channel.setEnabled(false);
		channel.setSettingsJson(settingsJson);
		return channel;
	}

	private DistributeProductReader reader() {
		DistributeProductReader reader = mock(DistributeProductReader.class);
		when(reader.title(any())).thenReturn("Guide");
		return reader;
	}

	private void stubProduct(RelayProductRepository productRepo) {
		when(productRepo.findById(5L)).thenReturn(Optional.of(product()));
	}

	private void stubJobs(RelayDistributeJobRepository jobRepo, List<RelayDistributeJob> jobs) {
		when(jobRepo.findByProductIdAndJobTypeAndStatus(5L, PinScheduleService.JOB, "DONE")).thenReturn(jobs);
	}

	@Test
	void newestFirstSkippedExcludedAndDuplicateKeptOnce() throws Exception {
		RelayDistributeJobRepository jobRepo = mock(RelayDistributeJobRepository.class);
		RelayChannelRepository channelRepo = mock(RelayChannelRepository.class);
		RelayProductRepository productRepo = mock(RelayProductRepository.class);
		DistributeProductReader reader = reader();
		stubProduct(productRepo);
		when(channelRepo.findByProductIdAndChannelTypeIgnoreCase(5L, "pinterest"))
				.thenReturn(Optional.of(channel(mapper.writeValueAsString(Map.of(
						"pinTitles", Map.of("111", "First Tip", "222", "Second Tip"))))));
		stubJobs(jobRepo, List.of(
				job("111", Instant.parse("2026-01-01T10:00:00Z")),
				job("skipped: channel off", Instant.parse("2026-01-03T10:00:00Z")),
				job("222", Instant.parse("2026-01-02T10:00:00Z")),
				job("222", Instant.parse("2026-01-02T10:00:00Z")),
				job("", Instant.parse("2026-01-04T10:00:00Z")),
				job("not-a-pin", Instant.parse("2026-01-05T10:00:00Z")),
				job(null, Instant.parse("2026-01-06T10:00:00Z"))));

		List<PostedPinResponse> pins = service(jobRepo, channelRepo, productRepo, reader).postedPins(5L);

		assertEquals(2, pins.size());
		assertEquals("222", pins.get(0).id());
		assertEquals("Second Tip", pins.get(0).title());
		assertEquals("https://www.pinterest.com/pin/222/", pins.get(0).url());
		assertEquals(Instant.parse("2026-01-02T10:00:00Z"), pins.get(0).postedAt());
		assertEquals("111", pins.get(1).id());
		assertEquals("First Tip", pins.get(1).title());
	}

	@Test
	void missingTitleFallsBackToProductTitle() throws Exception {
		RelayDistributeJobRepository jobRepo = mock(RelayDistributeJobRepository.class);
		RelayChannelRepository channelRepo = mock(RelayChannelRepository.class);
		RelayProductRepository productRepo = mock(RelayProductRepository.class);
		stubProduct(productRepo);
		when(channelRepo.findByProductIdAndChannelTypeIgnoreCase(5L, "pinterest"))
				.thenReturn(Optional.of(channel(mapper.writeValueAsString(Map.of(
						"pinTitles", Map.of("111", "First Tip"))))));
		stubJobs(jobRepo, List.of(job("333", Instant.parse("2026-01-01T10:00:00Z"))));

		List<PostedPinResponse> pins = service(jobRepo, channelRepo, productRepo, reader()).postedPins(5L);

		assertEquals(1, pins.size());
		assertEquals("Guide", pins.get(0).title());
	}

	@Test
	void badSettingsJsonFallsBackToProductTitle() throws Exception {
		RelayDistributeJobRepository jobRepo = mock(RelayDistributeJobRepository.class);
		RelayChannelRepository channelRepo = mock(RelayChannelRepository.class);
		RelayProductRepository productRepo = mock(RelayProductRepository.class);
		stubProduct(productRepo);
		when(channelRepo.findByProductIdAndChannelTypeIgnoreCase(5L, "pinterest"))
				.thenReturn(Optional.of(channel("{not json")));
		stubJobs(jobRepo, List.of(job("444", Instant.parse("2026-01-01T10:00:00Z"))));

		List<PostedPinResponse> pins = service(jobRepo, channelRepo, productRepo, reader()).postedPins(5L);

		assertEquals(1, pins.size());
		assertEquals("Guide", pins.get(0).title());
	}

	@Test
	void channelOffStillReturnsPins() throws Exception {
		RelayDistributeJobRepository jobRepo = mock(RelayDistributeJobRepository.class);
		RelayChannelRepository channelRepo = mock(RelayChannelRepository.class);
		RelayProductRepository productRepo = mock(RelayProductRepository.class);
		stubProduct(productRepo);
		// Channel row exists but is disabled; the enabled-only reader would return null.
		when(channelRepo.findByProductIdAndChannelTypeIgnoreCase(5L, "pinterest"))
				.thenReturn(Optional.of(channel(mapper.writeValueAsString(Map.of(
						"pinTitles", Map.of("555", "Off Channel Tip"))))));
		stubJobs(jobRepo, List.of(job("555", Instant.parse("2026-01-01T10:00:00Z"))));

		List<PostedPinResponse> pins = service(jobRepo, channelRepo, productRepo, reader()).postedPins(5L);

		assertEquals(1, pins.size());
		assertEquals("Off Channel Tip", pins.get(0).title());
	}

	@Test
	void emptyWhenNothingPosted() {
		RelayDistributeJobRepository jobRepo = mock(RelayDistributeJobRepository.class);
		RelayChannelRepository channelRepo = mock(RelayChannelRepository.class);
		RelayProductRepository productRepo = mock(RelayProductRepository.class);
		stubProduct(productRepo);
		when(channelRepo.findByProductIdAndChannelTypeIgnoreCase(5L, "pinterest")).thenReturn(Optional.empty());
		stubJobs(jobRepo, List.of());

		assertEquals(List.of(), service(jobRepo, channelRepo, productRepo, reader()).postedPins(5L));
	}
}
