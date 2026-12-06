/*
 * Copyright 2013-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.awspring.cloud.sqs.integration;

import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;

import io.awspring.cloud.sqs.MessageExecutionThread;
import io.awspring.cloud.sqs.MessageHeaderUtils;
import io.awspring.cloud.sqs.annotation.SqsHandler;
import io.awspring.cloud.sqs.annotation.SqsListener;
import io.awspring.cloud.sqs.annotation.SqsListenerAcknowledgementMode;
import io.awspring.cloud.sqs.config.SqsBootstrapConfiguration;
import io.awspring.cloud.sqs.config.SqsMessageListenerContainerFactory;
import io.awspring.cloud.sqs.listener.SqsHeaders;
import io.awspring.cloud.sqs.listener.acknowledgement.Acknowledgement;
import io.awspring.cloud.sqs.listener.acknowledgement.AcknowledgementResultCallback;
import io.awspring.cloud.sqs.listener.interceptor.AsyncMessageInterceptor;
import io.awspring.cloud.sqs.operations.SqsTemplate;
import java.time.Duration;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.messaging.Message;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

/**
 * Integration tests for class-level {@link SqsListener} with {@link SqsHandler} methods returning a
 * {@link CompletableFuture}.
 *
 * @author kubistar
 */
@SpringBootTest
class SqsMultiMethodHandlerIntegrationTests extends BaseSqsIntegrationTests {

	static final String ASYNC_FAIL_Q = "multi_method_handler_async_fail";

	static final String MIXED_SYNC_FAIL_Q = "multi_method_handler_mixed_sync_fail";

	static final String PURE_SYNC_Q = "multi_method_handler_pure_sync";

	static final String ASYNC_DELAY_Q = "multi_method_handler_async_delay";

	static final String ALWAYS_Q = "multi_method_handler_always";

	static final String MANUAL_Q = "multi_method_handler_manual";

	static final String INTERCEPTOR_FACTORY = "foreignThreadInterceptorFactory";

	@Autowired
	TestState state;

	@Autowired
	SqsTemplate sqsTemplate;

	@BeforeAll
	static void beforeTests() {
		SqsAsyncClient client = createAsyncClient();
		Map<QueueAttributeName, String> fast = singletonMap(QueueAttributeName.VISIBILITY_TIMEOUT, "1");
		CompletableFuture.allOf(createQueue(client, ASYNC_FAIL_Q, fast), createQueue(client, MIXED_SYNC_FAIL_Q, fast),
				createQueue(client, PURE_SYNC_Q, fast), createQueue(client, ASYNC_DELAY_Q),
				createQueue(client, ALWAYS_Q, fast), createQueue(client, MANUAL_Q)).join();
	}

	@Test
	void asyncHandlerFailedFutureIsRetried() throws Exception {
		sqsTemplate.send(ASYNC_FAIL_Q, "payload");
		assertThat(state.latches.get(ASYNC_FAIL_Q).await(30, TimeUnit.SECONDS)).as("redelivered after failed future")
				.isTrue();
		assertThat(state.attempts.get(ASYNC_FAIL_Q).get()).isEqualTo(2);
	}

	@Test
	void syncHandlerMixedWithAsyncHandlerRunsOnMessageExecutionThreadAndIsRetried() throws Exception {
		sqsTemplate.send(MIXED_SYNC_FAIL_Q, "payload");
		assertThat(state.latches.get(MIXED_SYNC_FAIL_Q).await(30, TimeUnit.SECONDS)).isTrue();
		assertThat(state.threads.get(MIXED_SYNC_FAIL_Q)).isInstanceOf(MessageExecutionThread.class);
	}

	@Test
	void syncOnlyHandlersRunOnMessageExecutionThreadAndAreRetried() throws Exception {
		sqsTemplate.send(PURE_SYNC_Q, "payload");
		assertThat(state.latches.get(PURE_SYNC_Q).await(30, TimeUnit.SECONDS)).isTrue();
		assertThat(state.threads.get(PURE_SYNC_Q)).isInstanceOf(MessageExecutionThread.class);
	}

	@Test
	void ackHappensAfterFutureCompletes() throws Exception {
		sqsTemplate.send(ASYNC_DELAY_Q, "payload");
		assertThat(state.ackLatches.get(ASYNC_DELAY_Q).await(30, TimeUnit.SECONDS)).isTrue();
		assertThat(state.asyncDelayFutureCompletedAt.get()).isPositive();
		assertThat(state.asyncDelayAckedAt.get()).isGreaterThanOrEqualTo(state.asyncDelayFutureCompletedAt.get());
	}

