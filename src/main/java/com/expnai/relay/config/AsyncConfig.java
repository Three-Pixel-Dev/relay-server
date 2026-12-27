package com.expnai.relay.config;

import java.util.concurrent.Executor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import com.fasterxml.jackson.databind.ObjectMapper;

@Configuration
@EnableAsync
public class AsyncConfig {

	@Bean(name = "relayIngestionTaskExecutor")
	public Executor relayIngestionTaskExecutor() {
		ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
		executor.setCorePoolSize(2);
		executor.setMaxPoolSize(6);
		executor.setQueueCapacity(50);
		executor.setThreadNamePrefix("relay-ingest-");
		executor.initialize();
		return executor;
	}

	/** Small pool for best-effort lookups that must never run inside a request's DB transaction. */
	@Bean(name = "relayBackgroundLookupExecutor")
	public Executor relayBackgroundLookupExecutor() {
		ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
		executor.setCorePoolSize(1);
		executor.setMaxPoolSize(2);
		executor.setQueueCapacity(100);
		executor.setThreadNamePrefix("relay-lookup-");
		executor.initialize();
		return executor;
	}

	/** One creator search at a time: each opens many browser pages and takes minutes. */
	@Bean(name = "affiliateSearchExecutor")
	public Executor affiliateSearchExecutor() {
		ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
		executor.setCorePoolSize(1);
		executor.setMaxPoolSize(1);
		executor.setQueueCapacity(200);
		executor.setThreadNamePrefix("affiliate-search-");
		executor.initialize();
		return executor;
	}

	/** Single-threaded pool for promo video renders; queued one at a time so local renders never reject. */
	@Bean(name = "promoRenderTaskExecutor")
	public Executor promoRenderTaskExecutor() {
		ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
		executor.setCorePoolSize(1);
		executor.setMaxPoolSize(1);
		executor.setQueueCapacity(200);
		executor.setThreadNamePrefix("promo-render-");
		executor.setWaitForTasksToCompleteOnShutdown(false);
		executor.initialize();
		return executor;
	}

	@Bean
	@ConditionalOnMissingBean(ObjectMapper.class)
	public ObjectMapper objectMapper() {
		return new ObjectMapper();
	}
}

