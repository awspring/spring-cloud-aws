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

import static org.assertj.core.api.AssertionsForClassTypes.assertThat;

import io.awspring.cloud.sqs.annotation.SqsListener;
import io.awspring.cloud.sqs.config.SqsBootstrapConfiguration;
import io.awspring.cloud.sqs.config.SqsMessageListenerContainerFactory;
import io.awspring.cloud.sqs.operations.SqsTemplate;
import io.awspring.cloud.sqs.support.filter.MessageFilter;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.messaging.Message;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

@SpringBootTest
public class SqsMessageFilterIntegrationTests extends BaseSqsIntegrationTests {

	private static final Logger logger = LoggerFactory.getLogger(SqsMessageFilterIntegrationTests.class);

	private static final String FILTER_QUEUE_PASS = "filter-queue-pass";

	private static final String FILTER_QUEUE_BLOCK = "filter-queue-block";

	private static final String FILTER_QUEUE_ACK = "filter-queue-ack";

	private static final String FILTER_QUEUE_FAILING = "filter-queue-failing";

	private static final String FILTERING_FACTORY = "filteringFactory";

	private static final String ACK_CHECK_FACTORY = "ackCheckFilteringFactory";

	private static final String FAILING_FACTORY = "failingFilteringFactory";

	@Autowired
	LatchContainer latchContainer;

	@Autowired
	SqsTemplate sqsTemplate;

	@BeforeAll
	static void setupQueues() {
		SqsAsyncClient client = createAsyncClient();
		CompletableFuture
				.allOf(createQueue(client, FILTER_QUEUE_PASS), createQueue(client, FILTER_QUEUE_BLOCK),
						createQueue(client, FILTER_QUEUE_ACK, Map.of(QueueAttributeName.VISIBILITY_TIMEOUT, "3")),
						createQueue(client, FILTER_QUEUE_FAILING, Map.of(QueueAttributeName.VISIBILITY_TIMEOUT, "1")))
				.join();
	}

	record SampleRecord(String propertyOne, String propertyTwo) {
	}

	@Test
	void shouldReceiveMessageThatPassesProcess() throws Exception {
		sqsTemplate.send(FILTER_QUEUE_PASS, new SampleRecord("Hello", "Accepted"));
		assertThat(latchContainer.latchForPass.await(10, TimeUnit.SECONDS)).isTrue();
	}

	@Test
	void shouldNotReceiveMessageThatFailsProcess() throws Exception {
		sqsTemplate.send(FILTER_QUEUE_BLOCK, new SampleRecord("NotHello", "Rejected"));
		assertThat(latchContainer.latchForBlock.await(10, TimeUnit.SECONDS)).isFalse();
	}

	@Test
	void shouldAcknowledgeFilteredOutMessageAndKeepPolling() throws Exception {
		sqsTemplate.send(FILTER_QUEUE_ACK, new SampleRecord("NotHello", "Rejected"));
		assertThat(latchContainer.latchForRejected.await(30, TimeUnit.SECONDS)).isTrue();
		// One permit only: the accepted message is received only if the rejected one released its permit
		sqsTemplate.send(FILTER_QUEUE_ACK, new SampleRecord("Hello", "Accepted"));
		assertThat(latchContainer.latchForAckCheck.await(30, TimeUnit.SECONDS)).isTrue();
		// Visibility timeout is 3 seconds: a rejected message that was not acknowledged would be filtered again
		Thread.sleep(8000);
		assertThat(latchContainer.rejectedFilterCount.get()).isEqualTo(1);
	}

	@Test
	void shouldRedeliverMessageWhenFilterFails() throws Exception {
		sqsTemplate.send(FILTER_QUEUE_FAILING, new SampleRecord("Hello", "Accepted"));
		// One permit only: the message is received again only if the failed filter released its permit
		assertThat(latchContainer.latchForFailing.await(30, TimeUnit.SECONDS)).isTrue();
		assertThat(latchContainer.filterFailed.get()).isTrue();
	}

	@Import(SqsBootstrapConfiguration.class)
	@Configuration
	static class FilterTestConfig {

		@Bean(name = FILTERING_FACTORY)
		SqsMessageListenerContainerFactory<SampleRecord> messageFilterFactory() {
			return SqsMessageListenerContainerFactory.<SampleRecord> builder()
					.configure(options -> options.messageFilter(new AllowHelloOnlyFilter()))
					.sqsAsyncClientSupplier(BaseSqsIntegrationTests::createAsyncClient).build();
		}