	@Test
	void alwaysAckModeAcksFailedFuture() throws Exception {
		sqsTemplate.send(ALWAYS_Q, "payload");
		assertThat(state.ackLatches.get(ALWAYS_Q).await(30, TimeUnit.SECONDS)).isTrue();
		Thread.sleep(4000);
		assertThat(state.attempts.get(ALWAYS_Q).get()).as("no redelivery with ALWAYS").isEqualTo(1);
	}

	@Test
	void manualAckModeWithAcknowledgementParameter() throws Exception {
		sqsTemplate.send(MANUAL_Q, "payload");
		assertThat(state.ackLatches.get(MANUAL_Q).await(30, TimeUnit.SECONDS)).isTrue();
	}

	@SqsListener(queueNames = ASYNC_FAIL_Q, id = "multi-method-handler-async-fail")
	static class AsyncFailListener {

		@Autowired
		TestState state;

		@SqsHandler
		CompletableFuture<Void> handle(String message) {
			int attempt = state.attempts.get(ASYNC_FAIL_Q).incrementAndGet();
			if (attempt == 1) {
				return CompletableFuture.runAsync(() -> {
					throw new RuntimeException("Expected async failure");
				}, CompletableFuture.delayedExecutor(300, TimeUnit.MILLISECONDS));
			}
			state.latches.get(ASYNC_FAIL_Q).countDown();
			return CompletableFuture.completedFuture(null);
		}

		@SqsHandler
		CompletableFuture<Void> handle(Integer message) {
			return CompletableFuture.completedFuture(null);
		}
	}

	@SqsListener(queueNames = MIXED_SYNC_FAIL_Q, id = "multi-method-handler-mixed", factory = INTERCEPTOR_FACTORY)
	static class MixedListener {

		@Autowired
		TestState state;

		@SqsHandler
		void handle(String message) {
			state.threads.put(MIXED_SYNC_FAIL_Q, Thread.currentThread());
			int attempt = state.attempts.get(MIXED_SYNC_FAIL_Q).incrementAndGet();
			if (attempt == 1) {
				throw new RuntimeException("Expected sync failure");
			}
			state.latches.get(MIXED_SYNC_FAIL_Q).countDown();
		}

		@SqsHandler
		CompletableFuture<Void> handle(Integer message) {
			return CompletableFuture.completedFuture(null);
		}
	}

	@SqsListener(queueNames = PURE_SYNC_Q, id = "multi-method-handler-pure-sync", factory = INTERCEPTOR_FACTORY)
	static class PureSyncListener {

		@Autowired
		TestState state;

		@SqsHandler
		void handle(String message) {
			state.threads.put(PURE_SYNC_Q, Thread.currentThread());
			int attempt = state.attempts.get(PURE_SYNC_Q).incrementAndGet();
			if (attempt == 1) {
				throw new RuntimeException("Expected sync failure");
			}
			state.latches.get(PURE_SYNC_Q).countDown();
		}

		@SqsHandler
		void handle(Integer message) {
		}
	}

	@SqsListener(queueNames = ASYNC_DELAY_Q, id = "multi-method-handler-async-delay")
	static class AsyncDelayListener {

		@Autowired
		TestState state;

		@SqsHandler
		CompletableFuture<Void> handle(String message) {
			return CompletableFuture.runAsync(() -> state.asyncDelayFutureCompletedAt.set(System.nanoTime()),
					CompletableFuture.delayedExecutor(2, TimeUnit.SECONDS));
		}

		@SqsHandler
		void handle(Integer message) {
		}
	}

	@SqsListener(queueNames = ALWAYS_Q, id = "multi-method-handler-always", acknowledgementMode = SqsListenerAcknowledgementMode.ALWAYS)
	static class AlwaysListener {

		@Autowired
		TestState state;

		@SqsHandler
		CompletableFuture<Void> handle(String message) {
			state.attempts.get(ALWAYS_Q).incrementAndGet();
			return CompletableFuture.failedFuture(new RuntimeException("Expected failure ALWAYS"));
		}

		@SqsHandler
		void handle(Integer message) {
		}
	}

	@SqsListener(queueNames = MANUAL_Q, id = "multi-method-handler-manual", acknowledgementMode = SqsListenerAcknowledgementMode.MANUAL)
	static class ManualListener {

		@SqsHandler
		CompletableFuture<Void> handle(String message, Acknowledgement acknowledgement) {
			return acknowledgement.acknowledgeAsync();
		}

