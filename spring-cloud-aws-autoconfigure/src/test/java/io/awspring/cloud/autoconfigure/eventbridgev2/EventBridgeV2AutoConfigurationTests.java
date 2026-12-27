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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.awspring.cloud.autoconfigure.ConfiguredAwsClient;
import io.awspring.cloud.autoconfigure.core.AwsAutoConfiguration;
import io.awspring.cloud.autoconfigure.core.CredentialsProviderAutoConfiguration;
import io.awspring.cloud.autoconfigure.core.RegionProviderAutoConfiguration;
import io.awspring.cloud.eventbridgev2.operations.EventBridgeOperations;
import io.awspring.cloud.eventbridgev2.operations.EventBridgeTemplate;
import io.awspring.cloud.eventbridgev2.support.observation.EventBridgeTemplateObservation;
import io.awspring.cloud.eventbridgev2.support.resolver.EventBusArnResolver;
import io.awspring.cloud.eventbridgev2.support.resolver.EventBusNotFoundStrategy;
import io.micrometer.observation.ObservationRegistry;
import java.net.URI;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.eventbridgev2.EventBridgeV2AsyncClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * Tests for {@link EventBridgeV2AutoConfiguration}.
 *
 * @author Khaja Mohammed
 */
class EventBridgeV2AutoConfigurationTests {

	private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
			.withPropertyValues("spring.cloud.aws.region.static:eu-west-1",
					"spring.cloud.aws.credentials.access-key:noop", "spring.cloud.aws.credentials.secret-key:noop")
			.withConfiguration(AutoConfigurations.of(AwsAutoConfiguration.class, RegionProviderAutoConfiguration.class,
					CredentialsProviderAutoConfiguration.class, EventBridgeV2AutoConfiguration.class));

	@Test
	void createsClientResolverAndTemplate() {
		this.contextRunner.run(context -> {
			assertThat(context).hasSingleBean(EventBridgeV2AsyncClient.class);
			assertThat(context).hasSingleBean(EventBusArnResolver.class);
			assertThat(context).hasSingleBean(EventBridgeTemplate.class);
			assertThat(context.getBean(EventBridgeTemplate.class)).extracting("eventBusArnResolver")
					.isSameAs(context.getBean(EventBusArnResolver.class));
			assertThat(context.getBean(EventBusArnResolver.class)).extracting("eventBusNotFoundStrategy")
					.isEqualTo(EventBusNotFoundStrategy.CREATE);
		});
	}

	@Test
	void isDisabledWhenPropertySetToFalse() {
		this.contextRunner.withPropertyValues("spring.cloud.aws.eventbridgev2.enabled:false").run(context -> {
			assertThat(context).doesNotHaveBean(EventBridgeV2AsyncClient.class);
			assertThat(context).doesNotHaveBean(EventBridgeTemplate.class);
		});
	}

