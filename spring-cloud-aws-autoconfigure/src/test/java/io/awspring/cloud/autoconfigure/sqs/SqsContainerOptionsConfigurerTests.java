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
package io.awspring.cloud.autoconfigure.sqs;

import static org.assertj.core.api.Assertions.assertThat;

import io.awspring.cloud.sqs.listener.QueueNotFoundStrategy;
import io.awspring.cloud.sqs.listener.SqsContainerOptions;
import io.awspring.cloud.sqs.listener.SqsContainerOptionsBuilder;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link SqsContainerOptionsConfigurer}.
 *
 * @author Jaeyeon Cho
 */
class SqsContainerOptionsConfigurerTests {

	@Test
	void appliesAllSqsProperties() {
		SqsProperties properties = new SqsProperties();
		properties.setQueueNotFoundStrategy(QueueNotFoundStrategy.FAIL);
		properties.setConvertMessageIdToUuid(false);
		properties.getListener().setMaxConcurrentMessages(77);
		properties.getListener().setMaxMessagesPerPoll(3);
		properties.getListener().setPollTimeout(Duration.ofSeconds(7));
		properties.getListener().setMaxDelayBetweenPolls(Duration.ofSeconds(9));
		properties.getListener().setAutoStartup(false);

		SqsContainerOptions options = configure(properties);

		assertThat(options.getQueueNotFoundStrategy()).isEqualTo(QueueNotFoundStrategy.FAIL);
		assertThat(options.getConvertMessageIdToUuid()).isFalse();
		assertThat(options.getMaxConcurrentMessages()).isEqualTo(77);
		assertThat(options.getMaxMessagesPerPoll()).isEqualTo(3);
		assertThat(options.getPollTimeout()).isEqualTo(Duration.ofSeconds(7));
		assertThat(options.getMaxDelayBetweenPolls()).isEqualTo(Duration.ofSeconds(9));
		assertThat(options.isAutoStartup()).isFalse();
	}

	@Test
	void keepsContainerDefaultsForUnsetProperties() {
		SqsContainerOptions defaults = SqsContainerOptions.builder().build();

		SqsContainerOptions options = configure(new SqsProperties());

		assertThat(options.getQueueNotFoundStrategy()).isEqualTo(defaults.getQueueNotFoundStrategy());
		assertThat(options.getMaxConcurrentMessages()).isEqualTo(defaults.getMaxConcurrentMessages());
		assertThat(options.getMaxMessagesPerPoll()).isEqualTo(defaults.getMaxMessagesPerPoll());
		assertThat(options.getPollTimeout()).isEqualTo(defaults.getPollTimeout());
		assertThat(options.getMaxDelayBetweenPolls()).isEqualTo(defaults.getMaxDelayBetweenPolls());
		assertThat(options.isAutoStartup()).isEqualTo(defaults.isAutoStartup());
		assertThat(options.getConvertMessageIdToUuid()).isEqualTo(defaults.getConvertMessageIdToUuid());
	}

	private static SqsContainerOptions configure(SqsProperties properties) {
		SqsContainerOptionsBuilder builder = SqsContainerOptions.builder();
		new SqsContainerOptionsConfigurer(properties).configure(builder);
		return builder.build();
	}

}
