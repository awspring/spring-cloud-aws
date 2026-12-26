/*
 * Copyright 2013-2022 the original author or authors.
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
package io.awspring.cloud.sns.core.batch.executor;

import io.awspring.cloud.sns.core.batch.BatchResult;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.util.Assert;
import software.amazon.awssdk.arns.Arn;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.BatchResultErrorEntry;
import software.amazon.awssdk.services.sns.model.MessageAttributeValue;
import software.amazon.awssdk.services.sns.model.PublishBatchRequest;
import software.amazon.awssdk.services.sns.model.PublishBatchRequestEntry;
import software.amazon.awssdk.services.sns.model.PublishBatchResponse;
import software.amazon.awssdk.services.sns.model.PublishBatchResultEntry;

/**
 * {@link BatchExecutionStrategy} that splits entries into requests by entry count and by total payload size, and
 * reports a failed request in the {@link BatchResult} instead of throwing.
 * <p>
 * SNS rejects a {@code PublishBatch} request when the combined size of its messages, bodies and message attributes
 * included, is above the {@code MaximumMessageSize} of the topic (256 KiB by default). This strategy starts a new
 * request when the next entry would pass {@code maxBatchBytes} or when the request already has 10 entries. An entry
 * that is larger than the limit on its own is sent in a request of its own.
 * <p>
 * Requests are sent one after another. When a request fails with an {@link SdkException}, every entry of that request
 * is added to {@link BatchResult#errors()} and the remaining requests are still sent, so the results of the other
 * requests are not lost. Callers have to check {@link BatchResult#hasErrors()}.
 * <p>
 * The size of an entry is an estimate: the UTF-8 length of the message plus, for each message attribute, the UTF-8
 * length of its name, data type and string value, or the length of its binary value.
 *
 * @author Tyler Gregory
 * @since 4.3.0
 */
public class SizeAwareBatchExecutionStrategy implements BatchExecutionStrategy {

	/**
	 * Default limit for the combined size of one request: the default {@code MaximumMessageSize} of an SNS topic.
	 */
	public static final int DEFAULT_MAX_BATCH_BYTES = 256 * 1024;

	private static final int MAX_SNS_BATCH_SIZE = 10;

	private final SnsClient snsClient;

	private final int maxBatchBytes;

	/**
	 * Creates a strategy with {@link #DEFAULT_MAX_BATCH_BYTES} as the size limit of one request.
	 *
	 * @param snsClient the client used to publish
	 */
	public SizeAwareBatchExecutionStrategy(SnsClient snsClient) {
		this(snsClient, DEFAULT_MAX_BATCH_BYTES);
	}

	/**
	 * Creates a strategy with a custom size limit, for topics with a different {@code MaximumMessageSize}.
	 *
	 * @param snsClient the client used to publish
	 * @param maxBatchBytes the maximum combined size, in bytes, of the entries of one request
	 */
	public SizeAwareBatchExecutionStrategy(SnsClient snsClient, int maxBatchBytes) {
		Assert.notNull(snsClient, "SnsClient cannot be null!");
		Assert.isTrue(maxBatchBytes > 0, "maxBatchBytes must be greater than 0");
		this.snsClient = snsClient;
		this.maxBatchBytes = maxBatchBytes;
	}

	/**
	 * Sends the entries to the specified SNS topic in as many requests as the entry count and the size limit require.
	 *
	 * @param topicArn The ARN of the SNS topic to publish to
	 * @param entries Collection of batch request entries to publish
	 * @return BatchResult containing successful results and any errors, including the entries of failed requests
	 */
	@Override
	public BatchResult send(Arn topicArn, Collection<PublishBatchRequestEntry> entries) {
		Assert.notNull(topicArn, "topicArn is required");
		Assert.notNull(entries, "entries are required");
		List<BatchResult.SnsResult> allResults = new ArrayList<>();
		List<BatchResult.SnsError> allErrors = new ArrayList<>();

		List<PublishBatchRequestEntry> batch = new ArrayList<>(MAX_SNS_BATCH_SIZE);
		long batchBytes = 0;
		for (PublishBatchRequestEntry entry : entries) {
			long entryBytes = sizeOf(entry);
			if (!batch.isEmpty() && (batch.size() == MAX_SNS_BATCH_SIZE || batchBytes + entryBytes > maxBatchBytes)) {
				processBatch(topicArn, batch, allResults, allErrors);
				batch.clear();
				batchBytes = 0;
			}
			batch.add(entry);
			batchBytes += entryBytes;
		}

		if (!batch.isEmpty()) {
			processBatch(topicArn, batch, allResults, allErrors);
		}

		return new BatchResult(allResults, allErrors);
	}

	private void processBatch(Arn topicArn, List<PublishBatchRequestEntry> batch, List<BatchResult.SnsResult> results,
			List<BatchResult.SnsError> errors) {
		PublishBatchRequest publishBatchRequest = PublishBatchRequest.builder().topicArn(topicArn.toString())
				.publishBatchRequestEntries(batch).build();

		PublishBatchResponse response;
		try {
			response = snsClient.publishBatch(publishBatchRequest);
		}
		catch (SdkException e) {
			for (PublishBatchRequestEntry entry : batch) {
				errors.add(new BatchResult.SnsError(entry.id(), errorCode(e), String.valueOf(e.getMessage()),
						isSenderFault(e)));
			}
			return;
		}

		for (PublishBatchResultEntry res : response.successful()) {
			results.add(new BatchResult.SnsResult(res.messageId(), res.id(), res.sequenceNumber()));
		}

		for (BatchResultErrorEntry error : response.failed()) {
			errors.add(new BatchResult.SnsError(error.id(), error.code(), error.message(), error.senderFault()));
		}
	}

	private static String errorCode(SdkException e) {
		if (e instanceof AwsServiceException serviceException && serviceException.awsErrorDetails() != null
				&& serviceException.awsErrorDetails().errorCode() != null) {
			return serviceException.awsErrorDetails().errorCode();
		}
		return e.getClass().getSimpleName();
	}

	private static boolean isSenderFault(SdkException e) {
		return e instanceof AwsServiceException serviceException && serviceException.statusCode() >= 400
				&& serviceException.statusCode() < 500;
	}

	private static long sizeOf(PublishBatchRequestEntry entry) {
		long size = utf8Length(entry.message());
		if (entry.hasMessageAttributes()) {
			for (Map.Entry<String, MessageAttributeValue> attribute : entry.messageAttributes().entrySet()) {
				MessageAttributeValue value = attribute.getValue();
				size += utf8Length(attribute.getKey());
				size += utf8Length(value.dataType());
				size += utf8Length(value.stringValue());
				if (value.binaryValue() != null) {
					size += value.binaryValue().asByteArrayUnsafe().length;
				}
			}
		}
		return size;
	}

	private static long utf8Length(@Nullable String value) {
		return value == null ? 0 : value.getBytes(StandardCharsets.UTF_8).length;
	}

}
