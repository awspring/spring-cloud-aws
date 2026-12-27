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
package io.awspring.cloud.autoconfigure.eventbridgev2;

import io.awspring.cloud.autoconfigure.AwsAsyncClientCustomizer;
import io.awspring.cloud.autoconfigure.core.AwsClientBuilderConfigurer;
import io.awspring.cloud.autoconfigure.core.AwsConnectionDetails;
import io.awspring.cloud.autoconfigure.core.CredentialsProviderAutoConfiguration;
import io.awspring.cloud.autoconfigure.core.RegionProviderAutoConfiguration;
import io.awspring.cloud.eventbridgev2.operations.EventBridgeOperations;
import io.awspring.cloud.eventbridgev2.operations.EventBridgeTemplate;
import io.awspring.cloud.eventbridgev2.support.observation.EventBridgeTemplateObservation;
import io.awspring.cloud.eventbridgev2.support.resolver.DefaultEventBusArnResolver;
import io.awspring.cloud.eventbridgev2.support.resolver.EventBusArnResolver;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import software.amazon.awssdk.services.eventbridgev2.EventBridgeV2AsyncClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link EnableAutoConfiguration Auto-configuration} for EventBridge V2 integration.
 *
 * @author Khaja Mohammed
 * @since 4.3.0
 */
@AutoConfiguration
@ConditionalOnClass({ EventBridgeV2AsyncClient.class, EventBridgeTemplate.class })
@EnableConfigurationProperties(EventBridgeV2Properties.class)
@AutoConfigureAfter({ CredentialsProviderAutoConfiguration.class, RegionProviderAutoConfiguration.class })
@ConditionalOnProperty(name = "spring.cloud.aws.eventbridgev2.enabled", havingValue = "true", matchIfMissing = true)
public class EventBridgeV2AutoConfiguration {

	private final EventBridgeV2Properties properties;

	public EventBridgeV2AutoConfiguration(EventBridgeV2Properties properties) {
		this.properties = properties;
	}

	@ConditionalOnMissingBean
	@Bean
	public EventBridgeV2AsyncClient eventBridgeV2AsyncClient(AwsClientBuilderConfigurer awsClientBuilderConfigurer,
			ObjectProvider<EventBridgeV2AsyncClientCustomizer> eventBridgeV2AsyncClientCustomizers,
			ObjectProvider<AwsAsyncClientCustomizer> awsAsyncClientCustomizers,
			ObjectProvider<AwsConnectionDetails> connectionDetails) {
		return awsClientBuilderConfigurer.configureAsyncClient(EventBridgeV2AsyncClient.builder(), this.properties,
				connectionDetails.getIfAvailable(), eventBridgeV2AsyncClientCustomizers.orderedStream(),
				awsAsyncClientCustomizers.orderedStream()).build();
	}

	@ConditionalOnMissingBean
	@Bean
	public EventBusArnResolver eventBusArnResolver(EventBridgeV2AsyncClient eventBridgeV2AsyncClient) {
		return new DefaultEventBusArnResolver(eventBridgeV2AsyncClient, this.properties.getEventBusNotFoundStrategy());
	}

	@ConditionalOnMissingBean(EventBridgeOperations.class)
	@Bean
	public EventBridgeTemplate eventBridgeTemplate(EventBridgeV2AsyncClient eventBridgeV2AsyncClient,
			EventBusArnResolver eventBusArnResolver, ObjectProvider<JsonMapper> jsonMapper,
			ObjectProvider<ObservationRegistry> observationRegistry,
			ObjectProvider<EventBridgeTemplateObservation.Convention> observationConvention) {
		EventBridgeTemplate template = new EventBridgeTemplate(eventBridgeV2AsyncClient, eventBusArnResolver,
				jsonMapper.getIfAvailable(JsonMapper::new));
		template.setDefaultEventBus(this.properties.getDefaultEventBus());
		template.setDefaultSource(this.properties.getDefaultSource());
		if (this.properties.isObservationEnabled()) {
			observationRegistry.ifAvailable(template::setObservationRegistry);
			observationConvention.ifAvailable(template::setObservationConvention);
		}
		return template;
	}

}
