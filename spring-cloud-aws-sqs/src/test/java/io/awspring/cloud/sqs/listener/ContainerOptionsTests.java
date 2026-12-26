/*
 * Copyright 2013-2025 the original author or authors.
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
package io.awspring.cloud.sqs.listener;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.mock;

import io.awspring.cloud.sqs.listener.acknowledgement.AcknowledgementOrdering;
import io.awspring.cloud.sqs.listener.acknowledgement.handler.AcknowledgementMode;
import io.awspring.cloud.sqs.support.converter.MessagingMessageConverter;
import io.awspring.cloud.sqs.support.observation.SqsListenerObservation;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.task.TaskExecutor;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.BackOffExecution;
import org.springframework.util.backoff.FixedBackOff;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

/**
 * Tests for {@link SqsContainerOptions}.
 *
 * @author Tomaz Fernandes
 * @author Richard Fearn
 */
class ContainerOptionsTests {

	@Test
	void shouldDefaultToCreateQueues() {
		SqsContainerOptions options = SqsContainerOptions.builder().build();
		assertThat(options.getQueueNotFoundStrategy()).isEqualTo(QueueNotFoundStrategy.CREATE);
	}

	@Test
	void shouldHaveSameValuesAfterBuilder() {
		SqsContainerOptions options = SqsContainerOptions.builder().build();
		SqsContainerOptions builtCopy = options.toBuilder().build();
		assertThat(options).usingRecursiveComparison().isEqualTo(builtCopy);
	}

	@Test
	void shouldCreateCopy() {
		SqsContainerOptions options = SqsContainerOptions.builder().build();
		SqsContainerOptions copy = options.createCopy();
		assertThat(options).usingRecursiveComparison().isEqualTo(copy);
	}

	@Test
	void shouldCreateCopyOfBuilder() {
		SqsContainerOptionsBuilder builder = createConfiguredBuilder();
		SqsContainerOptionsBuilder copy = builder.createCopy();
		assertThat(copy).usingRecursiveComparison().isEqualTo(builder);
	}

	@Test
	@SuppressWarnings("unchecked")
	void shouldCreateCopyOfBuilderWithCustomMessageConverter() {
		MessagingMessageConverter<Object> converter = mock(MessagingMessageConverter.class);
		SqsContainerOptionsBuilder builder = createConfiguredBuilder().messageConverter(converter);
		SqsContainerOptionsBuilder copy = builder.createCopy();
		assertThat(copy.build().getMessageConverter()).isSameAs(converter);
	}

	@Test
	void shouldCreateCopyOfBuilderBeforeMaxMessagesPerPollValidation() {
		SqsContainerOptionsBuilder copy = SqsContainerOptions.builder().maxMessagesPerPoll(11).createCopy();
		SqsContainerOptions options = copy.maxConcurrentMessages(11).build();
		assertThat(options.getMaxMessagesPerPoll()).isEqualTo(11);
		assertThat(options.getMaxConcurrentMessages()).isEqualTo(11);
	}

	@Test
	void shouldHaveSameFieldsInBuilder() {
		SqsContainerOptions options = createConfiguredOptions();
		SqsContainerOptionsBuilder builtCopy = options.toBuilder();
		assertThat(options).usingRecursiveComparison().isEqualTo(builtCopy);
	}

	@Test
	@SuppressWarnings("unchecked")
	void shouldCopyBuilderStateWithCustomMessageConverter() {
		MessagingMessageConverter<Object> converter = mock(MessagingMessageConverter.class);
		SqsContainerOptionsBuilder source = createConfiguredBuilder().messageConverter(converter);
		SqsContainerOptionsBuilder target = SqsContainerOptions.builder();
		target.fromBuilder(source);
		SqsContainerOptions copiedOptions = target.build();
		SqsContainerOptions expectedOptions = source.build();
		assertThat(copiedOptions).usingRecursiveComparison().isEqualTo(expectedOptions);
		assertThat(copiedOptions.getMessageConverter()).isSameAs(converter);
	}

	@Test
	void shouldSetMessageAttributeNames() {
		List<String> messageAttributeNames = Arrays.asList("name-1", "name-2");
		SqsContainerOptions options = SqsContainerOptions.builder().messageAttributeNames(messageAttributeNames)
				.build();
		assertThat(options.getMessageAttributeNames()).containsExactlyElementsOf(messageAttributeNames);
	}

	@Test
	void shouldSetMessageSystemAttributeNames() {
		List<MessageSystemAttributeName> attributeNames = Arrays.asList(MessageSystemAttributeName.MESSAGE_GROUP_ID,
				MessageSystemAttributeName.MESSAGE_DEDUPLICATION_ID);
		SqsContainerOptions options = SqsContainerOptions.builder().messageSystemAttributeNames(attributeNames).build();
		assertThat(options.getMessageSystemAttributeNames()).containsExactlyInAnyOrderElementsOf(
				attributeNames.stream().map(MessageSystemAttributeName::toString).collect(Collectors.toList()));
	}

	@Test
	void shouldSetTaskExecutor() {
		TaskExecutor executor = mock(TaskExecutor.class);
		SqsContainerOptions options = SqsContainerOptions.builder().componentsTaskExecutor(executor).build();
		assertThat(options.getComponentsTaskExecutor()).isEqualTo(executor);
	}

