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
package io.awspring.cloud.sqs.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import io.awspring.cloud.sqs.listener.AsyncAdapterBlockingExecutionFailedException;
import io.awspring.cloud.sqs.listener.AsyncMessageListener;
import io.awspring.cloud.sqs.listener.ListenerExecutionFailedException;
import io.awspring.cloud.sqs.listener.MessageListener;
import io.awspring.cloud.sqs.listener.MessageListenerContainer;
import io.awspring.cloud.sqs.listener.TaskExecutorAware;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.messaging.Message;
import org.springframework.messaging.handler.annotation.support.DefaultMessageHandlerMethodFactory;
import org.springframework.messaging.support.MessageBuilder;

/**
 * Tests for {@link MultiMethodSqsEndpoint}.
 *
 * @author kubistar
 */
@SuppressWarnings({ "unchecked", "rawtypes" })
class MultiMethodSqsEndpointTests {

	@Test
	void shouldUseAsyncListenerWhenHandlerReturnsCompletableFuture() throws Exception {
		MessageListenerContainer container = mock(MessageListenerContainer.class);
		setupEndpoint(new AsyncHandlers(), container, "handle", "handleInteger");

		verify(container, never()).setMessageListener(any());
		verify(container).setAsyncMessageListener(any());
	}

	@Test
	void shouldPropagateFailedFutureFromAsyncHandler() throws Exception {
		MessageListenerContainer container = mock(MessageListenerContainer.class);
		setupEndpoint(new AsyncHandlers(), container, "handle", "handleInteger");
		AsyncMessageListener<Object> listener = captureAsyncListener(container);

		CompletableFuture<Void> result = listener.onMessage(MessageBuilder.withPayload((Object) "fail").build());

		assertThat(result).isCompletedExceptionally();
		assertThatThrownBy(result::join).isInstanceOf(CompletionException.class)
				.hasCauseInstanceOf(ListenerExecutionFailedException.class);
	}

	@Test
	void shouldNotCompleteBeforeHandlerFutureCompletes() throws Exception {
		MessageListenerContainer container = mock(MessageListenerContainer.class);
		AsyncHandlers bean = new AsyncHandlers();
		setupEndpoint(bean, container, "handle", "handleInteger");
		AsyncMessageListener<Object> listener = captureAsyncListener(container);

		CompletableFuture<Void> result = listener.onMessage(MessageBuilder.withPayload((Object) 1).build());
		assertThat(result).isNotDone();
		bean.pending.complete(null);
		assertThat(result).isCompleted();
	}

	@Test
	void shouldKeepSyncListenerWhenHandlersAreSynchronous() throws Exception {
		MessageListenerContainer container = mock(MessageListenerContainer.class);
		SyncHandlers bean = new SyncHandlers();
		setupEndpoint(bean, container, "handle", "handleInteger");

		verify(container, never()).setAsyncMessageListener(any());
		ArgumentCaptor<MessageListener> captor = ArgumentCaptor.forClass(MessageListener.class);
		verify(container).setMessageListener(captor.capture());
		captor.getValue().onMessage(MessageBuilder.withPayload((Object) "hello").build());
		assertThat(bean.received).isEqualTo("hello");
	}

	@Test
	void shouldSupportMixOfSyncAndAsyncHandlers() throws Exception {
		MessageListenerContainer container = mock(MessageListenerContainer.class);
		MixedHandlers bean = new MixedHandlers();
		setupEndpoint(bean, container, "handleSync", "handleAsync");
		AsyncMessageListener<Object> listener = captureAsyncListener(container);
		configureTaskExecutor(listener);

		CompletableFuture<Void> syncResult = listener.onMessage(MessageBuilder.withPayload((Object) "sync").build());
		assertThat(syncResult.get(5, TimeUnit.SECONDS)).isNull();
		assertThat(bean.received).isEqualTo("sync");

		CompletableFuture<Void> asyncResult = listener.onMessage(MessageBuilder.withPayload((Object) 1).build());
		assertThat(asyncResult).isCompletedExceptionally();
		assertThatThrownBy(asyncResult::join).hasRootCauseInstanceOf(IllegalStateException.class);
	}

	@Test
	void shouldRunSyncHandlerInMixedModeOnTaskExecutorThread() throws Exception {
		MessageListenerContainer container = mock(MessageListenerContainer.class);
		MixedHandlers bean = new MixedHandlers();
		setupEndpoint(bean, container, "handleSync", "handleAsync");
		AsyncMessageListener<Object> listener = captureAsyncListener(container);
		configureTaskExecutor(listener);

		listener.onMessage(MessageBuilder.withPayload((Object) "sync").build()).get(5, TimeUnit.SECONDS);

		assertThat(bean.handlerThread.get()).isNotNull().isNotSameAs(Thread.currentThread());
		assertThat(bean.handlerThread.get().getName()).startsWith(EXECUTOR_THREAD_PREFIX);
	}

