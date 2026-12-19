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
	 * @throws SchedulerOperationException if AWS rejects the call, for example because a schedule with the same name
	 *     already exists in the group
	 */
	Schedule schedule(Consumer<ScheduleOptions> options);

}
