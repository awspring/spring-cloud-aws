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

	ScheduleOptions description(String description);

	/**
	 * Targets an SQS queue, given as a queue ARN, or as a queue name or URL if the template has a
	 * {@link SqsQueueResolver}.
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
	 * IAM role EventBridge Scheduler assumes to invoke the target. Defaults to the template's default role.
	 */
	ScheduleOptions roleArn(String roleArn);

	/**
	 * Input passed to the target: a {@link String} as-is, any other object serialized to JSON.
	 */
	ScheduleOptions payload(Object payload);

	/**
	 * Propagates the current trace context to the SQS message as message attributes, so an observed
	 * {@code @SqsListener} continues the trace. The schedule then uses EventBridge Scheduler's universal
	 * {@code sqs:sendMessage} target instead of the SQS templated target. Only valid with {@link #at(Instant)} and
	 * {@link #sqsTarget(String)}, and requires a {@link SqsQueueResolver} on the template. Requires observation to be
	 * enabled on the template: without an {@code ObservationRegistry} with a tracer, the universal target is still used
	 * but no trace context is sent. The trace context is captured when the schedule is created, so the delivery span
	 * becomes a child of the schedule's client span.
	 */
	ScheduleOptions propagateTraceContext();

}
