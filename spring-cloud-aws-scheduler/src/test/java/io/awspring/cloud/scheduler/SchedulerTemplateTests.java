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
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.scheduler.SchedulerClient;
import software.amazon.awssdk.services.scheduler.model.ActionAfterCompletion;
import software.amazon.awssdk.services.scheduler.model.ConflictException;
import software.amazon.awssdk.services.scheduler.model.CreateScheduleRequest;
import software.amazon.awssdk.services.scheduler.model.CreateScheduleResponse;
import software.amazon.awssdk.services.scheduler.model.DeleteScheduleRequest;
import software.amazon.awssdk.services.scheduler.model.FlexibleTimeWindow;
import software.amazon.awssdk.services.scheduler.model.FlexibleTimeWindowMode;
import software.amazon.awssdk.services.scheduler.model.GetScheduleRequest;
import software.amazon.awssdk.services.scheduler.model.GetScheduleResponse;
import software.amazon.awssdk.services.scheduler.model.ResourceNotFoundException;
import software.amazon.awssdk.services.scheduler.model.Target;
import software.amazon.awssdk.services.scheduler.model.ThrottlingException;
import software.amazon.awssdk.services.scheduler.model.UpdateScheduleRequest;
import software.amazon.awssdk.services.scheduler.model.UpdateScheduleResponse;
import software.amazon.awssdk.services.sqs.model.QueueDoesNotExistException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

/**
 * Tests for {@link SchedulerTemplate}.
 *
 * @author Dominik Kovács
 */
class SchedulerTemplateTests {

	private static final String QUEUE_ARN = "arn:aws:sqs:eu-west-1:123456789012:reminders";

	private static final String QUEUE_URL = "https://sqs.eu-west-1.amazonaws.com/123456789012/reminders";

	private static final String ROLE_ARN = "arn:aws:iam::123456789012:role/scheduler";

	private static final String SEND_MESSAGE_TARGET_ARN = "arn:aws:scheduler:::aws-sdk:sqs:sendMessage";

	private static final String SCHEDULE_ARN = "arn:aws:scheduler:eu-west-1:123456789012:schedule/default/reminder";

	private final SchedulerClient client = mock(SchedulerClient.class);

	private final SchedulerTemplate template = SchedulerTemplate.builder().schedulerClient(this.client)
			.defaultRoleArn(ROLE_ARN).build();

	@BeforeEach
	void stubCreateSchedule() {
		when(this.client.createSchedule(any(CreateScheduleRequest.class)))
				.thenReturn(CreateScheduleResponse.builder().scheduleArn(SCHEDULE_ARN).build());
	}

	@Test
	void oneTimeScheduleFiresInUtcAndDeletesItself() {
		Schedule schedule = this.template.schedule(s -> s.name("reminder").at(Instant.parse("2027-01-05T09:00:00.750Z"))
				.target(QUEUE_ARN).payload("hello"));

		CreateScheduleRequest request = capturedCreateRequest();
		assertThat(request.name()).isEqualTo("reminder");
		assertThat(request.groupName()).isEqualTo("default");
		assertThat(request.scheduleExpression()).isEqualTo("at(2027-01-05T09:00:00)");
		assertThat(request.scheduleExpressionTimezone()).isEqualTo("UTC");
		assertThat(request.actionAfterCompletion()).isEqualTo(ActionAfterCompletion.DELETE);
		assertThat(request.flexibleTimeWindow().mode()).isEqualTo(FlexibleTimeWindowMode.OFF);
		assertThat(request.state()).isEqualTo(software.amazon.awssdk.services.scheduler.model.ScheduleState.ENABLED);
		assertThat(request.description()).isNull();
		assertThat(request.target().arn()).isEqualTo(QUEUE_ARN);
		assertThat(request.target().roleArn()).isEqualTo(ROLE_ARN);
		assertThat(request.target().input()).isEqualTo("hello");
		assertThat(request.target().sqsParameters()).isNull();
		assertThat(schedule).isEqualTo(new Schedule("reminder", "default", SCHEDULE_ARN, "at(2027-01-05T09:00:00)",
				ZoneId.of("UTC"), QUEUE_ARN, "hello", ScheduleState.ENABLED, null, null));
	}

	@Test
	void cronScheduleRunsInGivenTimezoneAndIsKept() {
		this.template.schedule(s -> s.name("nightly").cron("0 2 * * ? *").timezone(ZoneId.of("Europe/Vienna"))
				.target(QUEUE_ARN).payload("{}"));

		CreateScheduleRequest request = capturedCreateRequest();
		assertThat(request.scheduleExpression()).isEqualTo("cron(0 2 * * ? *)");
		assertThat(request.scheduleExpressionTimezone()).isEqualTo("Europe/Vienna");
		assertThat(request.actionAfterCompletion()).isEqualTo(ActionAfterCompletion.NONE);
	}

	@Test
	void cronScheduleWithoutTimezoneLeavesTheTimezoneToAws() {
		Schedule schedule = this.template
				.schedule(s -> s.name("nightly").cron("0 2 * * ? *").target(QUEUE_ARN).payload("{}"));

		assertThat(capturedCreateRequest().scheduleExpressionTimezone()).isNull();
		assertThat(schedule.timezone()).isNull();
	}

