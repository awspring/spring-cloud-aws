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

import io.awspring.cloud.sqs.listener.SqsContainerOptionsBuilder;
import org.springframework.boot.context.properties.PropertyMapper;
import org.springframework.util.Assert;

/**
 * Applies the container related {@link SqsProperties} to a {@link SqsContainerOptionsBuilder}.
 * <p>
 * The auto-configured {@code SqsMessageListenerContainerFactory} uses this class, so a custom factory or container
 * configured with the same instance honors the same {@code spring.cloud.aws.sqs.*} properties. Properties that are not
 * set are skipped, leaving the corresponding container defaults untouched.
 * <p>
 * Only the options that map directly to {@link SqsProperties} are applied. Observation, virtual thread executors and
 * the message converter are not part of it.
 *
 * @author Jaeyeon Cho
 * @since 4.3.0
 */
public final class SqsContainerOptionsConfigurer {

	private final SqsProperties sqsProperties;

	/**
	 * Create a new instance.
	 * @param sqsProperties the properties to read the container options from
	 */
	public SqsContainerOptionsConfigurer(SqsProperties sqsProperties) {
		Assert.notNull(sqsProperties, "sqsProperties is required");
		this.sqsProperties = sqsProperties;
	}

	/**
	 * Apply the container related {@link SqsProperties} to the given builder.
	 * @param options the builder to configure
	 */
	public void configure(SqsContainerOptionsBuilder options) {
		Assert.notNull(options, "options is required");
		PropertyMapper mapper = PropertyMapper.get();
		mapper.from(this.sqsProperties.getQueueNotFoundStrategy()).to(options::queueNotFoundStrategy);
		mapper.from(this.sqsProperties.getListener().getMaxConcurrentMessages()).to(options::maxConcurrentMessages);
		mapper.from(this.sqsProperties.getListener().getMaxMessagesPerPoll()).to(options::maxMessagesPerPoll);
		mapper.from(this.sqsProperties.getListener().getPollTimeout()).to(options::pollTimeout);
		mapper.from(this.sqsProperties.getListener().getMaxDelayBetweenPolls()).to(options::maxDelayBetweenPolls);
		mapper.from(this.sqsProperties.getListener().getAutoStartup()).to(options::autoStartup);
		mapper.from(this.sqsProperties.getConvertMessageIdToUuid()).to(options::convertMessageIdToUuid);
	}

}
