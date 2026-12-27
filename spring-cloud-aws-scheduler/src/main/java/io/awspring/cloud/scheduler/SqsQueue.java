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

import org.springframework.util.Assert;

/**
 * An SQS queue resolved by an {@link SqsQueueResolver}.
 *
 * @param arn the queue ARN
 * @param url the queue URL
 * @author Dominik Kovács
 * @since 4.3.0
 */
public record SqsQueue(String arn, String url) {

	public SqsQueue {
		Assert.hasText(arn, "arn must not be empty");
		Assert.hasText(url, "url must not be empty");
	}

	/**
	 * Whether the given queue reference is a queue URL rather than a name or ARN.
	 */
	static boolean isUrl(String queue) {
		return queue.startsWith("https://") || queue.startsWith("http://");
	}

}
