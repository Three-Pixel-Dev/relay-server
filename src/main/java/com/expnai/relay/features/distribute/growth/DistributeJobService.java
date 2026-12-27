package com.expnai.relay.features.distribute.growth;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.domain.entity.RelayDistributeJob;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.repository.RelayDistributeJobRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.features.subscription.service.SubscriptionAccessService;

/**
 * Runs due jobs. A job is taken before it runs and a crashed one is left as RUNNING, so an email or
 * pin is never sent twice.
 */
@Service
public class DistributeJobService {

	private static final Logger log = LoggerFactory.getLogger(DistributeJobService.class);
	private static final int MAX_ATTEMPTS = 3;

	private final RelayDistributeJobRepository jobs;
	private final ObjectProvider<DistributeJobHandler> handlers;
	private final TransactionTemplate transactions;
	private final RelayProductRepository products;
	private final SubscriptionAccessService subscriptionAccess;

	@Value("${relay.distribute.jobs-enabled:true}")
	private boolean enabled;

	public DistributeJobService(
			RelayDistributeJobRepository jobs,
			ObjectProvider<DistributeJobHandler> handlers,
			TransactionTemplate transactions,
			RelayProductRepository products,
			SubscriptionAccessService subscriptionAccess) {
		this.jobs = jobs;
		this.handlers = handlers;
		this.transactions = transactions;
		this.products = products;
		this.subscriptionAccess = subscriptionAccess;
	}

	/** Adds a job unless one with the same key already exists. */
	public void schedule(Long productId, String jobType, Long subscriberId, Instant dueAt, String dedupeKey,
			String data) {
		if (jobs.existsByDedupeKey(dedupeKey)) {
			return;
		}
		RelayDistributeJob job = new RelayDistributeJob();
		job.setProductId(productId);
		job.setJobType(jobType);
		job.setSubscriberId(subscriberId);
		job.setDueAt(dueAt);
		job.setDedupeKey(dedupeKey);
		job.setData(data);
		jobs.save(job);
	}

	public void cancel(Long productId, String jobType) {
		jobs.cancel(productId, jobType);
	}

	/**
	 * Puts back the work that turning the channel off cancelled. Anything overdue starts now and keeps
	 * its spacing, so missed pins or emails do not all go out at once.
	 */
	public void resume(Long productId, String jobType) {
		Instant now = Instant.now();
		Map<Long, List<RelayDistributeJob>> bySubscriber = new HashMap<>();
		for (RelayDistributeJob job : jobs.findByProductIdAndJobTypeAndStatus(productId, jobType, "CANCELLED")) {
			bySubscriber.computeIfAbsent(job.getSubscriberId(), key -> new ArrayList<>()).add(job);
		}
		for (List<RelayDistributeJob> series : bySubscriber.values()) {
			Instant first = series.stream().map(RelayDistributeJob::getDueAt).min(Instant::compareTo).orElse(now);
			Duration shift = first.isBefore(now) ? Duration.between(first, now) : Duration.ZERO;
			for (RelayDistributeJob job : series) {
				job.setStatus("PENDING");
				job.setAttempts(0);
				job.setDueAt(job.getDueAt().plus(shift));
				jobs.save(job);
			}
		}
	}

	public void tick() {
		if (!enabled) {
			return;
		}
		List<RelayDistributeJob> due = jobs.findTop25ByStatusAndDueAtBeforeOrderByDueAtAsc("PENDING", Instant.now());
		for (RelayDistributeJob job : due) {
			try {
				if (pauseIfNoPlan(job) != PauseOutcome.RUN) {
					continue;
				}
				run(job.getId());
			}
			catch (RuntimeException ex) {
				log.warn("Distribute job {} could not be handled: {}", job.getId(), ex.toString());
			}
		}
	}

	/** Skips a job whose re-read row is no longer due, or pauses the series when the owner has no plan. */
	private enum PauseOutcome { RUN, SKIP, PAUSED }

