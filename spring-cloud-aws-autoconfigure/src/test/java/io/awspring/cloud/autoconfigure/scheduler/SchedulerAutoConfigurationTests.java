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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.awspring.cloud.autoconfigure.ConfiguredAwsClient;
import io.awspring.cloud.autoconfigure.core.AwsAutoConfiguration;
import io.awspring.cloud.autoconfigure.core.CredentialsProviderAutoConfiguration;
import io.awspring.cloud.autoconfigure.core.RegionProviderAutoConfiguration;
import io.awspring.cloud.scheduler.SchedulerOperations;
import io.awspring.cloud.scheduler.SchedulerTemplate;
import io.awspring.cloud.scheduler.SchedulerTemplateObservation;
import io.awspring.cloud.scheduler.SchedulerTemplateObservation.DefaultConvention;
import io.awspring.cloud.scheduler.SqsAsyncClientQueueResolver;
import io.awspring.cloud.scheduler.SqsQueue;
import io.awspring.cloud.scheduler.SqsQueueResolver;
import io.micrometer.common.KeyValues;
import io.micrometer.observation.tck.TestObservationRegistry;
import io.micrometer.observation.tck.TestObservationRegistryAssert;
import java.net.URI;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import software.amazon.awssdk.services.scheduler.SchedulerClient;
import software.amazon.awssdk.services.scheduler.model.CreateScheduleRequest;
import software.amazon.awssdk.services.scheduler.model.CreateScheduleResponse;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

/**
 * Tests for {@link SchedulerAutoConfiguration}.
 *
 * @author Dominik Kovács
 */
class SchedulerAutoConfigurationTests {

	private static final String QUEUE_ARN = "arn:aws:sqs:eu-west-1:123456789012:reminders";

	private static final String ROLE_ARN = "arn:aws:iam::123456789012:role/scheduler";

	private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
			.withPropertyValues("spring.cloud.aws.region.static:eu-west-1",
					"spring.cloud.aws.credentials.access-key:noop", "spring.cloud.aws.credentials.secret-key:noop")
			.withConfiguration(AutoConfigurations.of(AwsAutoConfiguration.class, RegionProviderAutoConfiguration.class,
					CredentialsProviderAutoConfiguration.class, SchedulerAutoConfiguration.class));

	@Test
	void createsClientAndTemplate() {
		this.contextRunner.run(context -> {
			assertThat(context).hasSingleBean(SchedulerClient.class);
			assertThat(context).hasSingleBean(SchedulerTemplate.class);
			assertThat(context).doesNotHaveBean(SqsQueueResolver.class);
		});
	}

	@Test
	void isDisabledByProperty() {
		this.contextRunner.withPropertyValues("spring.cloud.aws.scheduler.enabled=false").run(context -> {
			assertThat(context).doesNotHaveBean(SchedulerClient.class);
			assertThat(context).doesNotHaveBean(SchedulerOperations.class);
		});
	}

	@Test
	void backsOffWithoutTheSchedulerSdk() {
		this.contextRunner.withClassLoader(new FilteredClassLoader(SchedulerClient.class)).run(context -> {
			assertThat(context).doesNotHaveBean(SchedulerClient.class);
			assertThat(context).doesNotHaveBean(SchedulerOperations.class);
		});
	}

	@Test
	void usesTheConfiguredEndpoint() {
		this.contextRunner.withPropertyValues("spring.cloud.aws.scheduler.endpoint=http://localhost:8090")
				.run(context -> {
					ConfiguredAwsClient client = new ConfiguredAwsClient(context.getBean(SchedulerClient.class));
					assertThat(client.getEndpoint()).isEqualTo(URI.create("http://localhost:8090"));
					assertThat(client.isEndpointOverridden()).isTrue();
				});
	}

