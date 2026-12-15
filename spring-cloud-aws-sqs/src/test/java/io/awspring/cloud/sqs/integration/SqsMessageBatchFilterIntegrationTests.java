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
import io.awspring.cloud.sqs.listener.ListenerMode;
import io.awspring.cloud.sqs.operations.SqsTemplate;
import io.awspring.cloud.sqs.support.filter.MessageFilter;
import java.util.Collection;
import java.util.List;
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

@SpringBootTest
class SqsMessageBatchFilterIntegrationTests extends BaseSqsIntegrationTests {

	private static final Logger logger = LoggerFactory.getLogger(SqsMessageBatchFilterIntegrationTests.class);

	private static final String FILTER_QUEUE_BATCH = "filter-queue-batch";

	private static final String BATCH_FACTORY = "batchFilteringFactory";

	@Autowired
	SqsTemplate sqsTemplate;

	@Autowired
	LatchContainer latch;

	record SampleRecord(String propertyOne, String propertyTwo) {
	}

	@BeforeAll
	static void setupQueues() {
		createQueue(createAsyncClient(), FILTER_QUEUE_BATCH).join();
	}

	@Test
	void shouldDeliverOnlyAllowedMessagesInBatch() throws Exception {
		sqsTemplate.send(FILTER_QUEUE_BATCH, new SampleRecord("Hello", "world1"));
		sqsTemplate.send(FILTER_QUEUE_BATCH, new SampleRecord("NotHello", "world2"));
		sqsTemplate.send(FILTER_QUEUE_BATCH, new SampleRecord("Hello", "world3"));

		assertThat(latch.pass.await(10, TimeUnit.SECONDS)).isTrue();
		assertThat(latch.received).containsExactlyInAnyOrder("world1", "world3");
	}

	@Import(SqsBootstrapConfiguration.class)
	@Configuration
	static class Config {

		@Bean(name = BATCH_FACTORY)
		SqsMessageListenerContainerFactory<SampleRecord> batchFactory() {
			return SqsMessageListenerContainerFactory.<SampleRecord> builder().configure(o -> {
				o.messageFilter(new AllowHelloOnlyFilter());
				o.listenerMode(ListenerMode.BATCH);
				o.maxMessagesPerPoll(10);
			}).sqsAsyncClientSupplier(BaseSqsIntegrationTests::createAsyncClient).build();
		}

		@Bean
		SqsTemplate sqsTemplate() {
			return SqsTemplate.builder().sqsAsyncClient(BaseSqsIntegrationTests.createAsyncClient()).build();
		}

		@Bean
		FilteringBatchListener batchListener() {
			return new FilteringBatchListener();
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

	static class FilteringBatchListener {

		@Autowired
		LatchContainer latch;

		@SqsListener(queueNames = FILTER_QUEUE_BATCH, id = "filter-batch", factory = BATCH_FACTORY)
		void listen(List<SampleRecord> batch) {
			logger.debug("Received batch size={}", batch.size());
			batch.forEach(r -> {
				latch.received.add(r.propertyTwo());
				latch.pass.countDown();
			});
		}

	}

	static class LatchContainer {

		final CountDownLatch pass = new CountDownLatch(2);

		final List<String> received = new CopyOnWriteArrayList<>();

	}

}
