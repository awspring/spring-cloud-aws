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

import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.util.Assert;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.scheduler.SchedulerClient;
import software.amazon.awssdk.services.scheduler.model.ActionAfterCompletion;
import software.amazon.awssdk.services.scheduler.model.CreateScheduleRequest;
import software.amazon.awssdk.services.scheduler.model.DeleteScheduleRequest;
import software.amazon.awssdk.services.scheduler.model.FlexibleTimeWindow;
import software.amazon.awssdk.services.scheduler.model.FlexibleTimeWindowMode;
import software.amazon.awssdk.services.scheduler.model.GetScheduleRequest;
import software.amazon.awssdk.services.scheduler.model.GetScheduleResponse;
import software.amazon.awssdk.services.scheduler.model.ResourceNotFoundException;
import software.amazon.awssdk.services.scheduler.model.Target;
import software.amazon.awssdk.services.scheduler.model.UpdateScheduleRequest;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@link SchedulerOperations} on a blocking {@link SchedulerClient}.
 * <p>
 * Every schedule is created in the {@code ENABLED} state, with the flexible time window turned off unless
 * {@link ScheduleOptions#flexibleTimeWindow(Duration)} sets one, and with the AWS default retry policy. One-time
 * schedules are created with {@code ActionAfterCompletion.DELETE}, so EventBridge Scheduler deletes them after they
 * fire. Payloads other than a {@link String} are serialized with the configured {@link JsonMapper}. SQS schedules with
 * {@link ScheduleOptions#messageAttribute(String, String)}, and one-time SQS schedules with
 * {@link ScheduleOptions#propagateTraceContext()}, use the universal {@code sqs:sendMessage} target, which carries the
 * attributes and the trace context as SQS message attributes. AWS SDK failures are wrapped in a
 * {@link SchedulerOperationException}.
 * <p>
 * Every operation is recorded as a {@link SchedulerTemplateObservation} named {@code spring.aws.scheduler.template}
 * when an {@link ObservationRegistry} is set.
 *
 * @author Dominik Kovács
 * @since 4.3.0
 */
public class SchedulerTemplate implements SchedulerOperations {

	private static final FlexibleTimeWindow FLEXIBLE_TIME_WINDOW_OFF = FlexibleTimeWindow.builder()
			.mode(FlexibleTimeWindowMode.OFF).build();

	private static final String SQS_SEND_MESSAGE_TARGET_ARN = "arn:aws:scheduler:::aws-sdk:sqs:sendMessage";

	private static final SchedulerTemplateObservation.DefaultConvention DEFAULT_OBSERVATION_CONVENTION = new SchedulerTemplateObservation.DefaultConvention();

	private final SchedulerClient schedulerClient;

	private final JsonMapper jsonMapper;

	@Nullable
	private final SqsQueueResolver queueResolver;

	@Nullable
	private final String defaultRoleArn;

	private final String defaultGroupName;

	private final ObservationRegistry observationRegistry;

	private final SchedulerTemplateObservation.@Nullable Convention observationConvention;

	private SchedulerTemplate(Builder builder) {
		Assert.notNull(builder.schedulerClient, "schedulerClient must be set");
		this.schedulerClient = builder.schedulerClient;
		this.jsonMapper = builder.jsonMapper;
		this.queueResolver = builder.queueResolver;
		this.defaultRoleArn = builder.defaultRoleArn;
		this.defaultGroupName = builder.defaultGroupName;
		this.observationRegistry = builder.observationRegistry;
		this.observationConvention = builder.observationConvention;
	}

	/**
	 * Create a builder for a {@link SchedulerTemplate}. Only {@link Builder#schedulerClient(SchedulerClient)} is
	 * required.
	 */
	public static Builder builder() {
		return new Builder();
	}

	@Override
	public Schedule schedule(Consumer<ScheduleOptions> options) {
		ScheduleOptionsImpl schedule = prepare(options);
		SchedulerTemplateObservation.Context context = new SchedulerTemplateObservation.Context("schedule",
				schedule.groupName, schedule.name);
		return execute(context, () -> {
			Target target = target(schedule, context.getPropagationHeaders());
			CreateScheduleRequest request = CreateScheduleRequest.builder().name(schedule.name)
					.groupName(schedule.groupName).scheduleExpression(schedule.expression())
					.scheduleExpressionTimezone(schedule.expressionTimezone())
					.actionAfterCompletion(schedule.actionAfterCompletion())
					.flexibleTimeWindow(schedule.toFlexibleTimeWindow())
					.state(software.amazon.awssdk.services.scheduler.model.ScheduleState.ENABLED)
					.description(schedule.description).target(target).build();
			return schedule.toSchedule(this.schedulerClient.createSchedule(request).scheduleArn(), target);
		});
	}

	@Override
	public Schedule reschedule(Consumer<ScheduleOptions> options) {
		ScheduleOptionsImpl schedule = prepare(options);
		SchedulerTemplateObservation.Context context = new SchedulerTemplateObservation.Context("reschedule",
				schedule.groupName, schedule.name);
		return execute(context, () -> {
			Target target = target(schedule, context.getPropagationHeaders());
			UpdateScheduleRequest request = UpdateScheduleRequest.builder().name(schedule.name)
					.groupName(schedule.groupName).scheduleExpression(schedule.expression())
					.scheduleExpressionTimezone(schedule.expressionTimezone())
					.actionAfterCompletion(schedule.actionAfterCompletion())
					.flexibleTimeWindow(schedule.toFlexibleTimeWindow())
					.state(software.amazon.awssdk.services.scheduler.model.ScheduleState.ENABLED)
					.description(schedule.description).target(target).build();
			return schedule.toSchedule(this.schedulerClient.updateSchedule(request).scheduleArn(), target);
		});
	}

	@Override
	public boolean cancel(String name) {
		return cancel(this.defaultGroupName, name);
	}

	@Override
	public boolean cancel(String groupName, String name) {
		Assert.hasText(groupName, "groupName must not be empty");
		Assert.hasText(name, "name must not be empty");
		return execute(new SchedulerTemplateObservation.Context("cancel", groupName, name), () -> {
			try {
				this.schedulerClient
						.deleteSchedule(DeleteScheduleRequest.builder().groupName(groupName).name(name).build());
				return true;
			}
			catch (ResourceNotFoundException ex) {
				return false;
			}
		});
	}

	@Override
	public Optional<Schedule> find(String name) {
		return find(this.defaultGroupName, name);
	}

	@Override
	public Optional<Schedule> find(String groupName, String name) {
		Assert.hasText(groupName, "groupName must not be empty");
		Assert.hasText(name, "name must not be empty");
		return execute(new SchedulerTemplateObservation.Context("find", groupName, name), () -> {
			try {
				return Optional.of(toSchedule(this.schedulerClient
						.getSchedule(GetScheduleRequest.builder().groupName(groupName).name(name).build())));
			}
			catch (ResourceNotFoundException ex) {
				return Optional.empty();
			}
		});
	}

	private static Schedule toSchedule(GetScheduleResponse response) {
		String timezone = response.scheduleExpressionTimezone();
		ScheduleState state = response.state() == software.amazon.awssdk.services.scheduler.model.ScheduleState.DISABLED
				? ScheduleState.DISABLED
				: ScheduleState.ENABLED;
		return new Schedule(response.name(), response.groupName(), response.arn(), response.scheduleExpression(),
				timezone != null ? ZoneId.of(timezone) : null, response.target().arn(), response.target().input(),
				state, maximumWindow(response.flexibleTimeWindow()), response.description());
	}

	@Nullable
	private static Duration maximumWindow(@Nullable FlexibleTimeWindow window) {
		if (window == null || window.mode() != FlexibleTimeWindowMode.FLEXIBLE
				|| window.maximumWindowInMinutes() == null) {
			return null;
		}
		return Duration.ofMinutes(window.maximumWindowInMinutes());
	}

	private ScheduleOptionsImpl prepare(Consumer<ScheduleOptions> options) {
		Assert.notNull(options, "options must not be null");
		ScheduleOptionsImpl schedule = new ScheduleOptionsImpl(this.defaultGroupName, this.defaultRoleArn);
		options.accept(schedule);
		schedule.validate();
		String queue = schedule.sqsTarget;
		if (queue != null && schedule.usesSendMessageTarget()) {
			Assert.state(SqsQueue.isUrl(queue) || this.queueResolver != null,
					() -> "sqsTarget '" + queue + "' needs an SqsQueueResolver to look up the queue URL for "
							+ "messageAttribute or propagateTraceContext; pass the queue URL or configure an "
							+ "SqsAsyncClientQueueResolver");
		}
		else if (queue != null) {
			Assert.state(queue.startsWith("arn:") || this.queueResolver != null,
					() -> "sqsTarget '" + queue + "' is not a queue ARN and no SqsQueueResolver is configured; "
							+ "pass the queue ARN or configure an SqsAsyncClientQueueResolver");
		}
		return schedule;
	}

	private Target target(ScheduleOptionsImpl schedule, Map<String, String> propagationHeaders) {
		if (schedule.usesSendMessageTarget()) {
			// The observation collects trace headers whenever a tracer is present; send them only on opt-in
			return sendMessageTarget(schedule, schedule.propagateTraceContext ? propagationHeaders : Map.of());
		}
		Target.Builder target = Target.builder().arn(targetArn(schedule)).roleArn(schedule.roleArn)
				.input(serialize(schedule.payload));
		if (schedule.messageGroupId != null) {
			target.sqsParameters(sqs -> sqs.messageGroupId(schedule.messageGroupId));
		}
		return target.build();
	}

	private Target sendMessageTarget(ScheduleOptionsImpl schedule, Map<String, String> propagationHeaders) {
		String queue = schedule.sqsTarget;
		ObjectNode request = this.jsonMapper.createObjectNode();
		request.put("QueueUrl", SqsQueue.isUrl(queue) ? queue : this.queueResolver.resolve(queue).url());
		request.put("MessageBody", serialize(schedule.payload));
		if (schedule.messageGroupId != null) {
			request.put("MessageGroupId", schedule.messageGroupId);
		}
		Map<String, String> attributes = new LinkedHashMap<>(schedule.messageAttributes);
		attributes.putAll(propagationHeaders);
		if (!attributes.isEmpty()) {
			ObjectNode messageAttributes = request.putObject("MessageAttributes");
			attributes.forEach((name, value) -> messageAttributes.putObject(name).put("DataType", "String")
					.put("StringValue", value));
		}
		return Target.builder().arn(SQS_SEND_MESSAGE_TARGET_ARN).roleArn(schedule.roleArn)
				.input(this.jsonMapper.writeValueAsString(request)).build();
	}

	private String targetArn(ScheduleOptionsImpl schedule) {
		if (schedule.targetArn != null) {
			return schedule.targetArn;
		}
		String queue = schedule.sqsTarget;
		if (queue.startsWith("arn:")) {
			return queue;
		}
		return this.queueResolver.resolve(queue).arn();
	}

	private String serialize(Object payload) {
		return payload instanceof String text ? text : this.jsonMapper.writeValueAsString(payload);
	}

	private <T> T execute(SchedulerTemplateObservation.Context context, Supplier<T> call) {
		return SchedulerTemplateObservation.Documentation.TEMPLATE_OBSERVATION.observation(this.observationConvention,
				DEFAULT_OBSERVATION_CONVENTION, () -> context, this.observationRegistry).observe(() -> {
					try {
						return call.get();
					}
					catch (SdkException ex) {
						throw new SchedulerOperationException(
								"EventBridge Scheduler " + context.getOperation() + " failed for schedule '"
										+ context.getGroupName() + "/" + context.getScheduleName() + "'",
								ex);
					}
				});
	}

	/**
	 * Builder for a {@link SchedulerTemplate}.
	 */
	public static final class Builder {

		@Nullable
		private SchedulerClient schedulerClient;

		private JsonMapper jsonMapper = new JsonMapper();

		@Nullable
		private SqsQueueResolver queueResolver;

		@Nullable
		private String defaultRoleArn;

		private String defaultGroupName = "default";

		private ObservationRegistry observationRegistry = ObservationRegistry.NOOP;

		private SchedulerTemplateObservation.@Nullable Convention observationConvention;

		private Builder() {
		}

		/**
		 * The client every call goes through. Required.
		 */
		public Builder schedulerClient(SchedulerClient schedulerClient) {
			Assert.notNull(schedulerClient, "schedulerClient must not be null");
			this.schedulerClient = schedulerClient;
			return this;
		}

		/**
		 * Serializes payloads that are not a {@link String}. Defaults to a {@code new JsonMapper()}.
		 */
		public Builder jsonMapper(JsonMapper jsonMapper) {
			Assert.notNull(jsonMapper, "jsonMapper must not be null");
			this.jsonMapper = jsonMapper;
			return this;
		}

		/**
		 * Resolves SQS queues passed to {@link ScheduleOptions#sqsTarget(String)}. Without it, an SQS target must be a
		 * queue ARN, or a queue URL for schedules with {@link ScheduleOptions#messageAttribute(String, String)} or
		 * {@link ScheduleOptions#propagateTraceContext()}.
		 */
		public Builder queueResolver(SqsQueueResolver queueResolver) {
			Assert.notNull(queueResolver, "queueResolver must not be null");
			this.queueResolver = queueResolver;
			return this;
		}

		/**
		 * IAM role EventBridge Scheduler assumes to invoke a target, used when the options set none. Without it, every
		 * call must set {@link ScheduleOptions#roleArn(String)}.
		 */
		public Builder defaultRoleArn(String defaultRoleArn) {
			Assert.hasText(defaultRoleArn, "defaultRoleArn must not be empty");
			this.defaultRoleArn = defaultRoleArn;
			return this;
		}

		/**
		 * Schedule group used when a call sets none. Defaults to {@code default}, the group every AWS account has.
		 */
		public Builder defaultGroupName(String defaultGroupName) {
			Assert.hasText(defaultGroupName, "defaultGroupName must not be empty");
			this.defaultGroupName = defaultGroupName;
			return this;
		}

		/**
		 * Registry every operation is observed with. Defaults to {@link ObservationRegistry#NOOP}.
		 */
		public Builder observationRegistry(ObservationRegistry observationRegistry) {
			Assert.notNull(observationRegistry, "observationRegistry must not be null");
			this.observationRegistry = observationRegistry;
			return this;
		}

		/**
		 * Convention that replaces {@link SchedulerTemplateObservation.DefaultConvention}.
		 */
		public Builder observationConvention(SchedulerTemplateObservation.Convention observationConvention) {
			Assert.notNull(observationConvention, "observationConvention must not be null");
			this.observationConvention = observationConvention;
			return this;
		}

		public SchedulerTemplate build() {
			return new SchedulerTemplate(this);
		}

	}

	private static final class ScheduleOptionsImpl implements ScheduleOptions {

		private static final DateTimeFormatter AT_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")
				.withZone(ZoneOffset.UTC);

		private static final long MINUTES_PER_HOUR = 60;

		private static final long MINUTES_PER_DAY = 24 * MINUTES_PER_HOUR;

		private static final Pattern MESSAGE_ATTRIBUTE_NAME = Pattern.compile("[A-Za-z0-9_.-]{1,256}");

		@Nullable
		private String name;

		private String groupName;

		@Nullable
		private Instant at;

		@Nullable
		private String cron;

		@Nullable
		private Duration rate;

		@Nullable
		private ZoneId timezone;

		@Nullable
		private String description;

		@Nullable
		private String sqsTarget;

		@Nullable
		private String targetArn;

		@Nullable
		private String messageGroupId;

		@Nullable
		private String roleArn;

		@Nullable
		private Object payload;

		private boolean propagateTraceContext;

		private final Map<String, String> messageAttributes = new LinkedHashMap<>();

		@Nullable
		private Duration maximumWindow;

		private ScheduleOptionsImpl(String groupName, @Nullable String roleArn) {
			this.groupName = groupName;
			this.roleArn = roleArn;
		}

		@Override
		public ScheduleOptions name(String name) {
			Assert.hasText(name, "name must not be empty");
			this.name = name;
			return this;
		}

		@Override
		public ScheduleOptions groupName(String groupName) {
			Assert.hasText(groupName, "groupName must not be empty");
			this.groupName = groupName;
			return this;
		}

		@Override
		public ScheduleOptions at(Instant time) {
			Assert.notNull(time, "time must not be null");
			this.at = time;
			return this;
		}

		@Override
		public ScheduleOptions cron(String expression) {
			Assert.hasText(expression, "expression must not be empty");
			Assert.isTrue(!expression.startsWith("cron("),
					"expression must be the six cron fields without the cron(...) wrapper");
			this.cron = expression;
			return this;
		}

		@Override
		public ScheduleOptions rate(Duration rate) {
			Assert.notNull(rate, "rate must not be null");
			Assert.isTrue(
					rate.compareTo(Duration.ofMinutes(1)) >= 0 && rate.toSecondsPart() == 0 && rate.toNanosPart() == 0,
					() -> "rate must be at least one minute and a whole number of minutes, but was " + rate);
			this.rate = rate;
			return this;
		}

		@Override
		public ScheduleOptions timezone(ZoneId timezone) {
			Assert.notNull(timezone, "timezone must not be null");
			this.timezone = timezone;
			return this;
		}

		@Override
		public ScheduleOptions flexibleTimeWindow(Duration maximumWindow) {
			Assert.notNull(maximumWindow, "maximumWindow must not be null");
			Assert.isTrue(
					maximumWindow.compareTo(Duration.ofMinutes(1)) >= 0
							&& maximumWindow.compareTo(Duration.ofDays(1)) <= 0 && maximumWindow.toSecondsPart() == 0
							&& maximumWindow.toNanosPart() == 0,
					() -> "maximumWindow must be a whole number of minutes between 1 minute and 24 hours, but was "
							+ maximumWindow);
			this.maximumWindow = maximumWindow;
			return this;
		}

		@Override
		public ScheduleOptions description(String description) {
			Assert.hasText(description, "description must not be empty");
			this.description = description;
			return this;
		}

		@Override
		public ScheduleOptions sqsTarget(String queue) {
			Assert.hasText(queue, "queue must not be empty");
			this.sqsTarget = queue;
			return this;
		}

		@Override
		public ScheduleOptions target(String targetArn) {
			Assert.hasText(targetArn, "targetArn must not be empty");
			this.targetArn = targetArn;
			return this;
		}

		@Override
		public ScheduleOptions messageGroupId(String messageGroupId) {
			Assert.hasText(messageGroupId, "messageGroupId must not be empty");
			this.messageGroupId = messageGroupId;
			return this;
		}

		@Override
		public ScheduleOptions messageAttribute(String name, String value) {
			Assert.isTrue(isValidMessageAttributeName(name), () -> "messageAttribute name '" + name
					+ "' is invalid: SQS allows 1 to 256 letters, digits, '_', '-' and '.', no 'AWS.' or 'Amazon.' "
					+ "prefix in any casing, and no leading, trailing or consecutive periods");
			Assert.hasLength(value, () -> "messageAttribute '" + name + "' must have a value");
			this.messageAttributes.put(name, value);
			return this;
		}

		private static boolean isValidMessageAttributeName(@Nullable String name) {
			if (name == null || !MESSAGE_ATTRIBUTE_NAME.matcher(name).matches()) {
				return false;
			}
			String lowerCase = name.toLowerCase(Locale.ROOT);
			return !lowerCase.startsWith("aws.") && !lowerCase.startsWith("amazon.") && !name.startsWith(".")
					&& !name.endsWith(".") && !name.contains("..");
		}

		@Override
		public ScheduleOptions roleArn(String roleArn) {
			Assert.hasText(roleArn, "roleArn must not be empty");
			this.roleArn = roleArn;
			return this;
		}

		@Override
		public ScheduleOptions payload(Object payload) {
			Assert.notNull(payload, "payload must not be null");
			this.payload = payload;
			return this;
		}

		@Override
		public ScheduleOptions propagateTraceContext() {
			this.propagateTraceContext = true;
			return this;
		}

		private void validate() {
			Assert.notNull(this.name, "name must be set");
			Assert.isTrue(countSet(this.at, this.cron, this.rate) == 1, "exactly one of at, cron or rate must be set");
			Assert.isTrue(countSet(this.sqsTarget, this.targetArn) == 1,
					"exactly one of sqsTarget or target must be set");
			Assert.isTrue(this.messageGroupId == null || this.sqsTarget != null,
					"messageGroupId can only be used with sqsTarget");
			Assert.isTrue(this.messageAttributes.isEmpty() || this.sqsTarget != null,
					"messageAttribute can only be used with sqsTarget");
			String reserved = this.propagateTraceContext ? this.messageAttributes.keySet().stream()
					.filter(SchedulerTemplateObservation.Context.PROPAGATION_HEADERS::contains).findFirst().orElse(null)
					: null;
			Assert.isTrue(reserved == null, () -> "messageAttribute '" + reserved
					+ "' clashes with the trace context that propagateTraceContext sends");
			Assert.isTrue(this.timezone == null || this.cron != null, "timezone can only be used with cron");
			Assert.isTrue(!this.propagateTraceContext || this.at != null,
					"propagateTraceContext can only be used with at");
			Assert.isTrue(!this.propagateTraceContext || this.sqsTarget != null,
					"propagateTraceContext can only be used with sqsTarget");
			Assert.notNull(this.payload, "payload must be set");
			Assert.notNull(this.roleArn, "roleArn must be set, on the options or as the template's default role ARN");
		}

		private boolean usesSendMessageTarget() {
			return this.propagateTraceContext || !this.messageAttributes.isEmpty();
		}

		private static long countSet(@Nullable Object... values) {
			return Stream.of(values).filter(Objects::nonNull).count();
		}

		private String expression() {
			if (this.at != null) {
				return "at(" + AT_FORMAT.format(this.at) + ")";
			}
			if (this.cron != null) {
				return "cron(" + this.cron + ")";
			}
			return rateExpression(this.rate);
		}

		private static String rateExpression(Duration rate) {
			long minutes = rate.toMinutes();
			if (minutes % MINUTES_PER_DAY == 0) {
				return rateOf(minutes / MINUTES_PER_DAY, "day");
			}
			if (minutes % MINUTES_PER_HOUR == 0) {
				return rateOf(minutes / MINUTES_PER_HOUR, "hour");
			}
			return rateOf(minutes, "minute");
		}

		private static String rateOf(long value, String unit) {
			return "rate(" + value + " " + unit + (value == 1 ? "" : "s") + ")";
		}

		@Nullable
		private String expressionTimezone() {
			if (this.at != null) {
				return "UTC";
			}
			return this.timezone != null ? this.timezone.getId() : null;
		}

		private ActionAfterCompletion actionAfterCompletion() {
			return this.at != null ? ActionAfterCompletion.DELETE : ActionAfterCompletion.NONE;
		}

		private FlexibleTimeWindow toFlexibleTimeWindow() {
			if (this.maximumWindow == null) {
				return FLEXIBLE_TIME_WINDOW_OFF;
			}
			return FlexibleTimeWindow.builder().mode(FlexibleTimeWindowMode.FLEXIBLE)
					.maximumWindowInMinutes((int) this.maximumWindow.toMinutes()).build();
		}

		private Schedule toSchedule(String arn, Target target) {
			String expressionTimezone = expressionTimezone();
			return new Schedule(this.name, this.groupName, arn, expression(),
					expressionTimezone != null ? ZoneId.of(expressionTimezone) : null, target.arn(), target.input(),
					ScheduleState.ENABLED, this.maximumWindow, this.description);
		}

	}

}
