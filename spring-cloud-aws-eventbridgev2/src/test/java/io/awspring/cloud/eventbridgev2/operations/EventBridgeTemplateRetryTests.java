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
package io.awspring.cloud.eventbridgev2.operations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.awspring.cloud.eventbridgev2.operations.BatchSendResult.Entry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.util.backoff.FixedBackOff;
import software.amazon.awssdk.services.eventbridgev2.EventBridgeV2AsyncClient;
import software.amazon.awssdk.services.eventbridgev2.model.PutEventsRequest;
import software.amazon.awssdk.services.eventbridgev2.model.PutEventsRequestEntry;
import software.amazon.awssdk.services.eventbridgev2.model.PutEventsResponse;
import software.amazon.awssdk.services.eventbridgev2.model.PutEventsResultEntry;
import software.amazon.awssdk.services.eventbridgev2.model.ResourceNotFoundException;
import software.amazon.awssdk.services.eventbridgev2.model.SuccessCode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Tests for the retries of {@link EventBridgeTemplate}.
 *
 * @author Khaja Mohammed
 */
class EventBridgeTemplateRetryTests {

	private static final String ARN = "arn:aws:events:eu-west-1:111122223333:event-busv2/orders/abcdefghijklmnopqrstuvwxy";

	private final EventBridgeV2AsyncClient client = mock(EventBridgeV2AsyncClient.class);

	private final EventBridgeTemplate template = new EventBridgeTemplate(this.client,
			eventBus -> CompletableFuture.completedFuture(ARN), new JsonMapper());

	/**
	 * The detail types of each call.
	 */
	private final List<List<String>> calls = new ArrayList<>();

	/**
	 * The error codes each detail type is answered with, before it is accepted.
	 */
	private final Map<String, List<String>> errors = new HashMap<>();

	@BeforeEach
	void setUp() {
		when(this.client.putEvents(any(PutEventsRequest.class))).thenAnswer(invocation -> {
			PutEventsRequest request = invocation.getArgument(0);
			this.calls.add(request.entries().stream().map(PutEventsRequestEntry::detailType).toList());
			return CompletableFuture.completedFuture(
					PutEventsResponse.builder().entries(request.entries().stream().map(this::answer).toList()).build());
		});
	}

	@Test
	void doesNotRetryByDefault() {
		this.errors.put("b", errors("Throttling", 1));

		BatchSendResult result = this.template.sendBatch(requests("a", "b"));

		assertThat(this.calls).containsExactly(List.of("a", "b"));
		assertThat(result.failed()).extracting(Entry::index).containsExactly(1);
	}

	@Test
	void sendsOnlyThrottledEventsAndInternalErrorsAgain() {
		this.template.setRetryBackOff(new FixedBackOff(1, 5));
		this.errors.put("a", errors("Throttling", 1));
		this.errors.put("b", errors("MalformedDetail", 1));
		this.errors.put("d", errors("InternalError", 2));

		BatchSendResult result = this.template.sendBatch(requests("a", "b", "c", "d"));

		assertThat(this.calls).containsExactly(List.of("a", "b", "c", "d"), List.of("a", "d"), List.of("d"));
		assertThat(result.entries()).extracting(entry -> entry.request().detailType()).containsExactly("a", "b", "c",
				"d");
		assertThat(result.successful()).extracting(SendResult::eventId).containsExactly("id-a", "id-c", "id-d");
		assertThat(result.failed()).singleElement()
				.satisfies(entry -> assertThat(entry.failure().errorCode()).isEqualTo("MalformedDetail"));
	}

	@Test
	void reportsTheLastErrorWhenTheBackOffStops() {
		this.template.setRetryBackOff(new FixedBackOff(1, 2));
		this.errors.put("a", List.of("Throttling", "Throttling", "InternalError"));

		BatchSendResult result = this.template.sendBatch(requests("a"));

		assertThat(this.calls).hasSize(3);
		assertThat(result.failed()).singleElement()
				.satisfies(entry -> assertThat(entry.failure().errorCode()).isEqualTo("InternalError"));
	}

	@Test
	void limitsTheRetriesOfABackOffThatNeverStops() {
		this.template.setRetryBackOff(new FixedBackOff(1, FixedBackOff.UNLIMITED_ATTEMPTS));
		this.errors.put("a", errors("Throttling", 1000));

		assertThat(this.template.sendBatch(requests("a")).hasFailures()).isTrue();
		assertThat(this.calls).hasSize(EventBridgeTemplate.MAX_RETRIES + 1);
	}