	@ParameterizedTest
	@CsvSource({ "PT1M, rate(1 minute)", "PT90M, rate(90 minutes)", "PT2H, rate(2 hours)", "PT1440M, rate(1 day)",
			"P3D, rate(3 days)" })
	void rateIsWrittenInTheLargestWholeUnit(Duration rate, String expression) {
		this.template.schedule(s -> s.name("recurring").rate(rate).target(QUEUE_ARN).payload("{}"));

		CreateScheduleRequest request = capturedCreateRequest();
		assertThat(request.scheduleExpression()).isEqualTo(expression);
		assertThat(request.scheduleExpressionTimezone()).isNull();
		assertThat(request.actionAfterCompletion()).isEqualTo(ActionAfterCompletion.NONE);
	}

	@ParameterizedTest
	@ValueSource(strings = { "PT30S", "PT90S", "PT0S", "-PT5M" })
	void rateMustBeAtLeastOneMinuteAndWholeMinutes(Duration rate) {
		assertThatThrownBy(
				() -> this.template.schedule(s -> s.name("recurring").rate(rate).target(QUEUE_ARN).payload("{}")))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("rate");
		verify(this.client, never()).createSchedule(any(CreateScheduleRequest.class));
	}

	@Test
	void payloadOtherThanStringIsSentAsJson() {
		this.template
				.schedule(s -> s.name("reminder").rate(Duration.ofDays(1)).target(QUEUE_ARN).payload(new Reminder(42)));

		assertThat(capturedCreateRequest().target().input()).isEqualTo("{\"orderId\":42}");
	}

	@Test
	void customJsonMapperIsUsed() {
		JsonMapper snakeCaseMapper = JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
				.build();
		SchedulerTemplate snakeCaseTemplate = SchedulerTemplate.builder().schedulerClient(this.client)
				.defaultRoleArn(ROLE_ARN).jsonMapper(snakeCaseMapper).build();

		snakeCaseTemplate
				.schedule(s -> s.name("reminder").rate(Duration.ofDays(1)).target(QUEUE_ARN).payload(new Reminder(42)));

		assertThat(capturedCreateRequest().target().input()).isEqualTo("{\"order_id\":42}");
	}

	@Test
	void payloadSerializationFailurePropagatesUnwrapped() {
		assertThatThrownBy(() -> this.template.schedule(
				s -> s.name("reminder").rate(Duration.ofDays(1)).target(QUEUE_ARN).payload(new FailingPayload())))
				.isInstanceOf(JacksonException.class).isNotInstanceOf(SchedulerOperationException.class);
		verify(this.client, never()).createSchedule(any(CreateScheduleRequest.class));
	}

	@Test
	void sqsTargetWithMessageGroupIdSetsSqsParameters() {
		String fifoQueueArn = "arn:aws:sqs:eu-west-1:123456789012:jobs.fifo";

		this.template.schedule(s -> s.name("cleanup").rate(Duration.ofDays(1)).sqsTarget(fifoQueueArn)
				.messageGroupId("cleanup").payload("{}"));

		CreateScheduleRequest request = capturedCreateRequest();
		assertThat(request.target().arn()).isEqualTo(fifoQueueArn);
		assertThat(request.target().sqsParameters().messageGroupId()).isEqualTo("cleanup");
	}

	@Test
	void sqsTargetThatIsNotAnArnFailsWithoutResolver() {
		assertThatThrownBy(() -> this.template
				.schedule(s -> s.name("reminder").rate(Duration.ofDays(1)).sqsTarget("reminders").payload("{}")))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("reminders");
		verify(this.client, never()).createSchedule(any(CreateScheduleRequest.class));
	}

	@Test
	void optionsOverrideTemplateDefaults() {
		String ordersRoleArn = "arn:aws:iam::123456789012:role/orders";

		Schedule schedule = this.template.schedule(s -> s.name("reminder").groupName("orders").roleArn(ordersRoleArn)
				.description("Reminder for order 42").rate(Duration.ofDays(1)).target(QUEUE_ARN).payload("{}"));

		CreateScheduleRequest request = capturedCreateRequest();
		assertThat(request.groupName()).isEqualTo("orders");
		assertThat(request.target().roleArn()).isEqualTo(ordersRoleArn);
		assertThat(request.description()).isEqualTo("Reminder for order 42");
		assertThat(schedule.groupName()).isEqualTo("orders");
		assertThat(schedule.description()).isEqualTo("Reminder for order 42");
	}

	@Test
	void templateDefaultGroupIsUsedWhenOptionsSetNone() {
		SchedulerTemplate ordersTemplate = SchedulerTemplate.builder().schedulerClient(this.client)
				.defaultRoleArn(ROLE_ARN).defaultGroupName("orders").build();

		ordersTemplate.schedule(s -> s.name("reminder").rate(Duration.ofDays(1)).target(QUEUE_ARN).payload("{}"));

		assertThat(capturedCreateRequest().groupName()).isEqualTo("orders");
	}

	@Test
	void roleIsRequiredWhenTemplateHasNoDefault() {
		SchedulerTemplate templateWithoutRole = SchedulerTemplate.builder().schedulerClient(this.client).build();

		assertThatThrownBy(() -> templateWithoutRole
				.schedule(s -> s.name("reminder").rate(Duration.ofDays(1)).target(QUEUE_ARN).payload("{}")))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("roleArn");
	}

