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

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.util.Assert;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import software.amazon.awssdk.services.sqs.model.GetQueueAttributesRequest;
import software.amazon.awssdk.services.sqs.model.GetQueueUrlRequest;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

/**
 * {@link SqsQueueResolver} that looks up queues with an {@link SqsAsyncClient} and caches the result per queue:
 * <ul>
 * <li>a name with {@code GetQueueUrl} and {@code GetQueueAttributes(QueueArn)},</li>
 * <li>a URL with {@code GetQueueAttributes(QueueArn)},</li>
 * <li>an ARN with {@code GetQueueUrl} for the queue name and owner account in the ARN.</li>
 * </ul>
 * The ARN is not derived from the URL, because the URLs of local emulators carry no region. A queue ARN is looked up in
 * the region of the {@code SqsAsyncClient}. Concurrent first lookups of the same queue may each call SQS; the first
 * result is kept. Failed lookups are not cached, and the SDK exception is rethrown as is.
 *
 * @author Dominik Kovács
 * @since 4.3.0
 */
public class SqsAsyncClientQueueResolver implements SqsQueueResolver {

	private final SqsAsyncClient sqsAsyncClient;

	private final Map<String, SqsQueue> queues = new ConcurrentHashMap<>();

	public SqsAsyncClientQueueResolver(SqsAsyncClient sqsAsyncClient) {
		Assert.notNull(sqsAsyncClient, "sqsAsyncClient must not be null");
		this.sqsAsyncClient = sqsAsyncClient;
	}

	@Override
	public SqsQueue resolve(String queue) {
		Assert.hasText(queue, "queue must not be empty");
		SqsQueue cached = this.queues.get(queue);
		if (cached != null) {
			return cached;
		}
		SqsQueue resolved = lookUp(queue);
		SqsQueue previous = this.queues.putIfAbsent(queue, resolved);
		return previous != null ? previous : resolved;
	}

	private SqsQueue lookUp(String queue) {
		if (queue.startsWith("arn:")) {
			return new SqsQueue(queue, lookUpUrlOfArn(queue));
		}
		String queueUrl = isUrl(queue) ? queue
				: join(this.sqsAsyncClient.getQueueUrl(GetQueueUrlRequest.builder().queueName(queue).build()))
						.queueUrl();
		String queueArn = join(this.sqsAsyncClient.getQueueAttributes(GetQueueAttributesRequest.builder()
				.queueUrl(queueUrl).attributeNames(QueueAttributeName.QUEUE_ARN).build())).attributes()
				.get(QueueAttributeName.QUEUE_ARN);
		Assert.state(queueArn != null, () -> "Queue '" + queue + "' returned no QueueArn attribute");
		return new SqsQueue(queueArn, queueUrl);
	}

	private String lookUpUrlOfArn(String queueArn) {
		// arn:partition:sqs:region:account:name
		String[] parts = queueArn.split(":", 6);
		Assert.isTrue(parts.length == 6 && "sqs".equals(parts[2]) && !parts[4].isEmpty() && !parts[5].isEmpty(),
				() -> "Queue ARN '" + queueArn + "' must have the form arn:<partition>:sqs:<region>:<account>:<name>");
		return join(this.sqsAsyncClient
				.getQueueUrl(GetQueueUrlRequest.builder().queueName(parts[5]).queueOwnerAWSAccountId(parts[4]).build()))
				.queueUrl();
	}

	private static boolean isUrl(String queue) {
		return queue.startsWith("https://") || queue.startsWith("http://");
	}

	private static <T> T join(CompletableFuture<T> future) {
		try {
			return future.join();
		}
		catch (CompletionException ex) {
			if (ex.getCause() instanceof RuntimeException cause) {
				throw cause;
			}
			throw ex;
		}
	}

}