		@SqsHandler
		void handle(Integer message) {
		}
	}

	static class TestState {

		final Map<String, AtomicInteger> attempts = new ConcurrentHashMap<>();

		final Map<String, Thread> threads = new ConcurrentHashMap<>();

		final Map<String, CountDownLatch> latches = new ConcurrentHashMap<>();

		final Map<String, CountDownLatch> ackLatches = new ConcurrentHashMap<>();

		final AtomicLong asyncDelayFutureCompletedAt = new AtomicLong();

		final AtomicLong asyncDelayAckedAt = new AtomicLong();

		TestState() {
			for (String q : new String[] { ASYNC_FAIL_Q, MIXED_SYNC_FAIL_Q, PURE_SYNC_Q, ASYNC_DELAY_Q, ALWAYS_Q,
					MANUAL_Q }) {
				this.attempts.put(q, new AtomicInteger());
				this.latches.put(q, new CountDownLatch(1));
				this.ackLatches.put(q, new CountDownLatch(1));
			}
		}
	}

	@Import(SqsBootstrapConfiguration.class)
	@Configuration
	static class SQSConfiguration {

		@Bean
		SqsTemplate sqsTemplate() {
			return SqsTemplate.builder().sqsAsyncClient(BaseSqsIntegrationTests.createAsyncClient()).build();
		}

		@Bean
		AsyncFailListener asyncFailListener() {
			return new AsyncFailListener();
		}

		@Bean
		MixedListener mixedListener() {
			return new MixedListener();
		}

		@Bean
		PureSyncListener pureSyncListener() {
			return new PureSyncListener();
		}

		@Bean
		AsyncDelayListener asyncDelayListener() {
			return new AsyncDelayListener();
		}

		@Bean
		AlwaysListener alwaysListener() {
			return new AlwaysListener();
		}

		@Bean
		ManualListener manualListener() {
			return new ManualListener();
		}

		@Bean
		TestState testState() {
			return new TestState();
		}

		private AcknowledgementResultCallback<Object> callback(TestState state) {
			return new AcknowledgementResultCallback<>() {
				@Override
				public void onSuccess(Collection<Message<Object>> messages) {
					String queueName = MessageHeaderUtils.getHeaderAsString(messages.iterator().next(),
							SqsHeaders.SQS_QUEUE_NAME_HEADER);
					if (ASYNC_DELAY_Q.equals(queueName)) {
						state.asyncDelayAckedAt.compareAndSet(0, System.nanoTime());
					}
					CountDownLatch latch = state.ackLatches.get(queueName);
					if (latch != null) {
						latch.countDown();
					}
				}
			};
		}

		@Bean
		public SqsMessageListenerContainerFactory<Object> defaultSqsListenerContainerFactory(TestState state) {
			return SqsMessageListenerContainerFactory.builder()
					.sqsAsyncClientSupplier(BaseSqsIntegrationTests::createAsyncClient)
					.acknowledgementResultCallback(callback(state))
					.configure(options -> options.listenerShutdownTimeout(Duration.ZERO)
							.acknowledgementShutdownTimeout(Duration.ZERO).maxDelayBetweenPolls(Duration.ofSeconds(1))
							.pollTimeout(Duration.ofSeconds(1)).acknowledgementInterval(Duration.ZERO)
							.acknowledgementThreshold(0))
					.build();
		}

		@Bean(name = INTERCEPTOR_FACTORY)
		public SqsMessageListenerContainerFactory<Object> interceptorFactory() {
			ExecutorService otherPool = Executors.newFixedThreadPool(2, r -> {
				Thread t = new Thread(r, "foreign-interceptor-thread");
				t.setDaemon(true);
				return t;
			});
			return SqsMessageListenerContainerFactory.builder()
					.sqsAsyncClientSupplier(BaseSqsIntegrationTests::createAsyncClient)
					.messageInterceptor(new AsyncMessageInterceptor<Object>() {
						@Override
						public CompletableFuture<Message<Object>> intercept(Message<Object> message) {
							return CompletableFuture.supplyAsync(() -> {
								try {
									Thread.sleep(50);
								}
								catch (InterruptedException e) {
									Thread.currentThread().interrupt();
								}
								return message;
							}, otherPool);
						}
					})
					.configure(options -> options.listenerShutdownTimeout(Duration.ZERO)
							.acknowledgementShutdownTimeout(Duration.ZERO).maxDelayBetweenPolls(Duration.ofSeconds(1))
							.pollTimeout(Duration.ofSeconds(1)))
					.build();
		}

	}

}
