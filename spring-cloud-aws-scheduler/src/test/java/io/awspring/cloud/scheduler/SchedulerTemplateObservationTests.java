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
package io.awspring.cloud.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.common.KeyValues;
import io.micrometer.observation.tck.TestObservationRegistry;
import io.micrometer.observation.tck.TestObservationRegistryAssert;
import io.micrometer.observation.transport.Kind;
import io.micrometer.observation.transport.SenderContext;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.scheduler.SchedulerClient;
import software.amazon.awssdk.services.scheduler.model.ConflictException;
import software.amazon.awssdk.services.scheduler.model.CreateScheduleRequest;
import software.amazon.awssdk.services.scheduler.model.CreateScheduleResponse;
import software.amazon.awssdk.services.scheduler.model.GetScheduleRequest;
import software.amazon.awssdk.services.scheduler.model.ResourceNotFoundException;
import software.amazon.awssdk.services.scheduler.model.UpdateScheduleRequest;
import software.amazon.awssdk.services.scheduler.model.UpdateScheduleResponse;

/**
 * Tests for the observations recorded by {@link SchedulerTemplate}.
 *
 * @author Dominik Kovács
 */
class SchedulerTemplateObservationTests {

	private static final String QUEUE_ARN = "arn:aws:sqs:eu-west-1:123456789012:reminders";

	private static final String ROLE_ARN = "arn:aws:iam::123456789012:role/scheduler";

	private static final String SCHEDULE_ARN = "arn:aws:scheduler:eu-west-1:123456789012:schedule/orders/reminder";

	private final SchedulerClient client = mock(SchedulerClient.class);

	private final TestObservationRegistry registry = TestObservationRegistry.create();

	private final SchedulerTemplate template = SchedulerTemplate.builder().schedulerClient(this.client)
			.defaultRoleArn(ROLE_ARN).observationRegistry(this.registry).build();

	@Test
	void scheduleIsObserved() {
		when(this.client.createSchedule(any(CreateScheduleRequest.class)))
				.thenReturn(CreateScheduleResponse.builder().scheduleArn(SCHEDULE_ARN).build());

		this.template.schedule(
				s -> s.name("reminder").groupName("orders").rate(Duration.ofDays(1)).target(QUEUE_ARN).payload("{}"));

		TestObservationRegistryAssert.then(this.registry).hasNumberOfObservationsEqualTo(1)
				.hasSingleObservationThat().hasNameEqualTo("spring.aws.scheduler.template")
				.hasContextualNameEqualTo("orders schedule").hasBeenStopped()
				.hasLowCardinalityKeyValue("aws.scheduler.operation", "schedule")
				.hasLowCardinalityKeyValue("aws.scheduler.group_name", "orders")
				.hasHighCardinalityKeyValue("aws.scheduler.schedule_name", "reminder");
	}

	@Test
	void observationIsAClientSpanToEventBridgeScheduler() {
		this.template.cancel("reminder");

		TestObservationRegistryAssert.then(this.registry).hasSingleObservationThat()
				.isInstanceOfSatisfying(SenderContext.class, context -> {
					assertThat(context.getKind()).isEqualTo(Kind.CLIENT);
					assertThat(context.getRemoteServiceName()).isEqualTo("AWS EventBridge Scheduler");
				});
	}

	@Test
	void contextCollectsOnlyTracePropagationHeaders() {
		SchedulerTemplateObservation.Context context = new SchedulerTemplateObservation.Context("schedule", "default",
				"reminder");

		context.getSetter().set(context.getCarrier(), "traceparent", "00-trace-span-01");
		context.getSetter().set(context.getCarrier(), "x-unrelated", "value");

		assertThat(context.getPropagationHeaders()).containsExactly(entry("traceparent", "00-trace-span-01"));
	}

	@Test
	void everyOperationIsObservedWithItsName() {
		when(this.client.updateSchedule(any(UpdateScheduleRequest.class)))
				.thenReturn(UpdateScheduleResponse.builder().scheduleArn(SCHEDULE_ARN).build());
		when(this.client.getSchedule(any(GetScheduleRequest.class)))
				.thenThrow(ResourceNotFoundException.builder().message("Schedule not found").build());

		this.template.reschedule(s -> s.name("reminder").rate(Duration.ofDays(1)).target(QUEUE_ARN).payload("{}"));
		this.template.cancel("reminder");
		this.template.find("reminder");

		TestObservationRegistryAssert.then(this.registry).hasNumberOfObservationsEqualTo(3)
				.hasAnObservation(o -> o.hasLowCardinalityKeyValue("aws.scheduler.operation", "reschedule")
						.hasLowCardinalityKeyValue("aws.scheduler.group_name", "default"))
				.hasAnObservation(o -> o.hasLowCardinalityKeyValue("aws.scheduler.operation", "cancel")
						.hasHighCardinalityKeyValue("aws.scheduler.schedule_name", "reminder"))
				.hasAnObservation(
						o -> o.hasLowCardinalityKeyValue("aws.scheduler.operation", "find").doesNotHaveError());
	}

	@Test
	void failureIsRecordedOnTheObservation() {
		when(this.client.createSchedule(any(CreateScheduleRequest.class)))
				.thenThrow(ConflictException.builder().message("Schedule already exists").build());

		assertThatThrownBy(() -> this.template
				.schedule(s -> s.name("reminder").rate(Duration.ofDays(1)).target(QUEUE_ARN).payload("{}")))
				.isInstanceOf(SchedulerOperationException.class);

		TestObservationRegistryAssert.then(this.registry).hasSingleObservationThat().hasBeenStopped()
				.assertThatError().isInstanceOf(SchedulerOperationException.class);
	}

	@Test
	void invalidOptionsAreNotObserved() {
		assertThatThrownBy(() -> this.template.schedule(s -> s.name("reminder").target(QUEUE_ARN).payload("{}")))
				.isInstanceOf(IllegalArgumentException.class);

		TestObservationRegistryAssert.then(this.registry).doesNotHaveAnyObservation();
	}

	@Test
	void sqsTargetWithoutResolverIsNotObserved() {
		assertThatThrownBy(() -> this.template
				.schedule(s -> s.name("reminder").rate(Duration.ofDays(1)).sqsTarget("reminders").payload("{}")))
				.isInstanceOf(IllegalStateException.class);

		TestObservationRegistryAssert.then(this.registry).doesNotHaveAnyObservation();
	}

	@Test
	void customConventionAddsKeyValues() {
		SchedulerTemplate customTemplate = SchedulerTemplate.builder().schedulerClient(this.client)
				.defaultRoleArn(ROLE_ARN).observationRegistry(this.registry)
				.observationConvention(new SchedulerTemplateObservation.DefaultConvention() {
					@Override
					protected KeyValues getCustomLowCardinalityKeyValues(SchedulerTemplateObservation.Context context) {
						return KeyValues.of("tenant", "acme");
					}
				}).build();

		customTemplate.cancel("reminder");

		TestObservationRegistryAssert.then(this.registry).hasSingleObservationThat()
				.hasLowCardinalityKeyValue("tenant", "acme")
				.hasLowCardinalityKeyValue("aws.scheduler.operation", "cancel");
	}

}
