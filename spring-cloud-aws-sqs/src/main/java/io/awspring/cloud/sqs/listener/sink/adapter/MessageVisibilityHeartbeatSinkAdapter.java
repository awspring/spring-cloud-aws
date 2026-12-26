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
package io.awspring.cloud.sqs.listener.sink.adapter;

import io.awspring.cloud.sqs.MessageHeaderUtils;
import io.awspring.cloud.sqs.listener.MessageProcessingContext;
import io.awspring.cloud.sqs.listener.QueueMessageVisibility;
import io.awspring.cloud.sqs.listener.SqsHeaders;
import io.awspring.cloud.sqs.listener.interceptor.AsyncMessageInterceptor;
import io.awspring.cloud.sqs.listener.sink.MessageSink;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.Message;
import org.springframework.scheduling.concurrent.CustomizableThreadFactory;
import org.springframework.util.Assert;

/**
 * A {@link AbstractDelegatingMessageListeningSinkAdapter} that periodically extends the visibility of all emitted
 * messages until each one finishes processing, including messages still waiting for their turn in ordered sinks. A
 * single heartbeat is scheduled per emission and an interceptor removes messages as they complete. This is known as
 * heart beating and recommended in SQS best practices for cases when expected duration is unknown. See
 * https://docs.aws.amazon.com/AWSSimpleQueueService/latest/SQSDeveloperGuide/sqs-visibility-timeout.html#visibility-timeout-best-practices
 * > If you're unsure about the exact processing time, begin with a shorter timeout (for example, 2 minutes) and extend
 * it as necessary. Implement a heartbeat mechanism to periodically extend the visibility timeout, ensuring the message
 * remains invisible until processing is complete.
 *
 * @author kzurawski
 * @since 4.1.0
 */
public class MessageVisibilityHeartbeatSinkAdapter<T> extends AbstractDelegatingMessageListeningSinkAdapter<T> {

	private static final Logger logger = LoggerFactory.getLogger(MessageVisibilityHeartbeatSinkAdapter.class);

	private static final Duration DEFAULT_HEARTBEAT_INTERVAL = Duration.ofSeconds(10);

	private static final Duration DEFAULT_HEARTBEAT_VISIBILITY_TIMEOUT = Duration.ofSeconds(30);

	private static final String THREAD_NAME_PREFIX = "sqs-message-visibility-heartbeat-";

	private Duration heartbeatInterval = DEFAULT_HEARTBEAT_INTERVAL;

	private int heartbeatVisibilityTimeoutSeconds = (int) DEFAULT_HEARTBEAT_VISIBILITY_TIMEOUT.getSeconds();

	private volatile boolean running;

	private final Object lifecycleMonitor = new Object();

	@Nullable
	private ScheduledExecutorService scheduler;

	public MessageVisibilityHeartbeatSinkAdapter(MessageSink<T> delegate) {
		super(delegate);
	}

	public void setHeartbeatInterval(Duration heartbeatInterval) {
		Assert.notNull(heartbeatInterval, "heartbeatInterval cannot be null");
		Assert.isTrue(!heartbeatInterval.isNegative() && !heartbeatInterval.isZero(),
				"heartbeatInterval must be greater than zero");
		this.heartbeatInterval = heartbeatInterval;
	}

	public void setHeartbeatVisibilityTimeout(Duration heartbeatVisibilityTimeout) {
		Assert.notNull(heartbeatVisibilityTimeout, "heartbeatVisibilityTimeout cannot be null");
		Assert.isTrue(!heartbeatVisibilityTimeout.isNegative() && !heartbeatVisibilityTimeout.isZero(),
				"heartbeatVisibilityTimeout must be greater than zero");
		this.heartbeatVisibilityTimeoutSeconds = (int) heartbeatVisibilityTimeout.getSeconds();
	}

	@Override
	public CompletableFuture<Void> emit(Collection<Message<T>> messages, MessageProcessingContext<T> context) {
		if (messages.isEmpty()) {
			return getDelegate().emit(messages, context);
		}
		logger.trace("Starting visibility heartbeat for messages {}", MessageHeaderUtils.getId(messages));
		MessageVisibilityHeartbeatInterceptor heartbeat = new MessageVisibilityHeartbeatInterceptor(messages);
		try {
			heartbeat.start();
			return getDelegate().emit(messages, context.addInterceptor(heartbeat))
					.whenComplete((v, t) -> heartbeat.stop());
		}
		catch (RuntimeException ex) {
			heartbeat.stop();
			throw ex;
		}
	}

