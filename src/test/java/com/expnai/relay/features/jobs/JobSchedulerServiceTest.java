package com.expnai.relay.features.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Method;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.quartz.CronExpression;
import org.springframework.context.annotation.Bean;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.exception.ResourceNotFoundException;
import com.expnai.relay.domain.entity.RelayScheduledJob;
import com.expnai.relay.domain.entity.RelayScheduledJobRun;
import com.expnai.relay.domain.repository.RelayScheduledJobRepository;
import com.expnai.relay.domain.repository.RelayScheduledJobRunRepository;
import com.expnai.relay.features.jobs.dto.JobUpdateRequest;

/** Runs the real Quartz schedulers with an in-memory stand-in for the two tables. */
class JobSchedulerServiceTest {

	private static final String EVERY_SECOND = "* * * * * ?";
	private static final String NEVER_SOON = "0 0 0 1 1 ? 2099";

	private final Map<String, RelayScheduledJob> rows = new ConcurrentHashMap<>();
	private final BlockingQueue<RelayScheduledJobRun> saved = new LinkedBlockingQueue<>();
	private final RelayScheduledJobRepository settings = mock(RelayScheduledJobRepository.class);
	private final RelayScheduledJobRunRepository runs = mock(RelayScheduledJobRunRepository.class);
	private JobSchedulerService service;

	@BeforeEach
	void tables() {
		when(settings.findByName(anyString())).thenAnswer(call -> Optional.ofNullable(rows.get(call.getArgument(0))));
		when(settings.save(any())).thenAnswer(call -> {
			RelayScheduledJob row = call.getArgument(0);
			rows.put(row.getName(), row);
			return row;
		});
		when(runs.save(any())).thenAnswer(call -> {
			saved.add(call.getArgument(0));
			return call.getArgument(0);
		});
	}

	@AfterEach
	void stop() throws Exception {
		if (service != null) {
			service.stop();
		}
	}

	private void start(ScheduledJob... jobs) throws Exception {
		startIn("", jobs);
	}

	private void startIn(String timezone, ScheduledJob... jobs) throws Exception {
		service = new JobSchedulerService(List.of(jobs), settings, runs, new JobRunListener(runs), true, timezone);
		service.start();
	}

	private RelayScheduledJobRun nextRun() throws InterruptedException {
		RelayScheduledJobRun run = saved.poll(5, TimeUnit.SECONDS);
		assertThat(run).as("a saved run").isNotNull();
		return run;
	}

	@Test
	void aJobRunsOnItsTimeAndKeepsHistory() throws Exception {
		start(new ScheduledJob("a", "A", "g", EVERY_SECOND, () -> { }));

		RelayScheduledJobRun run = nextRun();

		assertThat(run.getJobName()).isEqualTo("a");
		assertThat(run.getStatus()).isEqualTo("SUCCESS");
		assertThat(run.getTriggerType()).isEqualTo("CRON");
		assertThat(rows.get("a").getCronExpression()).isEqualTo(EVERY_SECOND);
	}

	@Test
	void timesAreReadInBangkokUnlessTheSettingSaysOtherwise() throws Exception {
		ScheduledJob nineInTheEvening = new ScheduledJob("a", "A", "g", "0 0 21 * * ?", () -> { });

		startIn("", nineInTheEvening);
		assertThat(service.list().get(0).timezone()).isEqualTo("Asia/Bangkok");
		assertThat(service.list().get(0).nextRunAt().atZone(ZoneOffset.UTC).getHour()).isEqualTo(14);
		service.stop();

		startIn("UTC", nineInTheEvening);
		assertThat(service.list().get(0).nextRunAt().atZone(ZoneOffset.UTC).getHour()).isEqualTo(21);
	}

	@Test
	void aFailedRunIsSavedAndTheJobRunsAgain() throws Exception {
		start(new ScheduledJob("a", "A", "g", EVERY_SECOND, false, () -> {
			throw new IllegalStateException("mailbox is closed");
		}));

		RelayScheduledJobRun first = nextRun();

		assertThat(first.getStatus()).isEqualTo("FAILED");
		assertThat(first.getErrorMessage()).contains("mailbox is closed");
		assertThat(first.getErrorLog()).startsWith("java.lang.IllegalStateException: mailbox is closed");
		assertThat(nextRun().getStatus()).isEqualTo("FAILED");
	}

	@Test
	void aJobStillRunsWhenItsHistoryCannotBeSaved() throws Exception {
		doThrow(new IllegalStateException("database is down")).when(runs).save(any());
		CountDownLatch twice = new CountDownLatch(2);
		start(new ScheduledJob("a", "A", "g", EVERY_SECOND, twice::countDown));

		assertThat(twice.await(5, TimeUnit.SECONDS)).isTrue();
	}