	static Stream<Arguments> invalidOptions() {
		Duration daily = Duration.ofDays(1);
		Instant time = Instant.parse("2027-01-05T09:00:00Z");
		ZoneId vienna = ZoneId.of("Europe/Vienna");
		return Stream.of(invalid("name must be set", s -> s.rate(daily).target(QUEUE_ARN).payload("{}")),
				invalid("exactly one of at, cron or rate", s -> s.name("n").target(QUEUE_ARN).payload("{}")),
				invalid("exactly one of at, cron or rate",
						s -> s.name("n").rate(daily).cron("0 2 * * ? *").target(QUEUE_ARN).payload("{}")),
				invalid("exactly one of sqsTarget or target", s -> s.name("n").rate(daily).payload("{}")),
				invalid("exactly one of sqsTarget or target",
						s -> s.name("n").rate(daily).target(QUEUE_ARN).sqsTarget(QUEUE_ARN).payload("{}")),
				invalid("messageGroupId can only be used with sqsTarget",
						s -> s.name("n").rate(daily).target(QUEUE_ARN).messageGroupId("g").payload("{}")),
				invalid("timezone can only be used with cron",
						s -> s.name("n").rate(daily).timezone(vienna).target(QUEUE_ARN).payload("{}")),
				invalid("timezone can only be used with cron",
						s -> s.name("n").at(time).timezone(vienna).target(QUEUE_ARN).payload("{}")),
				invalid("payload must be set", s -> s.name("n").rate(daily).target(QUEUE_ARN)),
				invalid("propagateTraceContext can only be used with at",
						s -> s.name("n").rate(daily).sqsTarget(QUEUE_ARN).propagateTraceContext().payload("{}")),
				invalid("propagateTraceContext can only be used with sqsTarget",
						s -> s.name("n").at(time).target(QUEUE_ARN).propagateTraceContext().payload("{}")),
				invalid("messageAttribute can only be used with sqsTarget",
						s -> s.name("n").rate(daily).target(QUEUE_ARN).messageAttribute("tenant", "acme")
								.payload("{}")),
				invalid("clashes with the trace context",
						s -> s.name("n").at(time).sqsTarget(QUEUE_URL).messageAttribute("traceparent", "00-x")
								.propagateTraceContext().payload("{}")),
				invalid("without the cron(...) wrapper",
						s -> s.name("n").cron("cron(0 2 * * ? *)").target(QUEUE_ARN).payload("{}")));
	}

	@ParameterizedTest
	@MethodSource("invalidOptions")
	void invalidOptionsAreRejectedBeforeCallingAws(String message, Consumer<ScheduleOptions> options) {
		assertThatThrownBy(() -> this.template.schedule(options)).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining(message);
		verify(this.client, never()).createSchedule(any(CreateScheduleRequest.class));
	}

	@ParameterizedTest
	@ValueSource(strings = { "traceparent", "tracestate", "b3", "baggage" })
	void traceContextAttributeNamesAreRejectedWithPropagation(String name) {
		assertThatThrownBy(() -> this.template.schedule(s -> s.name("n").at(Instant.parse("2027-01-05T09:00:00Z"))
				.sqsTarget(QUEUE_URL).messageAttribute(name, "x").propagateTraceContext().payload("{}")))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("clashes with the trace context");
		verify(this.client, never()).createSchedule(any(CreateScheduleRequest.class));
	}

	@Test
	void awsFailureIsWrappedWithTheScheduleItConcerns() {
		ConflictException conflict = ConflictException.builder().message("Schedule already exists").build();
		when(this.client.createSchedule(any(CreateScheduleRequest.class))).thenThrow(conflict);

		assertThatThrownBy(() -> this.template.schedule(
				s -> s.name("reminder").groupName("orders").rate(Duration.ofDays(1)).target(QUEUE_ARN).payload("{}")))
				.isInstanceOf(SchedulerOperationException.class)
				.hasMessageStartingWith("EventBridge Scheduler schedule failed").hasMessageContaining("orders/reminder")
				.cause().isSameAs(conflict);
	}

	@Test
	void rescheduleReplacesTheWholeDefinition() {
		when(this.client.updateSchedule(any(UpdateScheduleRequest.class)))
				.thenReturn(UpdateScheduleResponse.builder().scheduleArn(SCHEDULE_ARN).build());
		String fifoQueueArn = "arn:aws:sqs:eu-west-1:123456789012:jobs.fifo";

		Schedule schedule = this.template.reschedule(s -> s.name("reminder").at(Instant.parse("2027-01-06T09:00:00Z"))
				.sqsTarget(fifoQueueArn).messageGroupId("orders").description("Moved").payload("{}"));

		ArgumentCaptor<UpdateScheduleRequest> captor = ArgumentCaptor.forClass(UpdateScheduleRequest.class);
		verify(this.client).updateSchedule(captor.capture());
		UpdateScheduleRequest request = captor.getValue();
		assertThat(request.name()).isEqualTo("reminder");
		assertThat(request.groupName()).isEqualTo("default");
		assertThat(request.scheduleExpression()).isEqualTo("at(2027-01-06T09:00:00)");
		assertThat(request.scheduleExpressionTimezone()).isEqualTo("UTC");
		assertThat(request.actionAfterCompletion()).isEqualTo(ActionAfterCompletion.DELETE);
		assertThat(request.flexibleTimeWindow().mode()).isEqualTo(FlexibleTimeWindowMode.OFF);
		assertThat(request.state()).isEqualTo(software.amazon.awssdk.services.scheduler.model.ScheduleState.ENABLED);
		assertThat(request.description()).isEqualTo("Moved");
		assertThat(request.target().arn()).isEqualTo(fifoQueueArn);
		assertThat(request.target().roleArn()).isEqualTo(ROLE_ARN);
		assertThat(request.target().input()).isEqualTo("{}");
		assertThat(request.target().sqsParameters().messageGroupId()).isEqualTo("orders");
		assertThat(schedule).isEqualTo(new Schedule("reminder", "default", SCHEDULE_ARN, "at(2027-01-06T09:00:00)",
				ZoneId.of("UTC"), fifoQueueArn, "{}", ScheduleState.ENABLED, null, "Moved"));
	}