	@Override
	public void start() {
		if (isRunning()) {
			return;
		}
		synchronized (this.lifecycleMonitor) {
			if (isRunning()) {
				return;
			}
			this.scheduler = createScheduler();
			super.start();
			this.running = true;
		}
	}

	@Override
	public void stop() {
		if (!isRunning()) {
			return;
		}
		synchronized (this.lifecycleMonitor) {
			if (!isRunning()) {
				return;
			}
			this.running = false;
			ScheduledExecutorService localScheduler = this.scheduler;
			this.scheduler = null;
			if (localScheduler != null) {
				localScheduler.shutdownNow();
			}
			super.stop();
		}
	}

	@Override
	public boolean isRunning() {
		return this.running && super.isRunning();
	}

	protected ScheduledExecutorService createScheduler() {
		return Executors.newSingleThreadScheduledExecutor(new CustomizableThreadFactory(THREAD_NAME_PREFIX));
	}

	/**
	 * A single heartbeat for all messages emitted together. It starts on emit, so messages waiting for their turn in
	 * ordered sinks are also extended. Interceptor callbacks remove messages that finished processing; the heartbeat is
	 * also stopped when the emission completes, covering messages skipped after a failure.
	 */
	private class MessageVisibilityHeartbeatInterceptor implements AsyncMessageInterceptor<T> {

		private final Map<String, Message<T>> pendingMessages = new ConcurrentHashMap<>();

		private final String id;

		@Nullable
		private volatile ScheduledFuture<?> scheduledHeartbeat;

		private volatile boolean stopped;

		MessageVisibilityHeartbeatInterceptor(Collection<Message<T>> messages) {
			messages.forEach(message -> this.pendingMessages.put(MessageHeaderUtils.getId(message), message));
			this.id = MessageHeaderUtils.getId(messages);
		}

		void start() {
			ScheduledExecutorService localScheduler = MessageVisibilityHeartbeatSinkAdapter.this.scheduler;
			Assert.state(localScheduler != null, "heartbeat scheduler not initialized");
			long intervalMillis = MessageVisibilityHeartbeatSinkAdapter.this.heartbeatInterval.toMillis();
			logger.trace("Scheduling visibility heartbeat for {} every {}ms", this.id, intervalMillis);
			this.scheduledHeartbeat = localScheduler.scheduleAtFixedRate(this::sendHeartbeat, intervalMillis,
					intervalMillis, TimeUnit.MILLISECONDS);
			if (this.stopped) {
				cancelScheduled();
			}
		}

		void stop() {
			this.stopped = true;
			this.pendingMessages.clear();
			cancelScheduled();
		}

		@Override
		public CompletableFuture<Void> afterProcessing(Message<T> message, @Nullable Throwable t) {
			markProcessed(Collections.singletonList(message));
			return CompletableFuture.completedFuture(null);
		}

		@Override
		public CompletableFuture<Void> afterProcessing(Collection<Message<T>> messages, @Nullable Throwable t) {
			markProcessed(messages);
			return CompletableFuture.completedFuture(null);
		}

		private void markProcessed(Collection<Message<T>> messages) {
			messages.forEach(message -> this.pendingMessages.remove(MessageHeaderUtils.getId(message)));
			if (this.pendingMessages.isEmpty()) {
				stop();
			}
		}

		private void cancelScheduled() {
			ScheduledFuture<?> future = this.scheduledHeartbeat;
			if (future != null && !future.isCancelled()) {
				future.cancel(false);
				logger.trace("Cancelled visibility heartbeat for {}", this.id);
			}
		}

		@SuppressWarnings("unchecked")
		private void sendHeartbeat() {
			try {
				Collection<Message<T>> remaining = new ArrayList<>(this.pendingMessages.values());
				if (remaining.isEmpty()) {
					return;
				}
				QueueMessageVisibility visibility = MessageHeaderUtils.getHeader(remaining.iterator().next(),
						SqsHeaders.SQS_VISIBILITY_TIMEOUT_HEADER, QueueMessageVisibility.class);
				visibility.toBatchVisibility((Collection<Message<?>>) (Collection<?>) remaining)
						.changeToAsync(MessageVisibilityHeartbeatSinkAdapter.this.heartbeatVisibilityTimeoutSeconds)
						.whenComplete((v, t) -> {
							if (t != null) {
								logger.warn("Error sending visibility heartbeat for {}", this.id, t);
							}
							else {
								logger.trace("Visibility heartbeat sent for {}", this.id);
							}
						});
			}
			catch (Exception ex) {
				logger.warn("Error preparing visibility heartbeat for {}", this.id, ex);
			}
		}

	}

}
