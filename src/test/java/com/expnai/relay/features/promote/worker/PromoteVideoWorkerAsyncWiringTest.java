package com.expnai.relay.features.promote.worker;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.Executor;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import com.expnai.relay.config.AsyncConfig;

/**
 * Regression: promo renders must not run on the shared ingestion pool (2-6 threads),
 * which caused "Flip-through renderer is busy" failures. Both worker methods must be
 * serialized on the dedicated single-threaded promoRenderTaskExecutor.
 */
class PromoteVideoWorkerAsyncWiringTest {

	@Test
	void workerRenderMethodsUsePromoRenderExecutor() throws Exception {
		Async asyncGenerate = PromoteVideoWorker.class
				.getMethod("generateAsync", Long.class, Long.class, Long.class, boolean.class)
				.getAnnotation(Async.class);
		Async asyncRemaining = PromoteVideoWorker.class
				.getMethod("generateRemainingAsync", Long.class, Long.class, java.util.List.class)
				.getAnnotation(Async.class);

		assertThat(asyncGenerate).isNotNull();
		assertThat(asyncGenerate.value()).isEqualTo("promoRenderTaskExecutor");
		assertThat(asyncRemaining).isNotNull();
		assertThat(asyncRemaining.value()).isEqualTo("promoRenderTaskExecutor");
	}

	@Test
	void promoRenderTaskExecutorBeanIsSingleThreaded() {
		new ApplicationContextRunner()
				.withUserConfiguration(AsyncConfig.class)
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context).hasBean("promoRenderTaskExecutor");
					ThreadPoolTaskExecutor executor = (ThreadPoolTaskExecutor) context.getBean(
							"promoRenderTaskExecutor", Executor.class);
					assertThat(executor.getCorePoolSize()).isEqualTo(1);
					assertThat(executor.getMaxPoolSize()).isEqualTo(1);
				});
	}
}