	@Test
	void rescheduleOfMissingScheduleFails() {
		ResourceNotFoundException notFound = ResourceNotFoundException.builder().message("Schedule not found").build();
		when(this.client.updateSchedule(any(UpdateScheduleRequest.class))).thenThrow(notFound);

		assertThatThrownBy(() -> this.template
				.reschedule(s -> s.name("reminder").rate(Duration.ofDays(1)).target(QUEUE_ARN).payload("{}")))
				.isInstanceOf(SchedulerOperationException.class).hasMessageContaining("reschedule")
				.hasMessageContaining("default/reminder").cause().isSameAs(notFound);
	}

	@Test
	void flexibleTimeWindowIsSentInWholeMinutes() {
		Schedule schedule = this.template.schedule(s -> s.name("reminder").at(Instant.parse("2027-01-05T09:00:00Z"))
				.target(QUEUE_ARN).flexibleTimeWindow(Duration.ofMinutes(15)).payload("{}"));

		FlexibleTimeWindow window = capturedCreateRequest().flexibleTimeWindow();
		assertThat(window.mode()).isEqualTo(FlexibleTimeWindowMode.FLEXIBLE);
		assertThat(window.maximumWindowInMinutes()).isEqualTo(15);
		assertThat(schedule.flexibleTimeWindow()).isEqualTo(Duration.ofMinutes(15));
	}

	@ParameterizedTest
	@CsvSource({ "PT1M, 1", "PT24H, 1440" })
	void flexibleTimeWindowAcceptsItsBounds(Duration maximumWindow, int minutes) {
		this.template.schedule(s -> s.name("reminder").rate(Duration.ofDays(1)).target(QUEUE_ARN)
				.flexibleTimeWindow(maximumWindow).payload("{}"));

		assertThat(capturedCreateRequest().flexibleTimeWindow().maximumWindowInMinutes()).isEqualTo(minutes);
	}

	@ParameterizedTest
	@ValueSource(strings = { "PT0S", "PT59S", "PT90S", "PT24H1M", "PT-1M" })
	void flexibleTimeWindowMustBeWholeMinutesBetweenOneMinuteAndOneDay(String maximumWindow) {
		assertThatThrownBy(() -> this.template.schedule(s -> s.name("reminder").rate(Duration.ofDays(1))
				.target(QUEUE_ARN).flexibleTimeWindow(Duration.parse(maximumWindow)).payload("{}")))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("maximumWindow");
		verify(this.client, never()).createSchedule(any(CreateScheduleRequest.class));
	}

	@Test
	void rescheduleSendsTheFlexibleTimeWindow() {
		when(this.client.updateSchedule(any(UpdateScheduleRequest.class)))
				.thenReturn(UpdateScheduleResponse.builder().scheduleArn(SCHEDULE_ARN).build());

		this.template.reschedule(s -> s.name("reminder").rate(Duration.ofDays(1)).target(QUEUE_ARN)
				.flexibleTimeWindow(Duration.ofHours(2)).payload("{}"));

		ArgumentCaptor<UpdateScheduleRequest> captor = ArgumentCaptor.forClass(UpdateScheduleRequest.class);
		verify(this.client).updateSchedule(captor.capture());
		assertThat(captor.getValue().flexibleTimeWindow().mode()).isEqualTo(FlexibleTimeWindowMode.FLEXIBLE);
		assertThat(captor.getValue().flexibleTimeWindow().maximumWindowInMinutes()).isEqualTo(120);
	}

	@Test
	void findMapsAFlexibleTimeWindow() {
		when(this.client.getSchedule(any(GetScheduleRequest.class))).thenReturn(GetScheduleResponse.builder()
				.name("daily").groupName("default").arn(SCHEDULE_ARN).scheduleExpression("rate(1 day)")
				.state(software.amazon.awssdk.services.scheduler.model.ScheduleState.ENABLED)
				.flexibleTimeWindow(FlexibleTimeWindow.builder().mode(FlexibleTimeWindowMode.FLEXIBLE)
						.maximumWindowInMinutes(30).build())
				.target(Target.builder().arn(QUEUE_ARN).roleArn(ROLE_ARN).input("{}").build()).build());

		assertThat(this.template.find("daily"))
				.hasValueSatisfying(schedule -> assertThat(schedule.flexibleTimeWindow()).isEqualTo(Duration.ofMinutes(30)));
	}

