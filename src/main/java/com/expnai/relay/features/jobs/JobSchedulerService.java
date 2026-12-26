package com.expnai.relay.features.jobs;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TimeZone;

import org.quartz.CronExpression;
import org.quartz.CronScheduleBuilder;
import org.quartz.JobDataMap;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.quartz.MethodInvokingJobDetailFactoryBean;
import org.springframework.scheduling.quartz.SchedulerFactoryBean;
import org.springframework.stereotype.Service;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.exception.ResourceNotFoundException;
import com.expnai.relay.domain.entity.RelayScheduledJob;
import com.expnai.relay.domain.entity.RelayScheduledJobRun;
import com.expnai.relay.domain.repository.RelayScheduledJobRepository;
import com.expnai.relay.domain.repository.RelayScheduledJobRunRepository;
import com.expnai.relay.features.jobs.dto.JobResponse;
import com.expnai.relay.features.jobs.dto.JobRunResponse;
import com.expnai.relay.features.jobs.dto.JobUpdateRequest;

/**
 * Loads the jobs into Quartz when the app starts: the job list is in code, the times are in the
 * database. Each group gets its own single-thread scheduler.
 */
@Service
public class JobSchedulerService {

	private static final Logger log = LoggerFactory.getLogger(JobSchedulerService.class);
	private static final Duration STOP_WAIT = Duration.ofSeconds(20);
	private static final String DEFAULT_TIMEZONE = "Asia/Bangkok";

	private final Map<String, ScheduledJob> jobs = new LinkedHashMap<>();
	private final Map<String, Scheduler> schedulers = new LinkedHashMap<>();
	private final RelayScheduledJobRepository settings;
	private final RelayScheduledJobRunRepository runs;
	private final JobRunListener listener;
	private final boolean enabled;
	private final ZoneId timezone;

	public JobSchedulerService(
			List<ScheduledJob> jobs,
			RelayScheduledJobRepository settings,
			RelayScheduledJobRunRepository runs,
			JobRunListener listener,
			@Value("${relay.jobs.enabled:true}") boolean enabled,
			@Value("${relay.jobs.timezone:}") String timezone) {
		jobs.stream().sorted(Comparator.comparing(ScheduledJob::name)).forEach(job -> this.jobs.put(job.name(), job));
		this.settings = settings;
		this.runs = runs;
		this.listener = listener;
		this.enabled = enabled;
		this.timezone = ZoneId.of(timezone.isBlank() ? DEFAULT_TIMEZONE : timezone.trim());
	}

	@EventListener(ApplicationReadyEvent.class)
	public synchronized void start() throws Exception {
		if (!enabled) {
			log.warn("Background jobs are off (relay.jobs.enabled=false)");
			return;
		}
		for (ScheduledJob job : jobs.values()) {
			Scheduler scheduler = schedulers.get(job.group());
			if (scheduler == null) {
				scheduler = createScheduler(job.group());
				schedulers.put(job.group(), scheduler);
			}
			scheduler.addJob(jobDetail(job), true);
			applyTrigger(job, loadSetting(job));
		}
		for (Scheduler scheduler : schedulers.values()) {
			scheduler.start();
		}
		log.info("Started {} background jobs in {} groups, timezone {}", jobs.size(), schedulers.size(), timezone);
	}

	/** Starts no new runs, then gives running jobs time to finish before the database closes. */
	@EventListener(ContextClosedEvent.class)
	public synchronized void stop() throws SchedulerException, InterruptedException {
		for (Scheduler scheduler : schedulers.values()) {
			try {
				scheduler.shutdown();
			}
			catch (SchedulerException ex) {
				log.warn("Could not stop a job scheduler: {}", ex.getMessage());
			}
		}
		Instant deadline = Instant.now().plus(STOP_WAIT);
		for (Scheduler scheduler : schedulers.values()) {
			while (!scheduler.getCurrentlyExecutingJobs().isEmpty() && Instant.now().isBefore(deadline)) {
				Thread.sleep(100);
			}
		}
		schedulers.clear();
	}

	public List<JobResponse> list() {
		return jobs.values().stream().map(this::response).toList();
	}

	public List<JobRunResponse> history(String name) {
		return runs.findTop100ByJobNameOrderByStartedAtDesc(requireJob(name).name()).stream()
				.map(JobRunResponse::of)
				.toList();
	}

	/** Starts the job now, also when its schedule is off. It waits for its group's running job. */
	public void runNow(String name) {
		ScheduledJob job = requireJob(name);
		Scheduler scheduler = requireScheduler(job);
		JobDataMap data = new JobDataMap();
		data.put(JobRunListener.TRIGGER_TYPE, "MANUAL");
		try {
			scheduler.triggerJob(key(job), data);
		}
		catch (SchedulerException ex) {
			throw new BusinessRuleException("The job could not be started: " + ex.getMessage());
		}
	}

