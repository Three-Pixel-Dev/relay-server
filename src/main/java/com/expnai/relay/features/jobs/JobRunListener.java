package com.expnai.relay.features.jobs;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;

import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.quartz.listeners.JobListenerSupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.stereotype.Component;

import com.expnai.relay.domain.entity.RelayScheduledJobRun;
import com.expnai.relay.domain.repository.RelayScheduledJobRunRepository;

import lombok.RequiredArgsConstructor;

/** Saves how each run went. */
@Component
@RequiredArgsConstructor
public class JobRunListener extends JobListenerSupport {

	static final String TRIGGER_TYPE = "triggerType";
	static final String FAILURES_ONLY = "failuresOnly";

	private static final int MAX_STACK_TRACE = 4000;

	private static final Logger log = LoggerFactory.getLogger(JobRunListener.class);

	private final RelayScheduledJobRunRepository runs;

	@Override
	public String getName() {
		return "relay-job-run-listener";
	}

	/** Must not throw: Quartz would leave the trigger blocked and the job would never run again. */
	@Override
	public void jobWasExecuted(JobExecutionContext context, JobExecutionException failure) {
		String name = context.getJobDetail().getKey().getName();
		if (failure == null && context.getMergedJobDataMap().containsKey(FAILURES_ONLY)) {
			return;
		}
		try {
			RelayScheduledJobRun run = new RelayScheduledJobRun();
			run.setJobName(name);
			run.setStartedAt(context.getFireTime().toInstant());
			run.setEndedAt(Instant.now());
			run.setStatus(failure == null ? "SUCCESS" : "FAILED");
			run.setTriggerType(context.getMergedJobDataMap().containsKey(TRIGGER_TYPE)
					? context.getMergedJobDataMap().getString(TRIGGER_TYPE)
					: "CRON");
			if (failure != null) {
				Throwable cause = NestedExceptionUtils.getMostSpecificCause(failure);
				run.setErrorMessage(cause.toString());
				run.setErrorLog(stackTrace(cause));
				log.warn("Job {} failed: {}", name, cause.toString());
			}
			runs.save(run);
		}
		catch (RuntimeException ex) {
			log.warn("Could not save the run of job {}: {}", name, ex.getMessage());
		}
	}

	private static String stackTrace(Throwable cause) {
		StringWriter text = new StringWriter();
		cause.printStackTrace(new PrintWriter(text));
		String full = text.toString();
		return full.length() <= MAX_STACK_TRACE ? full : full.substring(0, MAX_STACK_TRACE);
	}
}