	@Test
	void findMapsAWindowThatIsOffToNull() {
		when(this.client.getSchedule(any(GetScheduleRequest.class))).thenReturn(GetScheduleResponse.builder()
				.name("daily").groupName("default").arn(SCHEDULE_ARN).scheduleExpression("rate(1 day)")
				.state(software.amazon.awssdk.services.scheduler.model.ScheduleState.ENABLED)
				.flexibleTimeWindow(FlexibleTimeWindow.builder().mode(FlexibleTimeWindowMode.OFF).build())
				.target(Target.builder().arn(QUEUE_ARN).roleArn(ROLE_ARN).input("{}").build()).build());

		assertThat(this.template.find("daily"))
				.hasValueSatisfying(schedule -> assertThat(schedule.flexibleTimeWindow()).isNull());
	}

	@Test
	void cancelDeletesFromTheDefaultGroup() {
		assertThat(this.template.cancel("reminder")).isTrue();

		DeleteScheduleRequest request = capturedDeleteRequest();
		assertThat(request.groupName()).isEqualTo("default");
		assertThat(request.name()).isEqualTo("reminder");
	}

	@Test
	void cancelDeletesFromTheGivenGroup() {
		assertThat(this.template.cancel("orders", "reminder")).isTrue();

		assertThat(capturedDeleteRequest().groupName()).isEqualTo("orders");
	}

	@Test
	void cancelOfMissingScheduleReturnsFalse() {
		when(this.client.deleteSchedule(any(DeleteScheduleRequest.class)))
				.thenThrow(ResourceNotFoundException.builder().message("Schedule not found").build());

		assertThat(this.template.cancel("reminder")).isFalse();
	}

	@Test
	void otherCancelFailuresAreWrapped() {
		ThrottlingException throttled = ThrottlingException.builder().message("Rate exceeded").build();
		when(this.client.deleteSchedule(any(DeleteScheduleRequest.class))).thenThrow(throttled);

		assertThatThrownBy(() -> this.template.cancel("orders", "reminder"))
				.isInstanceOf(SchedulerOperationException.class).hasMessageContaining("cancel")
				.hasMessageContaining("orders/reminder").cause().isSameAs(throttled);
	}

	@Test
	void findMapsTheSchedule() {
		when(this.client.getSchedule(any(GetScheduleRequest.class))).thenReturn(GetScheduleResponse.builder()
				.name("nightly").groupName("orders").arn(SCHEDULE_ARN).scheduleExpression("cron(0 2 * * ? *)")
				.scheduleExpressionTimezone("Europe/Vienna").description("Nightly cleanup")
				.state(software.amazon.awssdk.services.scheduler.model.ScheduleState.DISABLED)
				.target(Target.builder().arn(QUEUE_ARN).roleArn(ROLE_ARN).input("{}").build()).build());

		assertThat(this.template.find("orders", "nightly"))
				.contains(new Schedule("nightly", "orders", SCHEDULE_ARN, "cron(0 2 * * ? *)",
						ZoneId.of("Europe/Vienna"), QUEUE_ARN, "{}", ScheduleState.DISABLED, null, "Nightly cleanup"));
		GetScheduleRequest request = capturedGetRequest();
		assertThat(request.groupName()).isEqualTo("orders");
		assertThat(request.name()).isEqualTo("nightly");
	}

	@Test
	void findInTheDefaultGroupMapsMissingOptionalFieldsToNull() {
		when(this.client.getSchedule(any(GetScheduleRequest.class))).thenReturn(GetScheduleResponse.builder()
				.name("daily").groupName("default").arn(SCHEDULE_ARN).scheduleExpression("rate(1 day)")
				.state(software.amazon.awssdk.services.scheduler.model.ScheduleState.ENABLED)
				.target(Target.builder().arn(QUEUE_ARN).roleArn(ROLE_ARN).build()).build());

		assertThat(this.template.find("daily")).contains(new Schedule("daily", "default", SCHEDULE_ARN,
				"rate(1 day)", null, QUEUE_ARN, null, ScheduleState.ENABLED, null, null));
		assertThat(capturedGetRequest().groupName()).isEqualTo("default");
	}

	@Test
	void findOfMissingScheduleIsEmpty() {
		when(this.client.getSchedule(any(GetScheduleRequest.class)))
				.thenThrow(ResourceNotFoundException.builder().message("Schedule not found").build());

		assertThat(this.template.find("reminder")).isEmpty();
	}

	@Test
	void otherFindFailuresAreWrapped() {
		ThrottlingException throttled = ThrottlingException.builder().message("Rate exceeded").build();
		when(this.client.getSchedule(any(GetScheduleRequest.class))).thenThrow(throttled);

		assertThatThrownBy(() -> this.template.find("reminder")).isInstanceOf(SchedulerOperationException.class)
				.hasMessageContaining("find").hasMessageContaining("default/reminder").cause().isSameAs(throttled);
	}

	private DeleteScheduleRequest capturedDeleteRequest() {
		ArgumentCaptor<DeleteScheduleRequest> request = ArgumentCaptor.forClass(DeleteScheduleRequest.class);
		verify(this.client).deleteSchedule(request.capture());
		return request.getValue();
	}

