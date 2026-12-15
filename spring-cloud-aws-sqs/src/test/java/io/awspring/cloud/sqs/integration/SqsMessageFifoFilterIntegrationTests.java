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

import static org.assertj.core.api.Assertions.assertThat;

import io.awspring.cloud.sqs.annotation.SqsListener;
import io.awspring.cloud.sqs.config.SqsBootstrapConfiguration;
import io.awspring.cloud.sqs.config.SqsMessageListenerContainerFactory;
import io.awspring.cloud.sqs.listener.SqsHeaders;
import io.awspring.cloud.sqs.operations.SqsTemplate;
import io.awspring.cloud.sqs.support.filter.MessageFilter;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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
import org.springframework.messaging.support.MessageBuilder;

@SpringBootTest
class SqsMessageFifoFilterIntegrationTests extends BaseSqsIntegrationTests {

	private static final Logger logger = LoggerFactory.getLogger(SqsMessageFifoFilterIntegrationTests.class);

	private static final String FILTER_QUEUE_FIFO = "filter-queue-test.fifo";

	private static final String FIFO_FACTORY = "fifoFilteringFactory";

	@Autowired
	SqsTemplate sqsTemplate;

	@Autowired
	LatchContainer latch;

	@Autowired
	FilteringOrderedListener orderedListener;

	record SampleRecord(String propertyOne, String propertyTwo) {
	}

	@BeforeAll
	static void setupQueues() {
		createFifoQueue(createAsyncClient(), FILTER_QUEUE_FIFO).join();
	}

	@Test
	void shouldPreserveOrderAndFilterMessagesInFifo() throws Exception {
		sqsTemplate.send(FILTER_QUEUE_FIFO,
				MessageBuilder.withPayload(new SampleRecord("Hello", "A1"))
						.setHeader(SqsHeaders.MessageSystemAttributes.SQS_MESSAGE_GROUP_ID_HEADER, "g1")
						.setHeader(SqsHeaders.MessageSystemAttributes.SQS_MESSAGE_DEDUPLICATION_ID_HEADER,
								UUID.randomUUID().toString())
						.build());
		sqsTemplate.send(FILTER_QUEUE_FIFO,
				MessageBuilder.withPayload(new SampleRecord("NotHello", "A2"))
						.setHeader(SqsHeaders.MessageSystemAttributes.SQS_MESSAGE_GROUP_ID_HEADER, "g1")
						.setHeader(SqsHeaders.MessageSystemAttributes.SQS_MESSAGE_DEDUPLICATION_ID_HEADER,
								UUID.randomUUID().toString())
						.build());
		sqsTemplate.send(FILTER_QUEUE_FIFO,
				MessageBuilder.withPayload(new SampleRecord("Hello", "A3"))
						.setHeader(SqsHeaders.MessageSystemAttributes.SQS_MESSAGE_GROUP_ID_HEADER, "g1")
						.setHeader(SqsHeaders.MessageSystemAttributes.SQS_MESSAGE_DEDUPLICATION_ID_HEADER,
								UUID.randomUUID().toString())
						.build());

		assertThat(latch.pass.await(30, TimeUnit.SECONDS)).isTrue();
		assertThat(orderedListener.receivedOrder).containsExactly("A1", "A3");
	}

	@Import(SqsBootstrapConfiguration.class)
	@Configuration
	static class Config {

		@Bean(name = FIFO_FACTORY)
		SqsMessageListenerContainerFactory<SampleRecord> fifoFactory() {
			return SqsMessageListenerContainerFactory.<SampleRecord> builder().configure(o -> {
				o.messageFilter(new AllowHelloOnlyFilter());
				o.maxMessagesPerPoll(10);
			}).sqsAsyncClientSupplier(BaseSqsIntegrationTests::createAsyncClient).build();
		}

		@Bean
		SqsTemplate sqsTemplate() {
			return SqsTemplate.builder().sqsAsyncClient(BaseSqsIntegrationTests.createAsyncClient()).build();
		}

		@Bean
		FilteringOrderedListener orderedListener() {
			return new FilteringOrderedListener();
		}

		@Bean
		LatchContainer latch() {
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

	static class FilteringOrderedListener {

		@Autowired
		LatchContainer latch;

		final List<String> receivedOrder = new CopyOnWriteArrayList<>();

		@SqsListener(queueNames = FILTER_QUEUE_FIFO, id = "filter-fifo", factory = FIFO_FACTORY)
		void listen(SampleRecord record) {
			logger.debug("Received (fifo): {}", record);
			receivedOrder.add(record.propertyTwo());
			latch.pass.countDown();
		}

	}

	static class LatchContainer {

		final CountDownLatch pass = new CountDownLatch(2);

	}

}