	@Test
	void shouldSetPollBackOff() {
		BackOff pollBackOff = new FixedBackOff();
		SqsContainerOptions options = SqsContainerOptions.builder().pollBackOff(pollBackOff).build();
		assertThat(options.getPollBackOff()).isEqualTo(pollBackOff);
	}

	@Test
	void shouldUseExponentialPollBackOffByDefault() {
		BackOffExecution execution = SqsContainerOptions.builder().build().getPollBackOff().start();
		assertThat(List.of(execution.nextBackOff(), execution.nextBackOff(), execution.nextBackOff(),
				execution.nextBackOff(), execution.nextBackOff(), execution.nextBackOff()))
				.containsExactly(1000L, 2000L, 4000L, 8000L, 10000L, 10000L);
	}

	@Test
	void shouldSetQueueNotFoundStrategy() {
		SqsContainerOptions options = SqsContainerOptions.builder().queueNotFoundStrategy(QueueNotFoundStrategy.FAIL)
				.build();
		assertThat(options.getQueueNotFoundStrategy()).isEqualTo(QueueNotFoundStrategy.FAIL);
	}

	@SuppressWarnings("unchecked")
	@Test
	void shouldSetMessageConverter() {
		MessagingMessageConverter<Object> converter = mock(MessagingMessageConverter.class);
		SqsContainerOptions options = SqsContainerOptions.builder().messageConverter(converter).build();
		assertThat(options.getMessageConverter()).isEqualTo(converter);
	}

	@Test
	void shouldSetObservationRegistry() {
		ObservationRegistry observationRegistry = ObservationRegistry.create();
		SqsContainerOptions options = SqsContainerOptions.builder().observationRegistry(observationRegistry).build();
		assertThat(options.getObservationRegistry()).isEqualTo(observationRegistry);
	}

	@Test
	void shouldSetObservationConvention() {
		SqsListenerObservation.Convention observationConvention = mock(SqsListenerObservation.Convention.class);
		SqsContainerOptions options = SqsContainerOptions.builder().observationConvention(observationConvention)
				.build();
		assertThat(options.getObservationConvention()).isEqualTo(observationConvention);
	}

	@Test
	void shouldDefaultToNoopObservationRegistry() {
		SqsContainerOptions options = SqsContainerOptions.builder().build();
		assertThat(options.getObservationRegistry().isNoop()).isTrue();
	}

	@ParameterizedTest
	@ValueSource(ints = { 4, 5 })
	void shouldAcceptValidMaxMessagesPerPoll(final int maxMessagesPerPoll) {

		final SqsContainerOptions options = SqsContainerOptions.builder().maxMessagesPerPoll(maxMessagesPerPoll)
				.maxConcurrentMessages(5).build();

		assertThat(options.getMaxMessagesPerPoll()).isEqualTo(maxMessagesPerPoll);
		assertThat(options.getMaxConcurrentMessages()).isEqualTo(5);
	}

	@Test
	void shouldRejectInvalidMaxMessagesPerPoll() {

		final Throwable exception = catchThrowable(
				() -> SqsContainerOptions.builder().maxMessagesPerPoll(6).maxConcurrentMessages(5).build());

		assertThat(exception).isInstanceOf(IllegalArgumentException.class)
				.hasMessage("maxMessagesPerPoll should be less than or equal to maxConcurrentMessages. "
						+ "Values provided: 6 and 5 respectively");
	}

	private SqsContainerOptions createConfiguredOptions() {
		return createConfiguredBuilder().build();
	}

	private SqsContainerOptionsBuilder createConfiguredBuilder() {
		ObservationRegistry observationRegistry = ObservationRegistry.create();
		SqsListenerObservation.Convention observationConvention = mock(SqsListenerObservation.Convention.class);

		return SqsContainerOptions.builder().acknowledgementShutdownTimeout(Duration.ofSeconds(7))
				.messageVisibility(Duration.ofSeconds(11))
				.pollBackOff(new FixedBackOff(1000, FixedBackOff.UNLIMITED_ATTEMPTS))
				.queueAttributeNames(Collections.singletonList(QueueAttributeName.QUEUE_ARN))
				.messageSystemAttributeNames(Collections.singletonList(MessageSystemAttributeName.MESSAGE_GROUP_ID))
				.messageAttributeNames(Collections.singletonList("my-attribute"))
				.acknowledgementOrdering(AcknowledgementOrdering.ORDERED_BY_GROUP)
				.queueNotFoundStrategy(QueueNotFoundStrategy.FAIL).acknowledgementThreshold(12)
				.maxConcurrentMessages(39).pollTimeout(Duration.ofSeconds(13))
				.acknowledgementMode(AcknowledgementMode.MANUAL).acknowledgementResultTaskExecutor(Runnable::run)
				.backPressureMode(BackPressureMode.ALWAYS_POLL_MAX_MESSAGES).componentsTaskExecutor(Runnable::run)
				.listenerMode(ListenerMode.BATCH).maxDelayBetweenPolls(Duration.ofSeconds(16))
				.observationRegistry(observationRegistry).observationConvention(observationConvention);
	}

}