	@Test
	void theDefaultTimeIsUsedWhenTheTableCannotBeRead() throws Exception {
		doThrow(new IllegalStateException("database is down")).when(settings).findByName(anyString());
		CountDownLatch ran = new CountDownLatch(1);
		start(new ScheduledJob("a", "A", "g", EVERY_SECOND, ran::countDown));

		assertThat(ran.await(5, TimeUnit.SECONDS)).isTrue();
	}

	@Test
	void jobsOfOneGroupNeverRunTogether() throws Exception {
		AtomicInteger running = new AtomicInteger();
		AtomicInteger most = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(4);
		Runnable slow = () -> {
			most.accumulateAndGet(running.incrementAndGet(), Math::max);
			sleep(300);
			running.decrementAndGet();
			done.countDown();
		};
		start(new ScheduledJob("a", "A", "g", EVERY_SECOND, slow), new ScheduledJob("b", "B", "g", EVERY_SECOND, slow));

		assertThat(done.await(10, TimeUnit.SECONDS)).isTrue();
		assertThat(most.get()).isEqualTo(1);
	}

	@Test
	void aSwitchedOffJobOnlyRunsByHand() throws Exception {
		start(new ScheduledJob("a", "A", "g", NEVER_SOON, () -> { }));
		assertThat(service.list().get(0).nextRunAt()).isNotNull();

		assertThat(service.update("a", new JobUpdateRequest(null, false)).nextRunAt()).isNull();
		service.runNow("a");

		assertThat(nextRun().getTriggerType()).isEqualTo("MANUAL");
		assertThat(rows.get("a").isActive()).isFalse();
	}

	@Test
	void aNewTimeWorksWithoutARestart() throws Exception {
		start(new ScheduledJob("a", "A", "g", NEVER_SOON, () -> { }));

		service.update("a", new JobUpdateRequest(EVERY_SECOND, null));

		assertThat(nextRun().getTriggerType()).isEqualTo("CRON");
		assertThat(rows.get("a").getCronExpression()).isEqualTo(EVERY_SECOND);
	}

	@Test
	void aSavedTimeWinsOverTheDefault() throws Exception {
		RelayScheduledJob row = new RelayScheduledJob();
		row.setName("a");
		row.setCronExpression(EVERY_SECOND);
		rows.put("a", row);
		start(new ScheduledJob("a", "A", "g", NEVER_SOON, () -> { }));

		nextRun();
	}

	@Test
	void wrongInputIsRefused() throws Exception {
		start(new ScheduledJob("a", "A", "g", NEVER_SOON, () -> { }));

		assertThatThrownBy(() -> service.update("a", new JobUpdateRequest("every day", null)))
				.isInstanceOf(BusinessRuleException.class);
		assertThatThrownBy(() -> service.runNow("other")).isInstanceOf(ResourceNotFoundException.class);
		assertThat(rows.get("a").getCronExpression()).isEqualTo(NEVER_SOON);
	}

	@Test
	void stoppingWaitsForTheRunningJob() throws Exception {
		CountDownLatch started = new CountDownLatch(1);
		CountDownLatch finished = new CountDownLatch(1);
		start(new ScheduledJob("a", "A", "g", NEVER_SOON, () -> {
			started.countDown();
			sleep(700);
			finished.countDown();
		}));
		service.runNow("a");
		assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

		service.stop();

		assertThat(finished.getCount()).isZero();
		assertThat(saved).hasSize(1);
	}

	@Test
	void everyRealJobHasItsOwnNameAndAValidTime() throws Exception {
		ScheduledJobsConfig config = new ScheduledJobsConfig();
		List<Method> beans = Arrays.stream(ScheduledJobsConfig.class.getDeclaredMethods())
				.filter(method -> method.isAnnotationPresent(Bean.class))
				.toList();
		List<String> names = new ArrayList<>();
		for (Method bean : beans) {
			Object[] services = Arrays.stream(bean.getParameterTypes()).map(Mockito::mock).toArray();
			ScheduledJob job = (ScheduledJob) bean.invoke(config, services);
			job.run();
			assertThat(CronExpression.isValidExpression(job.defaultCron())).as(job.name()).isTrue();
			names.add(job.name());
		}

		assertThat(names).hasSize(13).doesNotHaveDuplicates();
	}

	private static void sleep(long millis) {
		try {
			Thread.sleep(millis);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}
}
