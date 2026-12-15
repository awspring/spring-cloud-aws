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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.awspring.cloud.sns.core.batch.BatchResult;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.arns.Arn;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.BatchRequestTooLongException;
import software.amazon.awssdk.services.sns.model.BatchResultErrorEntry;
import software.amazon.awssdk.services.sns.model.MessageAttributeValue;
import software.amazon.awssdk.services.sns.model.PublishBatchRequest;
import software.amazon.awssdk.services.sns.model.PublishBatchRequestEntry;
import software.amazon.awssdk.services.sns.model.PublishBatchResponse;
import software.amazon.awssdk.services.sns.model.PublishBatchResultEntry;
import software.amazon.awssdk.services.sns.model.SnsException;

/**
 * Tests for {@link SizeAwareBatchExecutionStrategy}.
 *
 * @author Tyler Gregory
 */
@ExtendWith(MockitoExtension.class)
class SizeAwareBatchExecutionStrategyTest {

	private static final Arn TOPIC_ARN = Arn.fromString("arn:aws:sns:us-east-1:000000000000:test-topic");

	@Mock
	private SnsClient snsClient;

	@Captor
	private ArgumentCaptor<PublishBatchRequest> requestCaptor;

	@Test
	void returnsEmptyResultForEmptyEntries() {
		var strategy = new SizeAwareBatchExecutionStrategy(snsClient);

		BatchResult result = strategy.send(TOPIC_ARN, Collections.emptyList());

		assertThat(result.results()).isEmpty();
		assertThat(result.errors()).isEmpty();
		verifyNoInteractions(snsClient);
	}

	@Test
	void rejectsNonPositiveSizeLimit() {
		assertThatThrownBy(() -> new SizeAwareBatchExecutionStrategy(snsClient, 0))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void splitsByEntryCountWhenEntriesAreSmall() {
		var strategy = new SizeAwareBatchExecutionStrategy(snsClient);
		respondWithSuccessForEveryEntry();

		BatchResult result = strategy.send(TOPIC_ARN, entries(12, 10));

		assertThat(result.results()).hasSize(12);
		assertThat(result.errors()).isEmpty();
		assertThat(sentBatchIds()).containsExactly(List.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "10"),
				List.of("11", "12"));
	}

	@Test
	void splitsTenEntriesOfThirtyKibibytesAtTheDefaultLimit() {
		var strategy = new SizeAwareBatchExecutionStrategy(snsClient);
		respondWithSuccessForEveryEntry();

		BatchResult result = strategy.send(TOPIC_ARN, entries(10, 30 * 1024));

		assertThat(result.results()).hasSize(10);
		assertThat(result.errors()).isEmpty();
		// 8 entries are 240 KiB, a ninth would be 270 KiB and pass the 256 KiB limit
		assertThat(sentBatchIds()).containsExactly(List.of("1", "2", "3", "4", "5", "6", "7", "8"), List.of("9", "10"));
	}

	@Test
	void keepsEntriesThatExactlyReachTheLimitInOneRequest() {
		var strategy = new SizeAwareBatchExecutionStrategy(snsClient, 100);
		respondWithSuccessForEveryEntry();

		strategy.send(TOPIC_ARN, entries(3, 50));

		assertThat(sentBatchIds()).containsExactly(List.of("1", "2"), List.of("3"));
	}

	@Test
	void sendsAnEntryAboveTheLimitInARequestOfItsOwn() {
		var strategy = new SizeAwareBatchExecutionStrategy(snsClient, 100);
		respondWithSuccessForEveryEntry();
		List<PublishBatchRequestEntry> entries = List.of(entry("1", 10), entry("2", 150), entry("3", 10));

		strategy.send(TOPIC_ARN, entries);

		assertThat(sentBatchIds()).containsExactly(List.of("1"), List.of("2"), List.of("3"));
	}

	@Test
	void countsMessageAttributesAndMultiByteCharacters() {
		var strategy = new SizeAwareBatchExecutionStrategy(snsClient, 100);
		respondWithSuccessForEveryEntry();
		// 20 two-byte characters: 40 bytes
		PublishBatchRequestEntry multiByte = PublishBatchRequestEntry.builder().id("1").message("é".repeat(20)).build();
		// 10 + name 4 + type 6 + value 30 = 50 bytes
		PublishBatchRequestEntry withStringAttribute = PublishBatchRequestEntry.builder().id("2")
				.message("a".repeat(10))
				.messageAttributes(Map.of("name",
						MessageAttributeValue.builder().dataType("String").stringValue("b".repeat(30)).build()))
				.build();
		// 5 + name 3 + type 6 + value 20 = 34 bytes; 40 + 50 + 34 passes 100
		PublishBatchRequestEntry withBinaryAttribute = PublishBatchRequestEntry
				.builder().id("3").message("c".repeat(5)).messageAttributes(Map.of("bin", MessageAttributeValue
						.builder().dataType("Binary").binaryValue(SdkBytes.fromByteArray(new byte[20])).build()))
				.build();

		strategy.send(TOPIC_ARN, List.of(multiByte, withStringAttribute, withBinaryAttribute));

		assertThat(sentBatchIds()).containsExactly(List.of("1", "2"), List.of("3"));
	}

	@Test
	void passesCorrectTopicArnInRequest() {
		var strategy = new SizeAwareBatchExecutionStrategy(snsClient);
		respondWithSuccessForEveryEntry();

		strategy.send(TOPIC_ARN, entries(1, 10));

		verify(snsClient).publishBatch(requestCaptor.capture());
		assertThat(requestCaptor.getValue().topicArn()).isEqualTo(TOPIC_ARN.toString());
	}

