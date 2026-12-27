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

import java.util.Optional;
import java.util.function.Consumer;

/**
 * Creates, replaces, cancels and finds Amazon EventBridge Scheduler schedules.
 *
 * @author Dominik Kovács
 * @since 4.3.0
 */
public interface SchedulerOperations {

	/**
	 * Creates a schedule.
	 * @param options sets the schedule's name, expression, target and payload, see {@link ScheduleOptions}
	 * @return the created schedule
	 * @throws IllegalArgumentException if the options are incomplete or contradict each other
	 * @throws IllegalStateException if no SqsQueueResolver is configured but the queue has to be looked up: a queue
	 *     name or URL for the templated SQS target, or a queue name or ARN with messageAttribute or
	 *     propagateTraceContext
	 * @throws SchedulerOperationException if AWS rejects the call, for example because a schedule with the same name
	 *     already exists in the group
	 */
	Schedule schedule(Consumer<ScheduleOptions> options);

	/**
	 * Replaces the whole definition of an existing schedule. Options that are not set fall back to their defaults, as
	 * for {@link #schedule(Consumer)}.
	 * @param options sets the schedule's name, expression, target and payload, see {@link ScheduleOptions}
	 * @return the replaced schedule
	 * @throws IllegalArgumentException if the options are incomplete or contradict each other
	 * @throws IllegalStateException if no SqsQueueResolver is configured but the queue has to be looked up: a queue
	 *     name or URL for the templated SQS target, or a queue name or ARN with messageAttribute or
	 *     propagateTraceContext
	 * @throws SchedulerOperationException if AWS rejects the call, for example because the schedule does not exist
	 */
	Schedule reschedule(Consumer<ScheduleOptions> options);

	/**
	 * Deletes a schedule from the default group.
	 * @return {@code false} if the schedule or its group does not exist, which includes a one-time schedule that has
	 * already fired
	 * @throws SchedulerOperationException if AWS rejects the call
	 */
	boolean cancel(String name);

	/**
	 * Deletes a schedule from the given group.
	 * @return {@code false} if the schedule or its group does not exist, which includes a one-time schedule that has
	 * already fired
	 * @throws SchedulerOperationException if AWS rejects the call
	 */
	boolean cancel(String groupName, String name);

	/**
	 * Looks up a schedule in the default group.
	 * @return the schedule, or empty if the schedule or its group does not exist
	 * @throws SchedulerOperationException if AWS rejects the call
	 */
	Optional<Schedule> find(String name);

	/**
	 * Looks up a schedule in the given group.
	 * @return the schedule, or empty if the schedule or its group does not exist
	 * @throws SchedulerOperationException if AWS rejects the call
	 */
	Optional<Schedule> find(String groupName, String name);

}
