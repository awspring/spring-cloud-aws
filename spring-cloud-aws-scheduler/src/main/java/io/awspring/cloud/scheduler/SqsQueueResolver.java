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

/**
 * Resolves an SQS queue, given as a queue name, URL or ARN, to its ARN and URL. {@link SchedulerTemplate} uses it for
 * {@link ScheduleOptions#sqsTarget(String)}: the ARN for templated targets, the URL when
 * {@link ScheduleOptions#messageAttribute(String, String)} or {@link ScheduleOptions#propagateTraceContext()} sends the
 * message through EventBridge Scheduler's universal {@code sqs:sendMessage} target.
 *
 * @author Dominik Kovács
 * @since 4.3.0
 * @see SqsAsyncClientQueueResolver
 */
@FunctionalInterface
public interface SqsQueueResolver {

	/**
	 * Throws if the queue cannot be resolved; {@link SchedulerTemplate} wraps an {@code SdkException} in a
	 * {@link SchedulerOperationException}.
	 * @param queue a queue name, URL or ARN
	 * @return the queue's ARN and URL
	 * @throws RuntimeException if the queue does not exist or cannot be looked up
	 */
	SqsQueue resolve(String queue);

}