	@Test
	void shouldWrapSyncHandlerFailureInMixedModeLikeBlockingAdapter() throws Exception {
		MessageListenerContainer container = mock(MessageListenerContainer.class);
		MixedHandlers bean = new MixedHandlers();
		setupEndpoint(bean, container, "handleSync", "handleAsync");
		AsyncMessageListener<Object> listener = captureAsyncListener(container);
		configureTaskExecutor(listener);

		CompletableFuture<Void> result = listener.onMessage(MessageBuilder.withPayload((Object) "boom").build());

		assertThatThrownBy(() -> result.get(5, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class).cause()
				.isInstanceOf(AsyncAdapterBlockingExecutionFailedException.class).cause()
				.isInstanceOf(ListenerExecutionFailedException.class).cause().isInstanceOf(IllegalStateException.class);
	}

	@Test
	void shouldInvokeAsyncHandlerInMixedModeOnCallingThread() throws Exception {
		MessageListenerContainer container = mock(MessageListenerContainer.class);
		MixedHandlers bean = new MixedHandlers();
		setupEndpoint(bean, container, "handleSync", "handleAsync");
		AsyncMessageListener<Object> listener = captureAsyncListener(container);
		configureTaskExecutor(listener);

		listener.onMessage(MessageBuilder.withPayload((Object) 1).build());

		assertThat(bean.asyncHandlerThread.get()).isSameAs(Thread.currentThread());
	}

	@Test
	void shouldFailMessageWhenCompletableFutureHandlerReturnsNull() throws Exception {
		MessageListenerContainer container = mock(MessageListenerContainer.class);
		setupEndpoint(new NullReturningHandlers(), container, "handle");
		AsyncMessageListener<Object> listener = captureAsyncListener(container);

		CompletableFuture<Void> result = listener.onMessage(MessageBuilder.withPayload((Object) "x").build());

		assertThat(result).isCompletedExceptionally();
	}

	@Test
	void shouldSupportBatchWithAsyncHandler() throws Exception {
		MessageListenerContainer container = mock(MessageListenerContainer.class);
		setupEndpoint(new AsyncBatchHandlers(), container, "handleBatch");
		AsyncMessageListener<Object> listener = captureAsyncListener(container);

		Message<Object> m = MessageBuilder.withPayload((Object) "x").build();
		CompletableFuture<Void> result = listener.onMessage(Arrays.asList(m, m));
		assertThat(result).isCompletedExceptionally();
		assertThatThrownBy(result::join).hasRootCauseInstanceOf(IllegalStateException.class);
	}

	private static final String EXECUTOR_THREAD_PREFIX = "test-task-executor-";

	private void configureTaskExecutor(AsyncMessageListener<Object> listener) {
		assertThat(listener).isInstanceOf(TaskExecutorAware.class);
		AtomicInteger counter = new AtomicInteger();
		((TaskExecutorAware) listener).setTaskExecutor(runnable -> {
			Thread thread = new Thread(runnable, EXECUTOR_THREAD_PREFIX + counter.incrementAndGet());
			thread.start();
		});
	}

	private AsyncMessageListener<Object> captureAsyncListener(MessageListenerContainer container) {
		ArgumentCaptor<AsyncMessageListener> captor = ArgumentCaptor.forClass(AsyncMessageListener.class);
		verify(container).setAsyncMessageListener(captor.capture());
		return captor.getValue();
	}

	private void setupEndpoint(Object bean, MessageListenerContainer container, String... methodNames)
			throws Exception {
		DefaultMessageHandlerMethodFactory factory = new DefaultMessageHandlerMethodFactory();
		factory.afterPropertiesSet();
		Method[] methods = new Method[methodNames.length];
		for (int i = 0; i < methodNames.length; i++) {
			for (Method m : bean.getClass().getDeclaredMethods()) {
				if (m.getName().equals(methodNames[i])) {
					methods[i] = m;
				}
			}
		}
		MultiMethodSqsEndpoint endpoint = MultiMethodSqsEndpoint.builder()
				.queueNames(Collections.singletonList("test-queue")).id("test-id").bean(bean)
				.methods(Arrays.asList(methods))
				.sqsEndpoint(
						SqsEndpoint.builder().queueNames(Collections.singletonList("test-queue")).id("test-id").build())
				.build();
		endpoint.setHandlerMethodFactory(factory);
		endpoint.setupContainer(container);
	}

	static class AsyncHandlers {

		final CompletableFuture<Void> pending = new CompletableFuture<>();

		public CompletableFuture<Void> handle(String message) {
			return CompletableFuture.failedFuture(new IllegalStateException("expected failure"));
		}

		public CompletableFuture<Void> handleInteger(Integer message) {
			return pending;
		}
	}

	static class SyncHandlers {

		String received;

		public void handle(String message) {
			this.received = message;
		}

		public void handleInteger(Integer message) {
		}
	}

	static class MixedHandlers {

		volatile String received;

		final AtomicReference<Thread> handlerThread = new AtomicReference<>();

		final AtomicReference<Thread> asyncHandlerThread = new AtomicReference<>();

		public void handleSync(String message) {
			this.handlerThread.set(Thread.currentThread());
			if ("boom".equals(message)) {
				throw new IllegalStateException("expected failure");
			}
			this.received = message;
		}

		public CompletableFuture<Void> handleAsync(Integer message) {
			this.asyncHandlerThread.set(Thread.currentThread());
			return CompletableFuture.failedFuture(new IllegalStateException("expected failure"));
		}
	}

	static class NullReturningHandlers {

		public CompletableFuture<Void> handle(String message) {
			return null;
		}
	}

	static class AsyncBatchHandlers {

		public CompletableFuture<Void> handleBatch(List<String> messages) {
			return CompletableFuture.failedFuture(new IllegalStateException("expected failure"));
		}
	}
}