	private PauseOutcome pauseIfNoPlan(RelayDistributeJob job) {
		if (job.getProductId() == null) {
			return PauseOutcome.RUN;
		}
		return transactions.execute(status -> {
			RelayDistributeJob fresh = jobs.findById(job.getId()).orElse(null);
			if (fresh == null || !"PENDING".equals(fresh.getStatus()) || fresh.getDueAt() == null
					|| !fresh.getDueAt().isBefore(Instant.now())) {
				return PauseOutcome.SKIP;
			}
			RelayProduct product = products.findById(fresh.getProductId()).orElse(null);
			if (product == null || product.getUser() == null || product.getUser().getId() == null) {
				return PauseOutcome.RUN;
			}
			if (subscriptionAccess.hasActivePlan(product.getUser().getId())) {
				return PauseOutcome.RUN;
			}
			List<RelayDistributeJob> pending = jobs.findByProductIdAndJobTypeAndStatus(
					fresh.getProductId(), fresh.getJobType(), "PENDING");
			Duration shift = shiftFor(fresh, pending);
			if (shift == null) {
				return PauseOutcome.PAUSED;
			}
			for (RelayDistributeJob item : pending) {
				if (!Objects.equals(item.getSubscriberId(), fresh.getSubscriberId())) {
					continue;
				}
				if (item.getDueAt() != null) {
					item.setDueAt(item.getDueAt().plus(shift));
					jobs.save(item);
				}
			}
			return PauseOutcome.PAUSED;
		});
	}

	/**
	 * Smallest whole-day shift that puts the first job of the series in the future, or null when
	 * the series has no due job to move. One day when the first job is less than a day late.
	 */
	private static Duration shiftFor(RelayDistributeJob fresh, List<RelayDistributeJob> series) {
		Instant first = null;
		for (RelayDistributeJob pending : series) {
			if (!Objects.equals(pending.getSubscriberId(), fresh.getSubscriberId())
					|| pending.getDueAt() == null) {
				continue;
			}
			if (first == null || pending.getDueAt().isBefore(first)) {
				first = pending.getDueAt();
			}
		}
		if (first == null || !first.isBefore(Instant.now())) {
			return null;
		}
		long days = Duration.between(first, Instant.now()).toDays() + 1;
		return Duration.ofDays(Math.max(1, days));
	}

	void run(Long jobId) {
		Integer claimed = transactions.execute(status -> jobs.claim(jobId, Instant.now()));
		if (claimed == null || claimed == 0) {
			return;
		}
		try {
			transactions.executeWithoutResult(status -> {
				RelayDistributeJob job = jobs.findById(jobId).orElseThrow();
				DistributeJobHandler handler = handlers.stream()
						.filter(h -> h.jobType().equals(job.getJobType()))
						.findFirst()
						.orElseThrow(() -> new IllegalStateException("No handler for " + job.getJobType()));
				job.setResult(handler.run(job));
				job.setStatus("DONE");
				jobs.save(job);
			});
		}
		catch (DeferJobException ex) {
			finish(jobId, "PENDING", ex.getMessage(), ex.delay(), true);
		}
		catch (Exception ex) {
			log.warn("Distribute job {} failed: {}", jobId, ex.getMessage());
			finish(jobId, null, ex.getMessage(), Duration.ofMinutes(30), false);
		}
	}

	private void finish(Long jobId, String status, String result, Duration delay, boolean deferred) {
		transactions.executeWithoutResult(tx -> jobs.findById(jobId).ifPresent(job -> {
			if (deferred) {
				job.setAttempts(Math.max(0, job.getAttempts() - 1));
			}
			job.setStatus(status != null ? status : job.getAttempts() >= MAX_ATTEMPTS ? "FAILED" : "PENDING");
			job.setDueAt(Instant.now().plus(delay));
			job.setResult(result);
			jobs.save(job);
		}));
	}
}