		@Bean(name = ACK_CHECK_FACTORY)
		SqsMessageListenerContainerFactory<SampleRecord> ackCheckFilterFactory(LatchContainer latchContainer) {
			MessageFilter<SampleRecord> filter = messages -> messages.stream().filter(msg -> {
				boolean accepted = "Hello".equals(msg.getPayload().propertyOne());
				if (!accepted) {
					latchContainer.rejectedFilterCount.incrementAndGet();
					latchContainer.latchForRejected.countDown();
				}
				return accepted;
			}).collect(Collectors.toList());
			return SqsMessageListenerContainerFactory.<SampleRecord> builder()
					.configure(options -> options.messageFilter(filter).maxConcurrentMessages(1).maxMessagesPerPoll(1))
					.sqsAsyncClientSupplier(BaseSqsIntegrationTests::createAsyncClient).build();
		}

		@Bean(name = FAILING_FACTORY)
		SqsMessageListenerContainerFactory<SampleRecord> failingFilterFactory(LatchContainer latchContainer) {
			MessageFilter<SampleRecord> filter = messages -> {
				if (latchContainer.filterFailed.compareAndSet(false, true)) {
					throw new IllegalStateException("Expected exception from filter");
				}
				return messages;
			};
			return SqsMessageListenerContainerFactory.<SampleRecord> builder()
					.configure(options -> options.messageFilter(filter).maxConcurrentMessages(1).maxMessagesPerPoll(1))
					.sqsAsyncClientSupplier(BaseSqsIntegrationTests::createAsyncClient).build();
		}

		@Bean
		FilteringListenerAckCheck filteringListenerAckCheck() {
			return new FilteringListenerAckCheck();
		}

		@Bean
		FilteringListenerFailing filteringListenerFailing() {
			return new FilteringListenerFailing();
		}

		@Bean
		SqsTemplate sqsTemplate() {
			return SqsTemplate.builder().sqsAsyncClient(BaseSqsIntegrationTests.createAsyncClient()).build();
		}

		@Bean
		FilteringListenerPass filteringListenerPass() {
			return new FilteringListenerPass();
		}

		@Bean
		FilteringListenerBlock filteringListenerBlock() {
			return new FilteringListenerBlock();
		}

		@Bean
		LatchContainer latchContainer() {
			return new LatchContainer();
		}
	}

	static class AllowHelloOnlyFilter implements MessageFilter<SampleRecord> {

		@Override
		public Collection<Message<SampleRecord>> filter(Collection<Message<SampleRecord>> messages) {
			return messages.stream().filter(msg -> {
				SampleRecord p = msg.getPayload();
				logger.debug("Filtering message: {}", p);
				return "Hello".equals(p.propertyOne());
			}).collect(Collectors.toList());
		}

	}

	static class FilteringListenerPass {

		@Autowired
		LatchContainer latchContainer;

		@SqsListener(queueNames = FILTER_QUEUE_PASS, id = "filter-pass", factory = FILTERING_FACTORY)
		void listen(SampleRecord record) {
			logger.debug("Received (pass): {}", record);
			latchContainer.latchForPass.countDown();
		}

	}

	static class FilteringListenerBlock {

		@Autowired
		LatchContainer latchContainer;

		@SqsListener(queueNames = FILTER_QUEUE_BLOCK, id = "filter-block", factory = FILTERING_FACTORY)
		void listen(SampleRecord record) {
			logger.debug("Received (block): {}", record);
			latchContainer.latchForBlock.countDown();
		}

	}

	static class FilteringListenerAckCheck {

		@Autowired
		LatchContainer latchContainer;

		@SqsListener(queueNames = FILTER_QUEUE_ACK, id = "filter-ack-check", factory = ACK_CHECK_FACTORY)
		void listen(SampleRecord record) {
			logger.debug("Received (ack check): {}", record);
			latchContainer.latchForAckCheck.countDown();
		}

	}

	static class FilteringListenerFailing {

		@Autowired
		LatchContainer latchContainer;

		@SqsListener(queueNames = FILTER_QUEUE_FAILING, id = "filter-failing", factory = FAILING_FACTORY)
		void listen(SampleRecord record) {
			logger.debug("Received (failing filter): {}", record);
			latchContainer.latchForFailing.countDown();
		}

	}

	static class LatchContainer {

		final CountDownLatch latchForPass = new CountDownLatch(1);

		final CountDownLatch latchForBlock = new CountDownLatch(1);

		final CountDownLatch latchForRejected = new CountDownLatch(1);

		final CountDownLatch latchForAckCheck = new CountDownLatch(1);

		final CountDownLatch latchForFailing = new CountDownLatch(1);

		final AtomicInteger rejectedFilterCount = new AtomicInteger();

		final AtomicBoolean filterFailed = new AtomicBoolean();

	}

}
