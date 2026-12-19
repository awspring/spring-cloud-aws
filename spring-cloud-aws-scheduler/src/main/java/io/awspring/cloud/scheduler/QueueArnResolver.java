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
 * Resolves an SQS queue name or URL to the queue ARN, so that {@link ScheduleOptions#sqsTarget(String)} accepts names
 * and URLs as well as ARNs.
 *
 * @author Dominik Kovács
 * @since 4.3.0
 * @see SqsQueueArnResolver
 */
@FunctionalInterface
public interface QueueArnResolver {

	/**
	 * @param queue a queue name or URL
	 * @return the queue ARN
	 */
	String resolveQueueArn(String queue);

}
