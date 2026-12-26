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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.awspring.cloud.sqs.listener.MessageProcessingContext;
import io.awspring.cloud.sqs.listener.QueueMessageVisibility;
import io.awspring.cloud.sqs.listener.SqsHeaders;
import io.awspring.cloud.sqs.listener.interceptor.AsyncMessageInterceptor;
import io.awspring.cloud.sqs.listener.sink.MessageSink;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import software.amazon.awssdk.services.sqs.model.ChangeMessageVisibilityBatchRequest;
import software.amazon.awssdk.services.sqs.model.ChangeMessageVisibilityBatchResponse;

/**
 * Tests for {@link MessageVisibilityHeartbeatSinkAdapter}.
 *
 * @author kzurawski
 */
class MessageVisibilityHeartbeatInterceptorSinkAdapterTests {

	private static final String QUEUE_URL = "http://localhost/queue";

	private static final Duration INTERVAL = Duration.ofMillis(50);

	private SqsAsyncClient sqsAsyncClient;

	private MessageVisibilityHeartbeatSinkAdapter<String> adapter;

	private CompletableFuture<Void> emission;

	private MessageProcessingContext<String> capturedContext;

	@BeforeEach
	void setUp() {
		this.sqsAsyncClient = mock(SqsAsyncClient.class);
		when(this.sqsAsyncClient.changeMessageVisibilityBatch(anyBatchRequestCustomizer()))
				.thenReturn(CompletableFuture.completedFuture(ChangeMessageVisibilityBatchResponse.builder().build()));
		this.emission = new CompletableFuture<>();
		MessageSink<String> delegate = (messages, context) -> {
			this.capturedContext = context;
			return this.emission;
		};
		this.adapter = new MessageVisibilityHeartbeatSinkAdapter<>(delegate);
		this.adapter.setHeartbeatInterval(INTERVAL);
		this.adapter.setHeartbeatVisibilityTimeout(Duration.ofSeconds(30));
		this.adapter.start();
	}

	@AfterEach
	void tearDown() {
		this.adapter.stop();
	}

	@Test
	void shouldHeartbeatAllMessagesBeforeAnyStartsProcessing() {
		List<Message<String>> messages = createMessages(3);

		this.adapter.emit(messages, MessageProcessingContext.create());

		assertThat(lastHeartbeatHandles()).containsExactlyInAnyOrder("handle-0", "handle-1", "handle-2");
	}

	@Test
	void shouldStopHeartbeatingMessagesThatFinishedProcessing() {
		List<Message<String>> messages = createMessages(3);
		this.adapter.emit(messages, MessageProcessingContext.create());
		assertThat(lastHeartbeatHandles()).hasSize(3);

		interceptor().afterProcessing(messages.get(0), null);
		clearInvocations(this.sqsAsyncClient);

		assertThat(lastHeartbeatHandles()).containsExactlyInAnyOrder("handle-1", "handle-2");
	}

	@Test
	void shouldStopHeartbeatWhenAllMessagesProcessed() throws Exception {
		List<Message<String>> messages = createMessages(2);
		this.adapter.emit(messages, MessageProcessingContext.create());
		verify(this.sqsAsyncClient, timeout(2000).atLeastOnce())
				.changeMessageVisibilityBatch(anyBatchRequestCustomizer());

		messages.forEach(message -> interceptor().afterProcessing(message, null));
		Thread.sleep(INTERVAL.toMillis());
		clearInvocations(this.sqsAsyncClient);
		Thread.sleep(INTERVAL.toMillis() * 4);

		verifyNoInteractions(this.sqsAsyncClient);
	}

	@Test
	void shouldStopHeartbeatWhenEmissionCompletesWithUnprocessedMessages() throws Exception {
		List<Message<String>> messages = createMessages(2);
		this.adapter.emit(messages, MessageProcessingContext.create());
		verify(this.sqsAsyncClient, timeout(2000).atLeastOnce())
				.changeMessageVisibilityBatch(anyBatchRequestCustomizer());

		this.emission.complete(null);
		Thread.sleep(INTERVAL.toMillis());
		clearInvocations(this.sqsAsyncClient);
		Thread.sleep(INTERVAL.toMillis() * 4);

		verifyNoInteractions(this.sqsAsyncClient);
	}

	private AsyncMessageInterceptor<String> interceptor() {
		List<AsyncMessageInterceptor<String>> interceptors = this.capturedContext.getInterceptors();
		return interceptors.get(interceptors.size() - 1);
	}

	private List<Message<String>> createMessages(int count) {
		List<Message<String>> messages = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			String handle = "handle-" + i;
			messages.add(
					MessageBuilder.withPayload("payload-" + i).setHeader(SqsHeaders.SQS_RECEIPT_HANDLE_HEADER, handle)
							.setHeader(SqsHeaders.SQS_VISIBILITY_TIMEOUT_HEADER,
									new QueueMessageVisibility(this.sqsAsyncClient, QUEUE_URL, handle))
							.build());
		}
		return messages;
	}

	private List<String> lastHeartbeatHandles() {
		ArgumentCaptor<Consumer<ChangeMessageVisibilityBatchRequest.Builder>> captor = ArgumentCaptor
				.forClass(Consumer.class);
		verify(this.sqsAsyncClient, timeout(2000).atLeastOnce()).changeMessageVisibilityBatch(captor.capture());
		ChangeMessageVisibilityBatchRequest.Builder builder = ChangeMessageVisibilityBatchRequest.builder();
		captor.getValue().accept(builder);
		return builder.build().entries().stream().map(entry -> entry.receiptHandle()).toList();
	}

	@SuppressWarnings("unchecked")
	private static Consumer<ChangeMessageVisibilityBatchRequest.Builder> anyBatchRequestCustomizer() {
		return any(Consumer.class);
	}

}
