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
package io.awspring.cloud.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import software.amazon.awssdk.services.sqs.model.GetQueueAttributesRequest;
import software.amazon.awssdk.services.sqs.model.GetQueueAttributesResponse;
import software.amazon.awssdk.services.sqs.model.GetQueueUrlRequest;
import software.amazon.awssdk.services.sqs.model.GetQueueUrlResponse;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;
import software.amazon.awssdk.services.sqs.model.QueueDoesNotExistException;

/**
 * Tests for {@link SqsAsyncClientQueueResolver}.
 *
 * @author Dominik Kovács
 */
class SqsAsyncClientQueueResolverTests {

	private static final String QUEUE_URL = "https://sqs.eu-west-1.amazonaws.com/123456789012/reminders";

	private static final String QUEUE_ARN = "arn:aws:sqs:eu-west-1:123456789012:reminders";

	private static final SqsQueue QUEUE = new SqsQueue(QUEUE_ARN, QUEUE_URL);

	private final SqsAsyncClient sqsAsyncClient = mock(SqsAsyncClient.class);

	private final SqsAsyncClientQueueResolver resolver = new SqsAsyncClientQueueResolver(this.sqsAsyncClient);

	@BeforeEach
	void stubSqs() {
		when(this.sqsAsyncClient.getQueueUrl(any(GetQueueUrlRequest.class))).thenReturn(
				CompletableFuture.completedFuture(GetQueueUrlResponse.builder().queueUrl(QUEUE_URL).build()));
		when(this.sqsAsyncClient.getQueueAttributes(any(GetQueueAttributesRequest.class)))
				.thenReturn(CompletableFuture.completedFuture(GetQueueAttributesResponse.builder()
						.attributes(Map.of(QueueAttributeName.QUEUE_ARN, QUEUE_ARN)).build()));
	}

	@Test
	void resolvesQueueNameThroughItsUrl() {
		assertThat(this.resolver.resolve("reminders")).isEqualTo(QUEUE);

		ArgumentCaptor<GetQueueUrlRequest> urlRequest = ArgumentCaptor.forClass(GetQueueUrlRequest.class);
		verify(this.sqsAsyncClient).getQueueUrl(urlRequest.capture());
		assertThat(urlRequest.getValue().queueName()).isEqualTo("reminders");
		assertThat(urlRequest.getValue().queueOwnerAWSAccountId()).isNull();
		ArgumentCaptor<GetQueueAttributesRequest> attributesRequest = ArgumentCaptor
				.forClass(GetQueueAttributesRequest.class);
		verify(this.sqsAsyncClient).getQueueAttributes(attributesRequest.capture());
		assertThat(attributesRequest.getValue().queueUrl()).isEqualTo(QUEUE_URL);
		assertThat(attributesRequest.getValue().attributeNames()).containsExactly(QueueAttributeName.QUEUE_ARN);
	}

	@Test
	void resolvesQueueUrlWithoutLookingUpTheUrl() {
		assertThat(this.resolver.resolve(QUEUE_URL)).isEqualTo(QUEUE);

		verify(this.sqsAsyncClient, never()).getQueueUrl(any(GetQueueUrlRequest.class));
	}

	@Test
	void resolvesAnHttpQueueUrl() {
		String localUrl = "http://localhost:4566/000000000000/reminders";

		assertThat(this.resolver.resolve(localUrl)).isEqualTo(new SqsQueue(QUEUE_ARN, localUrl));

		verify(this.sqsAsyncClient, never()).getQueueUrl(any(GetQueueUrlRequest.class));
	}

	@Test
	void resolvesQueueArnThroughTheOwnerAccount() {
		assertThat(this.resolver.resolve(QUEUE_ARN)).isEqualTo(QUEUE);

		ArgumentCaptor<GetQueueUrlRequest> urlRequest = ArgumentCaptor.forClass(GetQueueUrlRequest.class);
		verify(this.sqsAsyncClient).getQueueUrl(urlRequest.capture());
		assertThat(urlRequest.getValue().queueName()).isEqualTo("reminders");
		assertThat(urlRequest.getValue().queueOwnerAWSAccountId()).isEqualTo("123456789012");
		verify(this.sqsAsyncClient, never()).getQueueAttributes(any(GetQueueAttributesRequest.class));
	}

	@Test
	void rejectsAMalformedQueueArn() {
		assertThatThrownBy(() -> this.resolver.resolve("arn:aws:sqs:eu-west-1"))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("arn:aws:sqs:eu-west-1");
	}

	@Test
	void rejectsANonSqsArn() {
		String topicArn = "arn:aws:sns:eu-west-1:123456789012:topic";

		assertThatThrownBy(() -> this.resolver.resolve(topicArn)).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining(topicArn);
		verify(this.sqsAsyncClient, never()).getQueueUrl(any(GetQueueUrlRequest.class));
	}

	@Test
	void rejectsAnArnWithoutAccount() {
		String arn = "arn:aws:sqs:eu-west-1::reminders";

		assertThatThrownBy(() -> this.resolver.resolve(arn)).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining(arn);
		verify(this.sqsAsyncClient, never()).getQueueUrl(any(GetQueueUrlRequest.class));
	}

	@Test
	void cachesResolvedQueues() {
		this.resolver.resolve("reminders");
		this.resolver.resolve("reminders");

		verify(this.sqsAsyncClient, times(1)).getQueueUrl(any(GetQueueUrlRequest.class));
		verify(this.sqsAsyncClient, times(1)).getQueueAttributes(any(GetQueueAttributesRequest.class));
	}

	@Test
	void rethrowsTheSdkExceptionAndDoesNotCacheTheFailure() {
		QueueDoesNotExistException missing = QueueDoesNotExistException.builder().message("missing").build();
		when(this.sqsAsyncClient.getQueueUrl(any(GetQueueUrlRequest.class)))
				.thenReturn(CompletableFuture.failedFuture(missing));

		assertThatThrownBy(() -> this.resolver.resolve("missing")).isSameAs(missing);
		assertThatThrownBy(() -> this.resolver.resolve("missing")).isSameAs(missing);
		verify(this.sqsAsyncClient, times(2)).getQueueUrl(any(GetQueueUrlRequest.class));
	}

	@Test
	void failsWhenTheQueueHasNoArnAttribute() {
		when(this.sqsAsyncClient.getQueueAttributes(any(GetQueueAttributesRequest.class))).thenReturn(
				CompletableFuture.completedFuture(GetQueueAttributesResponse.builder().attributes(Map.of()).build()));

		assertThatThrownBy(() -> this.resolver.resolve("reminders")).isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("reminders");
	}

}