	@Test
	void retriesASingleEvent() {
		this.template.setRetryBackOff(new FixedBackOff(1, 1));
		this.errors.put("a", errors("Throttling", 1));
		this.errors.put("b", errors("Throttling", 2));

		assertThat(this.template.send(requests("a").get(0)).eventId()).isEqualTo("id-a");
		assertThatExceptionOfType(EventBridgeSendException.class)
				.isThrownBy(() -> this.template.send(requests("b").get(0)))
				.satisfies(ex -> assertThat(ex.getErrorCode()).isEqualTo("Throttling"));
	}

	@Test
	void retriesBeforeSendingTheNextCall() {
		this.template.setRetryBackOff(new FixedBackOff(1, 1));
		this.errors.put("type-3", errors("Throttling", 1));
		String[] detailTypes = IntStream.range(0, 101).mapToObj(i -> "type-" + i).toArray(String[]::new);

		BatchSendResult result = this.template.sendBatch(requests(detailTypes));

		assertThat(this.calls).hasSize(3);
		assertThat(this.calls.get(1)).containsExactly("type-3");
		assertThat(this.calls.get(2)).containsExactly("type-100");
		assertThat(result.successful()).hasSize(101);
	}

	@Test
	void doesNotRetryACallThatFailsAsAWhole() {
		this.template.setRetryBackOff(new FixedBackOff(1, 5));
		when(this.client.putEvents(any(PutEventsRequest.class))).thenAnswer(invocation -> {
			this.calls.add(List.of());
			return CompletableFuture.failedFuture(ResourceNotFoundException.builder().message("no bus").build());
		});

		assertThatExceptionOfType(SendBatchOperationFailedException.class)
				.isThrownBy(() -> this.template.sendBatch(requests("a")))
				.withCauseInstanceOf(ResourceNotFoundException.class);
		assertThat(this.calls).hasSize(1);
	}

	@Test
	void aBatchFailsWhenARetryFailsAsAWhole() {
		this.template.setRetryBackOff(new FixedBackOff(1, 2));
		when(this.client.putEvents(any(PutEventsRequest.class)))
				.thenReturn(CompletableFuture.completedFuture(PutEventsResponse.builder()
						.entries(PutEventsResultEntry.builder().eventId("id-a").successCode(SuccessCode.PUBLISHED)
								.build(), PutEventsResultEntry.builder().errorCode("Throttling").build())
						.build()))
				.thenReturn(
						CompletableFuture.failedFuture(ResourceNotFoundException.builder().message("no bus").build()));

		List<SendRequest> requests = requests("a", "b");

		assertThatExceptionOfType(SendBatchOperationFailedException.class)
				.isThrownBy(() -> this.template.sendBatch(requests))
				.withCauseInstanceOf(ResourceNotFoundException.class).satisfies(ex -> {
					assertThat(ex.getAccepted()).containsExactly(requests.get(0));
					assertThat(ex.getFailed()).containsExactly(requests.get(1));
				});
		verify(this.client, times(2)).putEvents(any(PutEventsRequest.class));
	}

	@Test
	void aSingleEventKeepsItsErrorWhenARetryFailsAsAWhole() {
		this.template.setRetryBackOff(new FixedBackOff(1, 2));
		when(this.client.putEvents(any(PutEventsRequest.class)))
				.thenReturn(CompletableFuture.completedFuture(PutEventsResponse.builder()
						.entries(PutEventsResultEntry.builder().errorCode("Throttling").build()).build()))
				.thenReturn(
						CompletableFuture.failedFuture(ResourceNotFoundException.builder().message("no bus").build()));

		assertThatExceptionOfType(EventBridgeSendException.class)
				.isThrownBy(() -> this.template.send(requests("a").get(0)))
				.satisfies(ex -> assertThat(ex.getErrorCode()).isEqualTo("Throttling"));
		verify(this.client, times(3)).putEvents(any(PutEventsRequest.class));
	}

	private PutEventsResultEntry answer(PutEventsRequestEntry entry) {
		List<String> remaining = this.errors.getOrDefault(entry.detailType(), List.of());
		if (remaining.isEmpty()) {
			return PutEventsResultEntry.builder().eventId("id-" + entry.detailType()).successCode(SuccessCode.PUBLISHED)
					.build();
		}
		this.errors.put(entry.detailType(), remaining.subList(1, remaining.size()));
		return PutEventsResultEntry.builder().errorCode(remaining.get(0)).errorMessage("failed").build();
	}

	private static List<String> errors(String errorCode, int count) {
		return IntStream.range(0, count).mapToObj(i -> errorCode).toList();
	}

	private static List<SendRequest> requests(String... detailTypes) {
		return List.of(detailTypes).stream().map(detailType -> SendRequest.builder().eventBus("orders")
				.source("com.example").detailType(detailType).detail("{}").build()).toList();
	}

}
