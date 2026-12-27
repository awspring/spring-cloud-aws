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
import java.time.ZoneId;
import org.jspecify.annotations.Nullable;

/**
 * An EventBridge Scheduler schedule, as created, replaced or found by {@link SchedulerOperations}.
 *
 * @param name the schedule name, unique within its group
 * @param groupName the schedule group
 * @param arn the schedule ARN
 * @param expression the schedule expression, for example {@code at(2027-01-05T09:00:00)}, {@code cron(0 2 * * ? *)}
 * or {@code rate(1 day)}
 * @param timezone the timezone the expression is evaluated in, or {@code null} if none was set and AWS uses UTC
 * @param targetArn the ARN of the target the schedule invokes
 * @param input the input passed to the target: for schedules with message attributes or trace propagation, the
 * {@code SendMessage} request of the universal {@code sqs:sendMessage} target; {@code null} only for schedules
 * created without input outside {@link SchedulerOperations}
 * @param state whether the schedule invokes its target
 * @param flexibleTimeWindow the window after the scheduled time within which the target is invoked, or {@code null}
 * if the flexible time window is off
 * @param description the schedule's description, or {@code null} if none was set
 * @author Dominik Kovács
 * @since 4.3.0
 */
public record Schedule(String name, String groupName, String arn, String expression, @Nullable ZoneId timezone,
		String targetArn, @Nullable String input, ScheduleState state, @Nullable Duration flexibleTimeWindow,
		@Nullable String description) {
}
