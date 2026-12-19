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
package io.awspring.cloud.autoconfigure.scheduler;

import io.awspring.cloud.autoconfigure.AwsSyncClientCustomizer;
import io.awspring.cloud.autoconfigure.core.AwsClientBuilderConfigurer;
import io.awspring.cloud.autoconfigure.core.AwsConnectionDetails;
import io.awspring.cloud.autoconfigure.core.CredentialsProviderAutoConfiguration;
import io.awspring.cloud.autoconfigure.core.RegionProviderAutoConfiguration;
import io.awspring.cloud.autoconfigure.sqs.SqsAutoConfiguration;
import io.awspring.cloud.scheduler.SchedulerOperations;
import io.awspring.cloud.scheduler.SchedulerTemplate;
import io.awspring.cloud.scheduler.SchedulerTemplateObservation;
import io.awspring.cloud.scheduler.SqsAsyncClientQueueResolver;
import io.awspring.cloud.scheduler.SqsQueueResolver;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.services.scheduler.SchedulerClient;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link org.springframework.boot.autoconfigure.EnableAutoConfiguration Auto-configuration} for Amazon EventBridge
 * Scheduler: a {@link SchedulerClient}, a {@link SchedulerTemplate} and, if an {@link SqsAsyncClient} bean exists, an
 * {@link SqsAsyncClientQueueResolver}.
 *
 * @author Dominik Kovács
 * @since 4.3.0
 */
@AutoConfiguration(after = { CredentialsProviderAutoConfiguration.class, RegionProviderAutoConfiguration.class,
		SqsAutoConfiguration.class })
@EnableConfigurationProperties(SchedulerProperties.class)
@ConditionalOnClass({ SchedulerClient.class, SchedulerTemplate.class })
@ConditionalOnProperty(name = "spring.cloud.aws.scheduler.enabled", havingValue = "true", matchIfMissing = true)
public class SchedulerAutoConfiguration {

	@Bean
	@ConditionalOnMissingBean
	public SchedulerClient schedulerClient(SchedulerProperties properties,
			AwsClientBuilderConfigurer awsClientBuilderConfigurer,
			ObjectProvider<AwsConnectionDetails> connectionDetails,
			ObjectProvider<SchedulerClientCustomizer> schedulerClientCustomizers,
			ObjectProvider<AwsSyncClientCustomizer> awsSyncClientCustomizers) {
		return awsClientBuilderConfigurer
				.configureSyncClient(SchedulerClient.builder(), properties, connectionDetails.getIfAvailable(),
						schedulerClientCustomizers.orderedStream(), awsSyncClientCustomizers.orderedStream())
				.build();
	}

	@Bean
	@ConditionalOnMissingBean(SchedulerOperations.class)
	public SchedulerTemplate schedulerTemplate(SchedulerClient schedulerClient, SchedulerProperties properties,
			ObjectProvider<JsonMapper> jsonMapper, ObjectProvider<SqsQueueResolver> queueResolver,
			ObjectProvider<ObservationRegistry> observationRegistry,
			ObjectProvider<SchedulerTemplateObservation.Convention> observationConvention) {
		SchedulerTemplate.Builder builder = SchedulerTemplate.builder().schedulerClient(schedulerClient)
				.jsonMapper(jsonMapper.getIfAvailable(JsonMapper::new)).defaultGroupName(properties.getGroupName());
		String roleArn = properties.getRoleArn();
		if (StringUtils.hasText(roleArn)) {
			builder.defaultRoleArn(roleArn);
		}
		queueResolver.ifAvailable(builder::queueResolver);
		if (properties.isObservationEnabled()) {
			observationRegistry.ifAvailable(builder::observationRegistry);
			observationConvention.ifAvailable(builder::observationConvention);
		}
		return builder.build();
	}

	@Configuration(proxyBeanMethods = false)
	@ConditionalOnClass(SqsAsyncClient.class)
	@ConditionalOnBean(SqsAsyncClient.class)
	static class SqsQueueResolverConfiguration {

		@Bean
		@ConditionalOnMissingBean
		SqsQueueResolver sqsQueueResolver(SqsAsyncClient sqsAsyncClient) {
			return new SqsAsyncClientQueueResolver(sqsAsyncClient);
		}

	}

}