	@Test
	void combinesPartialFailuresAcrossRequests() {
		var strategy = new SizeAwareBatchExecutionStrategy(snsClient, 100);
		PublishBatchResponse first = PublishBatchResponse.builder()
				.successful(PublishBatchResultEntry.builder().id("1").messageId("m1").build())
				.failed(BatchResultErrorEntry.builder().id("2").code("InvalidParameter").message("Invalid")
						.senderFault(true).build())
				.build();
		PublishBatchResponse second = PublishBatchResponse.builder()
				.successful(PublishBatchResultEntry.builder().id("3").messageId("m3").build()).build();
		when(snsClient.publishBatch(any(PublishBatchRequest.class))).thenReturn(first).thenReturn(second);

		BatchResult result = strategy.send(TOPIC_ARN, entries(3, 50));

		assertThat(result.results()).extracting(BatchResult.SnsResult::messageId).containsExactly("m1", "m3");
		assertThat(result.errors()).extracting(BatchResult.SnsError::batchId).containsExactly("2");
	}

	@Test
	void keepsResultsOfOtherRequestsWhenOneRequestFailsWithAServiceError() {
		var strategy = new SizeAwareBatchExecutionStrategy(snsClient, 100);
		SnsException tooLong = BatchRequestTooLongException.builder().message("too long").statusCode(400)
				.awsErrorDetails(AwsErrorDetails.builder().errorCode("BatchRequestTooLong").build()).build();
		when(snsClient.publishBatch(any(PublishBatchRequest.class))).thenReturn(successFor("1", "2")).thenThrow(tooLong)
				.thenReturn(successFor("5"));

		BatchResult result = strategy.send(TOPIC_ARN, entries(5, 50));

		assertThat(result.results()).extracting(BatchResult.SnsResult::batchId).containsExactly("1", "2", "5");
		assertThat(result.errors()).extracting(BatchResult.SnsError::batchId).containsExactly("3", "4");
		assertThat(result.errors()).allSatisfy(error -> {
			assertThat(error.code()).isEqualTo("BatchRequestTooLong");
			assertThat(error.message()).contains("too long");
			assertThat(error.senderFault()).isTrue();
		});
		verify(snsClient, times(3)).publishBatch(any(PublishBatchRequest.class));
	}

	@Test
	void reportsAServerErrorAsNotTheFaultOfTheSender() {
		var strategy = new SizeAwareBatchExecutionStrategy(snsClient);
		SnsException internal = (SnsException) SnsException.builder().message("internal").statusCode(500)
				.awsErrorDetails(AwsErrorDetails.builder().errorCode("InternalError").build()).build();
		when(snsClient.publishBatch(any(PublishBatchRequest.class))).thenThrow(internal);

		BatchResult result = strategy.send(TOPIC_ARN, entries(2, 10));

		assertThat(result.results()).isEmpty();
		assertThat(result.errors()).extracting(BatchResult.SnsError::batchId).containsExactly("1", "2");
		assertThat(result.errors()).allSatisfy(error -> {
			assertThat(error.code()).isEqualTo("InternalError");
			assertThat(error.senderFault()).isFalse();
		});
	}

	@Test
	void reportsAClientSideFailureWithTheExceptionName() {
		var strategy = new SizeAwareBatchExecutionStrategy(snsClient);
		when(snsClient.publishBatch(any(PublishBatchRequest.class)))
				.thenThrow(SdkClientException.create("connection reset"));

		BatchResult result = strategy.send(TOPIC_ARN, entries(1, 10));

		assertThat(result.errors()).singleElement().satisfies(error -> {
			assertThat(error.batchId()).isEqualTo("1");
			assertThat(error.code()).isEqualTo("SdkClientException");
			assertThat(error.message()).contains("connection reset");
			assertThat(error.senderFault()).isFalse();
		});
	}

	@Test
	void doesNotCatchExceptionsThatDoNotComeFromTheSdk() {
		var strategy = new SizeAwareBatchExecutionStrategy(snsClient);
		when(snsClient.publishBatch(any(PublishBatchRequest.class))).thenThrow(new IllegalStateException("bug"));

		assertThatThrownBy(() -> strategy.send(TOPIC_ARN, entries(1, 10))).isInstanceOf(IllegalStateException.class);
	}

	private void respondWithSuccessForEveryEntry() {
		when(snsClient.publishBatch(any(PublishBatchRequest.class))).thenAnswer(invocation -> {
			PublishBatchRequest request = invocation.getArgument(0);
			return successFor(request.publishBatchRequestEntries().stream().map(PublishBatchRequestEntry::id)
					.toArray(String[]::new));
		});
	}

	private List<List<String>> sentBatchIds() {
		verify(snsClient, atLeastOnce()).publishBatch(requestCaptor.capture());
		return requestCaptor.getAllValues().stream().map(
				request -> request.publishBatchRequestEntries().stream().map(PublishBatchRequestEntry::id).toList())
				.toList();
	}

	private static List<PublishBatchRequestEntry> entries(int count, int messageBytes) {
		List<PublishBatchRequestEntry> entries = new ArrayList<>();
		for (int i = 1; i <= count; i++) {
			entries.add(entry(String.valueOf(i), messageBytes));
		}
		return entries;
	}

	private static PublishBatchRequestEntry entry(String id, int messageBytes) {
		return PublishBatchRequestEntry.builder().id(id).message("a".repeat(messageBytes)).build();
	}

	private static PublishBatchResponse successFor(String... ids) {
		List<PublishBatchResultEntry> results = new ArrayList<>();
		for (String id : ids) {
			results.add(PublishBatchResultEntry.builder().id(id).messageId("m" + id).build());
		}
		return PublishBatchResponse.builder().successful(results).build();
	}

}