	@Test
	void appliesClientCustomizers() {
		this.contextRunner
				.withBean(SchedulerClientCustomizer.class,
						() -> builder -> builder.overrideConfiguration(
								builder.overrideConfiguration().copy(c -> c.apiCallTimeout(Duration.ofMillis(2001)))))
				.run(context -> {
					ConfiguredAwsClient client = new ConfiguredAwsClient(context.getBean(SchedulerClient.class));
					assertThat(client.getApiCallTimeout()).isEqualTo(Duration.ofMillis(2001));
				});
	}

	@Test
	void templateUsesRoleAndGroupFromProperties() {
		SchedulerClient client = stubbedSchedulerClient();

		this.contextRunner.withBean(SchedulerClient.class, () -> client)
				.withPropertyValues("spring.cloud.aws.scheduler.role-arn=" + ROLE_ARN,
						"spring.cloud.aws.scheduler.group-name=orders")
				.run(context -> {
					context.getBean(SchedulerOperations.class)
							.schedule(s -> s.name("reminder").rate(Duration.ofDays(1)).target(QUEUE_ARN).payload("{}"));

					ArgumentCaptor<CreateScheduleRequest> request = ArgumentCaptor
							.forClass(CreateScheduleRequest.class);
					verify(client).createSchedule(request.capture());
					assertThat(request.getValue().groupName()).isEqualTo("orders");
					assertThat(request.getValue().target().roleArn()).isEqualTo(ROLE_ARN);
				});
	}

