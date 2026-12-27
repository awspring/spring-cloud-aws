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

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

/**
 * Describes a schedule for {@link SchedulerOperations}.
 * <p>
 * Required: a {@link #name(String) name}, exactly one of {@link #at(Instant)}, {@link #cron(String)} or
 * {@link #rate(Duration)}, exactly one of {@link #sqsTarget(String)} or {@link #target(String)}, and a
 * {@link #payload(Object) payload}. A role must be set here or as the template's default role.
 *
 * @author Dominik Kovács
 * @since 4.3.0
 */
public interface ScheduleOptions {

	/**
	 * Name of the schedule, unique within its group.
	 */
	ScheduleOptions name(String name);

	/**
	 * Schedule group, which must exist. Defaults to the template's default group.
	 */
	ScheduleOptions groupName(String groupName);

	/**
	 * Fires the schedule once, at the given time truncated to whole seconds. EventBridge Scheduler deletes the schedule
	 * after it fires.
	 */
	ScheduleOptions at(Instant time);

	/**
	 * Fires the schedule on a cron expression, given as the six fields of an EventBridge Scheduler cron expression
	 * without the {@code cron(...)} wrapper, for example {@code "0 2 * * ? *"} for 02:00 every day.
	 */
	ScheduleOptions cron(String expression);

	/**
	 * Fires the schedule repeatedly. The rate must be at least one minute and a whole number of minutes.
	 */
	ScheduleOptions rate(Duration rate);

	/**
	 * Timezone a {@link #cron(String) cron} expression is evaluated in; AWS uses UTC if none is set. Only valid with
	 * {@link #cron(String)}.
	 */
	ScheduleOptions timezone(ZoneId timezone);

	/**
	 * Lets EventBridge Scheduler invoke the target at any time within the given window after the scheduled time, to
	 * spread load. The window must be a whole number of minutes, from 1 minute to 24 hours. Off by default.
	 */
	ScheduleOptions flexibleTimeWindow(Duration maximumWindow);

	ScheduleOptions description(String description);

	/**
	 * Targets an SQS queue, given as a queue ARN, URL or name. The templated SQS target needs the queue ARN, so a name
	 * or URL is looked up through the template's {@link SqsQueueResolver}. With
	 * {@link #messageAttribute(String, String)} or {@link #propagateTraceContext()}, the universal target needs the
	 * queue URL instead, so a name or ARN is looked up.
	 */
	ScheduleOptions sqsTarget(String queue);

	/**
	 * Targets any resource EventBridge Scheduler supports as a templated target, by ARN.
	 */
	ScheduleOptions target(String targetArn);

	/**
	 * Message group ID for a FIFO queue. Only valid with {@link #sqsTarget(String)}.
	 */
	ScheduleOptions messageGroupId(String messageGroupId);

	/**
	 * Adds a message attribute of type String to the SQS message. Only valid with {@link #sqsTarget(String)}; setting
	 * the same name again replaces the value. The name must follow SQS's rules: 1 to 256 letters, digits, {@code _},
	 * {@code -} and {@code .}, not starting with {@code AWS.} or {@code Amazon.} in any casing, and without leading,
	 * trailing or consecutive periods. The value must not be empty. With {@link #propagateTraceContext()}, the names
	 * {@code traceparent}, {@code tracestate}, {@code b3} and {@code baggage} are rejected. The schedule then uses
	 * EventBridge Scheduler's universal {@code sqs:sendMessage} target, which needs the queue URL: a queue name or ARN
	 * is looked up through the {@link SqsQueueResolver}, a URL is used as is.
	 */
	ScheduleOptions messageAttribute(String name, String value);

	/**
	 * IAM role EventBridge Scheduler assumes to invoke the target. Defaults to the template's default role.
	 */
	ScheduleOptions roleArn(String roleArn);

	/**
	 * Input passed to the target: a {@link String} as-is, any other object serialized to JSON.
	 */
	ScheduleOptions payload(Object payload);

	/**
	 * Propagates the current trace context to the target, so the trace continues when the schedule fires. Currently
	 * supported for one-time SQS schedules only, together with {@link #at(Instant)} and {@link #sqsTarget(String)}: the
	 * trace context is sent as SQS message attributes, so an observed {@code @SqsListener} continues the trace as a
	 * child of the schedule's client span, and the schedule uses EventBridge Scheduler's universal
	 * {@code sqs:sendMessage} target. Requires an {@link SqsQueueResolver}, unless the queue is given as a URL, and
	 * observation with a tracer on the template; without a tracer, no trace context is sent. Message attributes named
	 * {@code traceparent}, {@code tracestate}, {@code b3} or {@code baggage} are rejected.
	 */
	ScheduleOptions propagateTraceContext();

}