	@Test
	void backsOffWithoutTheModule() {
		this.contextRunner.withClassLoader(new FilteredClassLoader(EventBridgeTemplate.class)).run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context).doesNotHaveBean(EventBridgeV2AsyncClient.class);
		});
	}

	@Test
	void backsOffForUserBeans() {
		EventBridgeV2AsyncClient client = mock(EventBridgeV2AsyncClient.class);
		EventBusArnResolver resolver = mock(EventBusArnResolver.class);
		EventBridgeOperations operations = mock(EventBridgeOperations.class);
		this.contextRunner.withBean(EventBridgeV2AsyncClient.class, () -> client)
				.withBean(EventBusArnResolver.class, () -> resolver)
				.withBean(EventBridgeOperations.class, () -> operations).run(context -> {
					assertThat(context.getBean(EventBridgeV2AsyncClient.class)).isSameAs(client);
					assertThat(context.getBean(EventBusArnResolver.class)).isSameAs(resolver);
					assertThat(context.getBean(EventBridgeOperations.class)).isSameAs(operations);
					assertThat(context).doesNotHaveBean(EventBridgeTemplate.class);
				});
	}

	@Test
	void appliesProperties() {
		this.contextRunner.withPropertyValues("spring.cloud.aws.eventbridgev2.default-event-bus:orders",
				"spring.cloud.aws.eventbridgev2.default-source:com.example",
				"spring.cloud.aws.eventbridgev2.event-bus-not-found-strategy:fail").run(context -> {
					assertThat(context.getBean(EventBridgeTemplate.class))
							.hasFieldOrPropertyWithValue("defaultEventBus", "orders")
							.hasFieldOrPropertyWithValue("defaultSource", "com.example");
					assertThat(context.getBean(EventBusArnResolver.class)).extracting("eventBusNotFoundStrategy")
							.isEqualTo(EventBusNotFoundStrategy.FAIL);
				});
	}

	@Test
	void appliesClientProperties() {
		this.contextRunner.withPropertyValues("spring.cloud.aws.eventbridgev2.region:eu-central-1",
				"spring.cloud.aws.eventbridgev2.endpoint:http://localhost:4566").run(context -> {
					EventBridgeV2AsyncClient client = context.getBean(EventBridgeV2AsyncClient.class);
					assertThat(client.serviceClientConfiguration().region()).isEqualTo(Region.EU_CENTRAL_1);
					assertThat(client.serviceClientConfiguration().endpointOverride())
							.contains(URI.create("http://localhost:4566"));
				});
	}

	@Test
	void appliesClientCustomizers() {
		this.contextRunner
				.withBean("first", EventBridgeV2AsyncClientCustomizer.class,
						() -> builder -> builder.overrideConfiguration(builder.overrideConfiguration()
								.copy(config -> config.apiCallTimeout(Duration.ofMillis(2001)))))
				.withBean("second", EventBridgeV2AsyncClientCustomizer.class,
						() -> builder -> builder.overrideConfiguration(builder.overrideConfiguration()
								.copy(config -> config.apiCallAttemptTimeout(Duration.ofMillis(2002)))))
				.run(context -> {
					ConfiguredAwsClient client = new ConfiguredAwsClient(
							context.getBean(EventBridgeV2AsyncClient.class));
					assertThat(client.getApiCallTimeout()).isEqualTo(Duration.ofMillis(2001));
					assertThat(client.getApiCallAttemptTimeout()).isEqualTo(Duration.ofMillis(2002));
				});
	}

	@Test
	void usesTheJsonMapperOfTheApplication() {
		JsonMapper jsonMapper = new JsonMapper();
		this.contextRunner.withBean(JsonMapper.class, () -> jsonMapper)
				.run(context -> assertThat(context.getBean(EventBridgeTemplate.class)).extracting("jsonMapper")
						.isSameAs(jsonMapper));
	}

	@Test
	void observationIsDisabledByDefault() {
		this.contextRunner.withBean(ObservationRegistry.class, ObservationRegistry::create)
				.run(context -> assertThat(context.getBean(EventBridgeTemplate.class)).extracting("observationRegistry")
						.isSameAs(ObservationRegistry.NOOP));
	}

	@Test
	void appliesObservationRegistryAndConventionWhenEnabled() {
		ObservationRegistry registry = ObservationRegistry.create();
		EventBridgeTemplateObservation.Convention convention = new EventBridgeTemplateObservation.DefaultConvention();
		this.contextRunner.withPropertyValues("spring.cloud.aws.eventbridgev2.observation-enabled:true")
				.withBean(ObservationRegistry.class, () -> registry)
				.withBean(EventBridgeTemplateObservation.Convention.class, () -> convention).run(context -> {
					EventBridgeTemplate template = context.getBean(EventBridgeTemplate.class);
					assertThat(template).extracting("observationRegistry").isSameAs(registry);
					assertThat(template).extracting("observationConvention").isSameAs(convention);
				});
	}

}