	private GetScheduleRequest capturedGetRequest() {
		ArgumentCaptor<GetScheduleRequest> request = ArgumentCaptor.forClass(GetScheduleRequest.class);
		verify(this.client).getSchedule(request.capture());
		return request.getValue();
	}

	@Test
	void sqsTargetByNameIsResolvedToTheQueueArn() {
		SchedulerTemplate resolvingTemplate = SchedulerTemplate.builder().schedulerClient(this.client)
				.defaultRoleArn(ROLE_ARN)
				.queueResolver(queue -> new SqsQueue("arn:aws:sqs:eu-west-1:123456789012:" + queue,
						"https://sqs.eu-west-1.amazonaws.com/123456789012/" + queue))
				.build();

		resolvingTemplate
				.schedule(s -> s.name("reminder").rate(Duration.ofDays(1)).sqsTarget("reminders").payload("{}"));

		assertThat(capturedCreateRequest().target().arn()).isEqualTo(QUEUE_ARN);
	}

	@Test
	void sqsTargetArnSkipsTheResolver() {
		SchedulerTemplate resolvingTemplate = SchedulerTemplate.builder().schedulerClient(this.client)
				.defaultRoleArn(ROLE_ARN).queueResolver(queue -> {
					throw new AssertionError("resolver must not be called for an ARN");
				}).build();

		resolvingTemplate.schedule(s -> s.name("reminder").rate(Duration.ofDays(1)).sqsTarget(QUEUE_ARN).payload("{}"));

		assertThat(capturedCreateRequest().target().arn()).isEqualTo(QUEUE_ARN);
	}

	@Test
	void resolverFailureIsWrapped() {
		QueueDoesNotExistException missing = QueueDoesNotExistException.builder().message("missing").build();
		SchedulerTemplate resolvingTemplate = SchedulerTemplate.builder().schedulerClient(this.client)
				.defaultRoleArn(ROLE_ARN).queueResolver(queue -> {
					throw missing;
				}).build();

		assertThatThrownBy(() -> resolvingTemplate
				.schedule(s -> s.name("reminder").rate(Duration.ofDays(1)).sqsTarget("missing").payload("{}")))
				.isInstanceOf(SchedulerOperationException.class).cause().isSameAs(missing);
		verify(this.client, never()).createSchedule(any(CreateScheduleRequest.class));
	}

	@Test
	void propagatingScheduleUsesTheUniversalSendMessageTarget() {
		SchedulerTemplate resolvingTemplate = SchedulerTemplate.builder().schedulerClient(this.client)
				.defaultRoleArn(ROLE_ARN).queueResolver(queue -> new SqsQueue(QUEUE_ARN, QUEUE_URL)).build();

		Schedule schedule = resolvingTemplate.schedule(s -> s.name("reminder").at(Instant.parse("2027-01-05T09:00:00Z"))
				.sqsTarget("reminders").messageGroupId("orders").propagateTraceContext().payload(new Reminder(42)));

		CreateScheduleRequest request = capturedCreateRequest();
		assertThat(request.target().arn()).isEqualTo(SEND_MESSAGE_TARGET_ARN);
		assertThat(request.target().roleArn()).isEqualTo(ROLE_ARN);
		assertThat(request.target().sqsParameters()).isNull();
		JsonNode input = new JsonMapper().readTree(request.target().input());
		assertThat(input.get("QueueUrl").asString()).isEqualTo(QUEUE_URL);
		assertThat(input.get("MessageBody").asString()).isEqualTo("{\"orderId\":42}");
		assertThat(input.get("MessageGroupId").asString()).isEqualTo("orders");
		assertThat(input.has("MessageAttributes")).isFalse();
		assertThat(schedule.targetArn()).isEqualTo(SEND_MESSAGE_TARGET_ARN);
		assertThat(schedule.input()).isEqualTo(request.target().input());
	}

	@Test
	void propagatingScheduleResolvesAQueueArnForItsUrl() {
		SchedulerTemplate resolvingTemplate = SchedulerTemplate.builder().schedulerClient(this.client)
				.defaultRoleArn(ROLE_ARN).queueResolver(queue -> new SqsQueue(queue, QUEUE_URL)).build();

		resolvingTemplate.schedule(s -> s.name("reminder").at(Instant.parse("2027-01-05T09:00:00Z"))
				.sqsTarget(QUEUE_ARN).propagateTraceContext().payload("{}"));

		JsonNode input = new JsonMapper().readTree(capturedCreateRequest().target().input());
		assertThat(input.get("QueueUrl").asString()).isEqualTo(QUEUE_URL);
		assertThat(input.has("MessageGroupId")).isFalse();
	}

	@Test
	void propagatingRescheduleAlsoUsesTheUniversalTarget() {
		when(this.client.updateSchedule(any(UpdateScheduleRequest.class)))
				.thenReturn(UpdateScheduleResponse.builder().scheduleArn(SCHEDULE_ARN).build());
		SchedulerTemplate resolvingTemplate = SchedulerTemplate.builder().schedulerClient(this.client)
				.defaultRoleArn(ROLE_ARN).queueResolver(queue -> new SqsQueue(QUEUE_ARN, QUEUE_URL)).build();

		resolvingTemplate.reschedule(s -> s.name("reminder").at(Instant.parse("2027-01-06T09:00:00Z"))
				.sqsTarget("reminders").propagateTraceContext().payload("{}"));

		ArgumentCaptor<UpdateScheduleRequest> captor = ArgumentCaptor.forClass(UpdateScheduleRequest.class);
		verify(this.client).updateSchedule(captor.capture());
		assertThat(captor.getValue().target().arn()).isEqualTo(SEND_MESSAGE_TARGET_ARN);
	}

