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
 * {@link QueueArnResolver} that looks up the queue ARN with {@code GetQueueUrl} (for a name) and
 * {@code GetQueueAttributes}, and caches it per queue. The ARN is not derived from the URL, because the URLs of local
 * emulators carry no region.
 * <p>
 * Failed lookups are not cached. The SDK exception is rethrown as is. Concurrent first lookups of the same queue may
 * each call SQS; the first result is kept.
 *
 * @author Dominik Kovács
 * @since 4.3.0
 */
public class SqsQueueArnResolver implements QueueArnResolver {

	private final SqsAsyncClient sqsAsyncClient;

	private final Map<String, String> queueArns = new ConcurrentHashMap<>();

	public SqsQueueArnResolver(SqsAsyncClient sqsAsyncClient) {
		Assert.notNull(sqsAsyncClient, "sqsAsyncClient must not be null");
		this.sqsAsyncClient = sqsAsyncClient;
	}

	@Override
	public String resolveQueueArn(String queue) {
		Assert.hasText(queue, "queue must not be empty");
		String cached = this.queueArns.get(queue);
		if (cached != null) {
			return cached;
		}
		String queueArn = lookUpQueueArn(queue);
		String previous = this.queueArns.putIfAbsent(queue, queueArn);
		return previous != null ? previous : queueArn;
	}

	private String lookUpQueueArn(String queue) {
		String queueUrl = isUrl(queue) ? queue
				: join(this.sqsAsyncClient.getQueueUrl(GetQueueUrlRequest.builder().queueName(queue).build()))
						.queueUrl();
		String queueArn = join(this.sqsAsyncClient.getQueueAttributes(GetQueueAttributesRequest.builder()
				.queueUrl(queueUrl).attributeNames(QueueAttributeName.QUEUE_ARN).build())).attributes()
				.get(QueueAttributeName.QUEUE_ARN);
		Assert.state(queueArn != null, () -> "Queue '" + queue + "' returned no QueueArn attribute");
		return queueArn;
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