	@Test
	void blankRoleArnPropertyIsIgnored() {
		this.contextRunner.withPropertyValues("spring.cloud.aws.scheduler.role-arn=").run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context).hasSingleBean(SchedulerTemplate.class);
		});
	}

	@Test
	void templateUsesTheJsonMapperBean() {
		SchedulerClient client = stubbedSchedulerClient();
		JsonMapper snakeCaseMapper = JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
				.build();

		this.contextRunner.withBean(SchedulerClient.class, () -> client)
				.withBean(JsonMapper.class, () -> snakeCaseMapper)
				.withPropertyValues("spring.cloud.aws.scheduler.role-arn=" + ROLE_ARN).run(context -> {
					context.getBean(SchedulerOperations.class).schedule(s -> s.name("reminder").rate(Duration.ofDays(1))
							.target(QUEUE_ARN).payload(new Reminder(42)));

					assertThat(capturedCreateRequest(client).target().input()).isEqualTo("{\"order_id\":42}");
				});
	}

	@Test
	void sqsAsyncClientBeanEnablesQueueArnResolution() {
		this.contextRunner.withBean(SqsAsyncClient.class, () -> mock(SqsAsyncClient.class))
				.run(context -> assertThat(context).getBean(SqsQueueResolver.class)
						.isInstanceOf(SqsAsyncClientQueueResolver.class));
	}

	@Test
	void withoutTheSqsSdkThereIsNoQueueResolver() {
		this.contextRunner.withClassLoader(new FilteredClassLoader(SqsAsyncClient.class)).run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context).hasSingleBean(SchedulerTemplate.class);
			assertThat(context).doesNotHaveBean(SqsQueueResolver.class);
		});
	}

	@Test
	void templateResolvesQueueNamesWithTheResolverBean() {
		SchedulerClient client = stubbedSchedulerClient();

		this.contextRunner.withBean(SchedulerClient.class, () -> client)
				.withBean(SqsQueueResolver.class,
						() -> queue -> new SqsQueue("arn:aws:sqs:eu-west-1:123456789012:" + queue,
								"https://sqs.eu-west-1.amazonaws.com/123456789012/" + queue))
				.withPropertyValues("spring.cloud.aws.scheduler.role-arn=" + ROLE_ARN).run(context -> {
					context.getBean(SchedulerOperations.class).schedule(
							s -> s.name("reminder").rate(Duration.ofDays(1)).sqsTarget("reminders").payload("{}"));

					assertThat(capturedCreateRequest(client).target().arn()).isEqualTo(QUEUE_ARN);
				});
	}

	@Test
	void userBeansReplaceTheDefaults() {
		SchedulerOperations operations = mock(SchedulerOperations.class);
		SqsQueueResolver resolver = queue -> new SqsQueue(QUEUE_ARN,
				"https://sqs.eu-west-1.amazonaws.com/123456789012/reminders");

		this.contextRunner.withBean(SchedulerOperations.class, () -> operations)
				.withBean(SqsAsyncClient.class, () -> mock(SqsAsyncClient.class))
				.withBean(SqsQueueResolver.class, () -> resolver).run(context -> {
					assertThat(context).getBean(SchedulerOperations.class).isSameAs(operations);
					assertThat(context).doesNotHaveBean(SchedulerTemplate.class);
					assertThat(context).getBean(SqsQueueResolver.class).isSameAs(resolver);
				});
	}

	@Test
	void templateIsObservedWithTheRegistryBean() {
		SchedulerClient client = stubbedSchedulerClient();
		TestObservationRegistry registry = TestObservationRegistry.create();

		this.contextRunner.withBean(SchedulerClient.class, () -> client)
				.withBean(TestObservationRegistry.class, () -> registry)
				.withPropertyValues("spring.cloud.aws.scheduler.role-arn=" + ROLE_ARN,
						"spring.cloud.aws.scheduler.observation-enabled=true")
				.run(context -> {
					context.getBean(SchedulerOperations.class)
							.schedule(s -> s.name("reminder").rate(Duration.ofDays(1)).target(QUEUE_ARN).payload("{}"));

					TestObservationRegistryAssert.then(registry).hasSingleObservationThat()
							.hasNameEqualTo("spring.aws.scheduler.template");
				});
	}

	@Test
	void templateIsNotObservedByDefault() {
		SchedulerClient client = stubbedSchedulerClient();
		TestObservationRegistry registry = TestObservationRegistry.create();

		this.contextRunner.withBean(SchedulerClient.class, () -> client)
				.withBean(TestObservationRegistry.class, () -> registry)
				.withPropertyValues("spring.cloud.aws.scheduler.role-arn=" + ROLE_ARN).run(context -> {
					context.getBean(SchedulerOperations.class)
							.schedule(s -> s.name("reminder").rate(Duration.ofDays(1)).target(QUEUE_ARN).payload("{}"));

					TestObservationRegistryAssert.then(registry).doesNotHaveAnyObservation();
				});
	}

	@Test
	void templateUsesTheConventionBean() {
		SchedulerClient client = mock(SchedulerClient.class);
		TestObservationRegistry registry = TestObservationRegistry.create();

		this.contextRunner.withBean(SchedulerClient.class, () -> client)
				.withBean(TestObservationRegistry.class, () -> registry)
				.withBean(SchedulerTemplateObservation.Convention.class, () -> new DefaultConvention() {
					@Override
					protected KeyValues getCustomLowCardinalityKeyValues(SchedulerTemplateObservation.Context context) {
						return KeyValues.of("tenant", "acme");
					}
				}).withPropertyValues("spring.cloud.aws.scheduler.observation-enabled=true").run(context -> {
					context.getBean(SchedulerOperations.class).cancel("reminder");

					TestObservationRegistryAssert.then(registry).hasSingleObservationThat()
							.hasLowCardinalityKeyValue("tenant", "acme");
				});
	}

	private static SchedulerClient stubbedSchedulerClient() {
		SchedulerClient client = mock(SchedulerClient.class);
		when(client.createSchedule(any(CreateScheduleRequest.class))).thenReturn(CreateScheduleResponse.builder()
				.scheduleArn("arn:aws:scheduler:eu-west-1:123456789012:schedule/orders/reminder").build());
		return client;
	}

	private static CreateScheduleRequest capturedCreateRequest(SchedulerClient client) {
		ArgumentCaptor<CreateScheduleRequest> request = ArgumentCaptor.forClass(CreateScheduleRequest.class);
		verify(client).createSchedule(request.capture());
		return request.getValue();
	}

	record Reminder(int orderId) {
	}

}