	@Test
	void propagatingScheduleWithAQueueArnNeedsAResolver() {
		assertThatThrownBy(() -> this.template.schedule(s -> s.name("reminder")
				.at(Instant.parse("2027-01-05T09:00:00Z")).sqsTarget(QUEUE_ARN).propagateTraceContext().payload("{}")))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining(QUEUE_ARN)
				.hasMessageContaining("SqsQueueResolver");
		verify(this.client, never()).createSchedule(any(CreateScheduleRequest.class));
	}

	@Test
	void propagatingScheduleWithAQueueNameNeedsAResolver() {
		assertThatThrownBy(
				() -> this.template.schedule(s -> s.name("reminder").at(Instant.parse("2027-01-05T09:00:00Z"))
						.sqsTarget("reminders").propagateTraceContext().payload("{}")))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("reminders")
				.hasMessageContaining("propagateTraceContext");
		verify(this.client, never()).createSchedule(any(CreateScheduleRequest.class));
	}

	static Stream<Consumer<ScheduleOptions>> scheduleTypes() {
		return Stream.of(s -> s.at(Instant.parse("2027-01-05T09:00:00Z")), s -> s.cron("0 2 * * ? *"),
				s -> s.rate(Duration.ofDays(1)));
	}

	@ParameterizedTest
	@MethodSource("scheduleTypes")
	void messageAttributesUseTheUniversalSendMessageTarget(Consumer<ScheduleOptions> timing) {
		Schedule schedule = this.template.schedule(timing.andThen(
				s -> s.name("reminder").sqsTarget(QUEUE_URL).messageGroupId("orders").messageAttribute("tenant", "acme")
						.messageAttribute("priority", "high").payload(new Reminder(42))));

		CreateScheduleRequest request = capturedCreateRequest();
		assertThat(request.target().arn()).isEqualTo(SEND_MESSAGE_TARGET_ARN);
		assertThat(request.target().roleArn()).isEqualTo(ROLE_ARN);
		assertThat(request.target().sqsParameters()).isNull();
		JsonNode input = new JsonMapper().readTree(request.target().input());
		assertThat(input.get("QueueUrl").asString()).isEqualTo(QUEUE_URL);
		assertThat(input.get("MessageBody").asString()).isEqualTo("{\"orderId\":42}");
		assertThat(input.get("MessageGroupId").asString()).isEqualTo("orders");
		JsonNode attributes = input.get("MessageAttributes");
		assertThat(attributes.size()).isEqualTo(2);
		assertThat(attributes.get("tenant").get("DataType").asString()).isEqualTo("String");
		assertThat(attributes.get("tenant").get("StringValue").asString()).isEqualTo("acme");
		assertThat(attributes.get("priority").get("StringValue").asString()).isEqualTo("high");
		assertThat(schedule.targetArn()).isEqualTo(SEND_MESSAGE_TARGET_ARN);
		assertThat(schedule.input()).isEqualTo(request.target().input());
	}

	@Test
	void messageAttributeWithTheSameNameReplacesTheValue() {
		this.template.schedule(s -> s.name("reminder").rate(Duration.ofDays(1)).sqsTarget(QUEUE_URL)
				.messageAttribute("tenant", "acme").messageAttribute("tenant", "globex").payload("{}"));

		JsonNode attributes = new JsonMapper().readTree(capturedCreateRequest().target().input())
				.get("MessageAttributes");
		assertThat(attributes.size()).isEqualTo(1);
		assertThat(attributes.get("tenant").get("StringValue").asString()).isEqualTo("globex");
	}