	public synchronized JobResponse update(String name, JobUpdateRequest request) {
		ScheduledJob job = requireJob(name);
		requireScheduler(job);
		RelayScheduledJob setting = settings.findByName(name).orElseGet(() -> defaultSetting(job));
		if (request.cronExpression() != null) {
			String cron = request.cronExpression().trim();
			if (!CronExpression.isValidExpression(cron)) {
				throw new BusinessRuleException("This is not a valid Quartz cron expression.");
			}
			setting.setCronExpression(cron);
		}
		if (request.active() != null) {
			setting.setActive(request.active());
		}
		RelayScheduledJob saved = settings.save(setting);
		try {
			applyTrigger(job, saved);
		}
		catch (SchedulerException ex) {
			throw new BusinessRuleException("The job could not be scheduled: " + ex.getMessage());
		}
		return response(job);
	}

	/** The saved time, added on first start. A database problem must not stop the job from running. */
	private RelayScheduledJob loadSetting(ScheduledJob job) {
		try {
			RelayScheduledJob setting = settings.findByName(job.name())
					.orElseGet(() -> settings.save(defaultSetting(job)));
			if (CronExpression.isValidExpression(setting.getCronExpression())) {
				return setting;
			}
			log.error("Job {} has an invalid cron '{}', using the default", job.name(), setting.getCronExpression());
		}
		catch (RuntimeException ex) {
			log.error("Could not load the time of job {}, using the default", job.name(), ex);
		}
		return defaultSetting(job);
	}

	private static RelayScheduledJob defaultSetting(ScheduledJob job) {
		RelayScheduledJob setting = new RelayScheduledJob();
		setting.setName(job.name());
		setting.setCronExpression(job.defaultCron());
		return setting;
	}

	private void applyTrigger(ScheduledJob job, RelayScheduledJob setting) throws SchedulerException {
		Scheduler scheduler = schedulers.get(job.group());
		scheduler.unscheduleJob(triggerKey(job));
		if (!setting.isActive()) {
			return;
		}
		Trigger trigger = TriggerBuilder.newTrigger()
				.withIdentity(triggerKey(job))
				.forJob(key(job))
				// Runs missed behind a slow job are made up once, not one by one.
				.withSchedule(CronScheduleBuilder.cronSchedule(setting.getCronExpression())
						.inTimeZone(TimeZone.getTimeZone(timezone))
						.withMisfireHandlingInstructionFireAndProceed())
				.build();
		scheduler.scheduleJob(trigger);
	}

	private Scheduler createScheduler(String group) throws Exception {
		Properties quartz = new Properties();
		quartz.put(SchedulerFactoryBean.PROP_THREAD_COUNT, "1");
		SchedulerFactoryBean factory = new SchedulerFactoryBean();
		factory.setSchedulerName("relay-jobs-" + group);
		factory.setQuartzProperties(quartz);
		factory.setGlobalJobListeners(listener);
		factory.afterPropertiesSet();
		return factory.getScheduler();
	}

	private static JobDetail jobDetail(ScheduledJob job) throws Exception {
		MethodInvokingJobDetailFactoryBean factory = new MethodInvokingJobDetailFactoryBean();
		factory.setName(job.name());
		factory.setGroup(job.group());
		factory.setTargetObject(job);
		factory.setTargetMethod("run");
		factory.setConcurrent(false);
		factory.afterPropertiesSet();
		JobDetail detail = factory.getObject();
		if (!job.saveRuns()) {
			detail.getJobDataMap().put(JobRunListener.FAILURES_ONLY, true);
		}
		return detail;
	}

	private JobResponse response(ScheduledJob job) {
		RelayScheduledJob setting = settings.findByName(job.name()).orElseGet(() -> defaultSetting(job));
		RelayScheduledJobRun last = runs.findFirstByJobNameOrderByStartedAtDesc(job.name()).orElse(null);
		Scheduler scheduler = schedulers.get(job.group());
		boolean running = false;
		Trigger trigger = null;
		if (scheduler != null) {
			try {
				running = scheduler.getCurrentlyExecutingJobs().stream()
						.anyMatch(context -> context.getJobDetail().getKey().equals(key(job)));
				trigger = scheduler.getTrigger(triggerKey(job));
			}
			catch (SchedulerException ex) {
				log.warn("Could not read the state of job {}: {}", job.name(), ex.getMessage());
			}
		}
		return new JobResponse(job.name(), job.title(), job.group(), setting.getCronExpression(), timezone.getId(),
				setting.isActive(), running,
				trigger != null && trigger.getNextFireTime() != null ? trigger.getNextFireTime().toInstant() : null,
				last != null ? JobRunResponse.of(last) : null);
	}

	private ScheduledJob requireJob(String name) {
		ScheduledJob job = jobs.get(name);
		if (job == null) {
			throw new ResourceNotFoundException("Job not found");
		}
		return job;
	}

	private Scheduler requireScheduler(ScheduledJob job) {
		Scheduler scheduler = schedulers.get(job.group());
		if (scheduler == null) {
			throw new BusinessRuleException("Background jobs are off on this server.");
		}
		return scheduler;
	}

	private static JobKey key(ScheduledJob job) {
		return JobKey.jobKey(job.name(), job.group());
	}

	private static TriggerKey triggerKey(ScheduledJob job) {
		return TriggerKey.triggerKey(job.name(), job.group());
	}
}
