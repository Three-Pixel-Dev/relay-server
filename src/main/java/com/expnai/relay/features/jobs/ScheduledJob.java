package com.expnai.relay.features.jobs;

import org.quartz.JobExecutionException;

/**
 * Background work that runs on a schedule.
 *
 * @param name        fixed key, also the name in the database
 * @param title       what an admin reads
 * @param group       jobs of one group share a single thread, so they never run at the same time
 * @param defaultCron Quartz cron in the jobs timezone, used until the database says otherwise
 * @param saveRuns    false keeps only failed runs in the history
 */
public record ScheduledJob(String name, String title, String group, String defaultCron, boolean saveRuns, Runnable work) {

	public ScheduledJob(String name, String title, String group, String defaultCron, Runnable work) {
		this(name, title, group, defaultCron, true, work);
	}

	/** Called by Quartz. Other exception types would make it log every failure twice. */
	public void run() throws JobExecutionException {
		try {
			work.run();
		}
		catch (RuntimeException ex) {
			throw new JobExecutionException(ex);
		}
	}
}