	@ParameterizedTest
	@ValueSource(strings = { "tenant", "Tenant-ID_1", "a.b.c", "AWSome", "Amazonia" })
	void validMessageAttributeNamesAreAccepted(String name) {
		this.template.schedule(s -> s.name("reminder").rate(Duration.ofDays(1)).sqsTarget(QUEUE_URL)
				.messageAttribute(name, "value").payload("{}"));

		assertThat(
				new JsonMapper().readTree(capturedCreateRequest().target().input()).get("MessageAttributes").has(name))
				.isTrue();
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "has space", "AWS.trace", "aws.lower", "Amazon.id", "AMAZON.upper", ".leading",
			"trailing.", "two..periods", "ümlaut" })
	void invalidMessageAttributeNamesAreRejected(String name) {
		assertThatThrownBy(() -> this.template.schedule(s -> s.name("reminder").rate(Duration.ofDays(1))
				.sqsTarget(QUEUE_URL).messageAttribute(name, "value").payload("{}")))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("messageAttribute name");
		verify(this.client, never()).createSchedule(any(CreateScheduleRequest.class));
	}

	@Test
	void messageAttributeNameOf256CharactersIsAcceptedButNotLonger() {
		String longest = "a".repeat(256);
		this.template.schedule(s -> s.name("reminder").rate(Duration.ofDays(1)).sqsTarget(QUEUE_URL)
				.messageAttribute(longest, "value").payload("{}"));
		assertThat(new JsonMapper().readTree(capturedCreateRequest().target().input()).get("MessageAttributes")
				.has(longest)).isTrue();

		assertThatThrownBy(() -> this.template.schedule(s -> s.name("reminder").rate(Duration.ofDays(1))
				.sqsTarget(QUEUE_URL).messageAttribute(longest + "a", "value").payload("{}")))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("messageAttribute name");
	}

	@Test
	void emptyMessageAttributeValueIsRejected() {
		assertThatThrownBy(() -> this.template.schedule(s -> s.name("reminder").rate(Duration.ofDays(1))
				.sqsTarget(QUEUE_URL).messageAttribute("tenant", "").payload("{}")))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("must have a value");
		verify(this.client, never()).createSchedule(any(CreateScheduleRequest.class));
	}

	@Test
	void traceHeaderNamesAreAllowedWithoutPropagation() {
		this.template.schedule(s -> s.name("reminder").at(Instant.parse("2027-01-05T09:00:00Z")).sqsTarget(QUEUE_URL)
				.messageAttribute("traceparent", "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01")
				.payload("{}"));

		JsonNode attributes = new JsonMapper().readTree(capturedCreateRequest().target().input())
				.get("MessageAttributes");
		assertThat(attributes.get("traceparent").get("StringValue").asString())
				.isEqualTo("00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01");
	}

	@Test
	void queueUrlSkipsTheResolverForTheUniversalTarget() {
		SchedulerTemplate resolvingTemplate = SchedulerTemplate.builder().schedulerClient(this.client)
				.defaultRoleArn(ROLE_ARN).queueResolver(queue -> {
					throw new AssertionError("resolver must not be called for a URL");
				}).build();

		resolvingTemplate.schedule(s -> s.name("reminder").rate(Duration.ofDays(1)).sqsTarget(QUEUE_URL)
				.messageAttribute("tenant", "acme").payload("{}"));

		assertThat(new JsonMapper().readTree(capturedCreateRequest().target().input()).get("QueueUrl").asString())
				.isEqualTo(QUEUE_URL);
	}

	@Test
	void propagatingScheduleUsesAQueueUrlWithoutAResolver() {
		this.template.schedule(s -> s.name("reminder").at(Instant.parse("2027-01-05T09:00:00Z")).sqsTarget(QUEUE_URL)
				.propagateTraceContext().payload("{}"));

		CreateScheduleRequest request = capturedCreateRequest();
		assertThat(request.target().arn()).isEqualTo(SEND_MESSAGE_TARGET_ARN);
		assertThat(new JsonMapper().readTree(request.target().input()).get("QueueUrl").asString()).isEqualTo(QUEUE_URL);
	}

	@Test
	void messageAttributesResolveAQueueNameForItsUrl() {
		SchedulerTemplate resolvingTemplate = SchedulerTemplate.builder().schedulerClient(this.client)
				.defaultRoleArn(ROLE_ARN).queueResolver(queue -> new SqsQueue(QUEUE_ARN, QUEUE_URL)).build();

		resolvingTemplate.schedule(s -> s.name("reminder").rate(Duration.ofDays(1)).sqsTarget("reminders")
				.messageAttribute("tenant", "acme").payload("{}"));

		assertThat(new JsonMapper().readTree(capturedCreateRequest().target().input()).get("QueueUrl").asString())
				.isEqualTo(QUEUE_URL);
	}

	@Test
	void messageAttributesWithAQueueNameNeedAResolver() {
		assertThatThrownBy(() -> this.template.schedule(s -> s.name("reminder").rate(Duration.ofDays(1))
				.sqsTarget("reminders").messageAttribute("tenant", "acme").payload("{}")))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("reminders")
				.hasMessageContaining("messageAttribute or propagateTraceContext");
		verify(this.client, never()).createSchedule(any(CreateScheduleRequest.class));
	}

	@Test
	void messageAttributesOnRescheduleAlsoUseTheUniversalTarget() {
		when(this.client.updateSchedule(any(UpdateScheduleRequest.class)))
				.thenReturn(UpdateScheduleResponse.builder().scheduleArn(SCHEDULE_ARN).build());

		this.template.reschedule(s -> s.name("reminder").rate(Duration.ofDays(1)).sqsTarget(QUEUE_URL)
				.messageAttribute("tenant", "acme").payload("{}"));

		ArgumentCaptor<UpdateScheduleRequest> captor = ArgumentCaptor.forClass(UpdateScheduleRequest.class);
		verify(this.client).updateSchedule(captor.capture());
		assertThat(captor.getValue().target().arn()).isEqualTo(SEND_MESSAGE_TARGET_ARN);
	}

	private CreateScheduleRequest capturedCreateRequest() {
		ArgumentCaptor<CreateScheduleRequest> request = ArgumentCaptor.forClass(CreateScheduleRequest.class);
		verify(this.client).createSchedule(request.capture());
		return request.getValue();
	}

	private static Arguments invalid(String message, Consumer<ScheduleOptions> options) {
		return arguments(message, options);
	}

	record Reminder(int orderId) {
	}

	static class FailingPayload {

		public String getName() {
			throw new IllegalStateException("boom");
		}

	}

}
