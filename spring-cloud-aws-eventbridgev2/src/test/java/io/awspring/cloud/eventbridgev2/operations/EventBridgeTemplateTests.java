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
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.awspring.cloud.eventbridgev2.operations.BatchSendResult.Entry;
import io.awspring.cloud.eventbridgev2.support.resolver.EventBusArnResolver;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.Function;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.eventbridgev2.EventBridgeV2AsyncClient;
import software.amazon.awssdk.services.eventbridgev2.model.PutEventsRequest;
import software.amazon.awssdk.services.eventbridgev2.model.PutEventsRequestEntry;
import software.amazon.awssdk.services.eventbridgev2.model.PutEventsResponse;
import software.amazon.awssdk.services.eventbridgev2.model.PutEventsResultEntry;
import software.amazon.awssdk.services.eventbridgev2.model.ResourceNotFoundException;
import software.amazon.awssdk.services.eventbridgev2.model.SuccessCode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

/**
 * Tests for {@link EventBridgeTemplate}.
 *
 * @author Khaja Mohammed
 */
class EventBridgeTemplateTests {

	private static final String ARN = "arn:aws:events:eu-west-1:111122223333:event-busv2/orders/abcdefghijklmnopqrstuvwxy";

	private final EventBridgeV2AsyncClient client = mock(EventBridgeV2AsyncClient.class);

	private final EventBusArnResolver resolver = mock(EventBusArnResolver.class);

	private final EventBridgeTemplate template = new EventBridgeTemplate(this.client, this.resolver, new JsonMapper());

	private final List<PutEventsRequest> sent = new ArrayList<>();

	@BeforeEach
	void setUp() {
		when(this.resolver.resolveEventBusArn("orders")).thenReturn(CompletableFuture.completedFuture(ARN));
	}

	@Test
	void sendsAnEvent() {
		answer(entry -> PutEventsResultEntry.builder().eventId("id-1").sequenceNumber("7")
				.successCode(SuccessCode.PUBLISHED).build());

		SendResult result = this.template
				.send(SendRequest.builder().eventBus("orders").source("com.example.orders").detailType("OrderPlaced")
						.detail(new Order("42")).eventGroupId("customer-1").deduplicationId("order-42").build());

		assertThat(result).isEqualTo(new SendResult("id-1", "7", false));
		assertThat(this.sent).singleElement().satisfies(request -> {
			assertThat(request.eventBusArn()).isEqualTo(ARN);
			assertThat(request.entries()).singleElement().satisfies(entry -> {
				assertThat(entry.source()).isEqualTo("com.example.orders");
				assertThat(entry.detailType()).isEqualTo("OrderPlaced");
				assertThat(entry.detail()).isEqualTo("{\"orderId\":\"42\"}");
				assertThat(entry.systemMetadata().eventGroupId()).isEqualTo("customer-1");
				assertThat(entry.systemMetadata().deduplicationId()).isEqualTo("order-42");
			});
		});
	}

	@Test
	void usesTheDefaultEventBusAndSource() {
		publishAll();
		this.template.setDefaultEventBus("orders");
		this.template.setDefaultSource("com.example.default");

		this.template.send(SendRequest.builder().detailType("OrderPlaced").detail(new Order("42")).build());

		assertThat(this.sent).singleElement().satisfies(request -> {
			assertThat(request.eventBusArn()).isEqualTo(ARN);
			assertThat(request.entries()).singleElement().satisfies(entry -> {
				assertThat(entry.source()).isEqualTo("com.example.default");
				assertThat(entry.systemMetadata()).isNull();
			});
		});
	}

	@Test
	void theRequestWinsOverTheDefaults() {
		publishAll();
		this.template.setDefaultEventBus("other");
		this.template.setDefaultSource("com.example.default");

		this.template.send(request("a"));

		assertThat(this.sent).singleElement().satisfies(request -> {
			assertThat(request.eventBusArn()).isEqualTo(ARN);
			assertThat(request.entries()).extracting(PutEventsRequestEntry::source).containsExactly("com.example");
		});
	}

	@Test
	void requiresAnEventBusAndASource() {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> this.template
						.sendAsync(SendRequest.builder().source("com.example").detailType("T").detail("{}").build()))
				.withMessageContaining("eventBus");
		assertThatIllegalArgumentException()
				.isThrownBy(() -> this.template
						.sendAsync(SendRequest.builder().eventBus("orders").detailType("T").detail("{}").build()))
				.withMessageContaining("source");
	}

	@Test
	void requiresADetailTypeAndADetail() {
		assertThatIllegalArgumentException().isThrownBy(() -> SendRequest.builder().detail("{}").build())
				.withMessageContaining("detailType");
		assertThatIllegalArgumentException().isThrownBy(() -> SendRequest.builder().detailType("T").build())
				.withMessageContaining("detail");
	}

	@Test
	void usesTheGivenJsonMapper() {
		publishAll();
		JsonMapper jsonMapper = JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
				.build();

		new EventBridgeTemplate(this.client, this.resolver, jsonMapper).send(SendRequest.builder().eventBus("orders")
				.source("com.example").detailType("T").detail(new Order("42")).build());

		assertThat(this.sent.get(0).entries().get(0).detail()).isEqualTo("{\"order_id\":\"42\"}");
	}

	@Test
	void sendsAStringDetailAsItIs() {
		publishAll();

		this.template.send(SendRequest.builder().eventBus("orders").source("com.example").detailType("T")
				.detail("{\"a\": 1}").build());

		assertThat(this.sent.get(0).entries().get(0).detail()).isEqualTo("{\"a\": 1}");
	}

	@Test
	void aDeduplicatedEventIsASuccess() {
		answer(entry -> PutEventsResultEntry.builder().eventId("id-1").successCode(SuccessCode.DEDUPLICATED).build());

		assertThat(this.template.send(request("a"))).isEqualTo(new SendResult("id-1", null, true));
		assertThat(this.template.sendBatch(List.of(request("a"))).hasFailures()).isFalse();
	}

	@Test
	void sendThrowsWhenTheEventIsNotAccepted() {
		answer(entry -> PutEventsResultEntry.builder().errorCode("MalformedDetail").errorMessage("not an object")
				.build());

		assertThatExceptionOfType(EventBridgeSendException.class).isThrownBy(() -> this.template.send(request("a")))
				.withMessageContaining("not an object")
				.satisfies(ex -> assertThat(ex.getErrorCode()).isEqualTo("MalformedDetail"));
	}

	@Test
	void sendThrowsTheOriginalAwsException() {
		when(this.client.putEvents(any(PutEventsRequest.class))).thenReturn(
				CompletableFuture.failedFuture(ResourceNotFoundException.builder().message("no bus").build()));

		assertThatExceptionOfType(ResourceNotFoundException.class).isThrownBy(() -> this.template.send(request("a")));
	}

	@Test
	void aFailedCallOfABatchReportsAcceptedAndFailedEvents() {
		SdkClientException connectionLost = SdkClientException.create("connection lost");
		failCall(2, connectionLost);
		List<SendRequest> requests = requests(300);

		assertThatExceptionOfType(SendBatchOperationFailedException.class)
				.isThrownBy(() -> this.template.sendBatch(requests))
				.withMessageContaining("100 events were accepted, 200 events were not confirmed").satisfies(ex -> {
					assertThat(ex.getCause()).isSameAs(connectionLost);
					assertThat(ex.getAccepted()).containsExactlyElementsOf(requests.subList(0, 100));
					assertThat(ex.getFailed()).containsExactlyElementsOf(requests.subList(100, 300));
				});
		assertThat(this.sent).hasSize(2);
	}

	@Test
	void theFailedEventsCanBeSentAgain() {
		failCall(2, SdkClientException.create("connection lost"));

		SendBatchOperationFailedException exception = catchThrowableOfType(SendBatchOperationFailedException.class,
				() -> this.template.sendBatch(requests(300)));
		BatchSendResult result = this.template.sendBatch(exception.getFailed());

		assertThat(result.hasFailures()).isFalse();
		assertThat(result.successful()).extracting(SendResult::eventId)
				.containsExactlyElementsOf(IntStream.range(100, 300).mapToObj(i -> "id-" + i).toList());
	}

	@Test
	void sendBatchAsyncFailsWithTheSameException() {
		SdkClientException connectionLost = SdkClientException.create("connection lost");
		failCall(1, connectionLost);
		List<SendRequest> requests = requests(150);

		assertThat(this.template.sendBatchAsync(requests)).failsWithin(Duration.ofSeconds(5))
				.withThrowableOfType(ExecutionException.class).havingCause()
				.isInstanceOfSatisfying(SendBatchOperationFailedException.class, ex -> {
					assertThat(ex.getCause()).isSameAs(connectionLost);
					assertThat(ex.getAccepted()).isEmpty();
					assertThat(ex.getFailed()).containsExactlyElementsOf(requests);
				});
	}

	@Test
	void refusedAndTooLargeEventsAreFailedWhenACallFails() {
		failCall(2, SdkClientException.create("connection lost"));
		List<SendRequest> requests = new ArrayList<>(requests(150));
		requests.set(3, request("refused"));
		requests.set(5, request("large", EventBridgeTemplate.MAX_REQUEST_SIZE_BYTES + 1));

		assertThatExceptionOfType(SendBatchOperationFailedException.class)
				.isThrownBy(() -> this.template.sendBatch(requests)).satisfies(ex -> {
					// the first call carries the events 0 to 100 without the one that is too large
					assertThat(ex.getAccepted()).hasSize(99).doesNotContain(requests.get(3), requests.get(5));
					assertThat(ex.getFailed()).hasSize(51).startsWith(requests.get(3), requests.get(5),
							requests.get(101));
				});
	}

	@Test
	void aFailedEventBusLookupIsThrownAsItIs() {
		IllegalStateException failure = new IllegalStateException("no bus");
		when(this.resolver.resolveEventBusArn("orders")).thenReturn(CompletableFuture.failedFuture(failure));

		assertThatThrownBy(() -> this.template.sendBatch(requests(2))).isSameAs(failure);
	}

	@Test
	void sendAsyncDoesNotWaitForTheEventBus() {
		publishAll();
		CompletableFuture<String> arn = new CompletableFuture<>();
		when(this.resolver.resolveEventBusArn("orders")).thenReturn(arn);

		CompletableFuture<SendResult> result = this.template.sendAsync(request("a"));

		assertThat(result).isNotDone();
		verifyNoInteractions(this.client);
		arn.complete(ARN);
		assertThat(result).succeedsWithin(Duration.ofSeconds(5));
	}

	@Test
	void splitsABatchByTheNumberOfEvents() {
		publishAll();

		BatchSendResult result = this.template.sendBatch(requests(250));

		assertThat(this.sent).extracting(request -> request.entries().size()).containsExactly(100, 100, 50);
		assertThat(result.entries()).extracting(Entry::index)
				.containsExactlyElementsOf(IntStream.range(0, 250).boxed().toList());
		assertThat(result.successful()).extracting(SendResult::eventId)
				.containsExactlyElementsOf(IntStream.range(0, 250).mapToObj(i -> "id-" + i).toList());
	}

	@Test
	void splitsABatchBySize() {
		publishAll();

		this.template.sendBatch(List.of(request("a", 400_000), request("b", 400_000), request("c", 400_000)));

		assertThat(this.sent).extracting(request -> request.entries().size()).containsExactly(2, 1);
	}

	@Test
	void countsBytesInsteadOfCharacters() {
		publishAll();
		String twoBytesEach = "{\"id\":\"" + "é".repeat(300_000) + "\"}";

		this.template.sendBatch(List.of(json("a", twoBytesEach), json("b", twoBytesEach)));

		assertThat(this.sent).hasSize(2);
	}

	@Test
	void fillsARequestUpToTheLimit() {
		publishAll();

		this.template.sendBatch(List.of(request("a", EventBridgeTemplate.MAX_REQUEST_SIZE_BYTES / 2),
				request("b", EventBridgeTemplate.MAX_REQUEST_SIZE_BYTES / 2)));

		assertThat(this.sent).hasSize(1);
	}

	@Test
	void anEventThatIsTooLargeFailsAloneWithoutBeingSent() {
		publishAll();

		BatchSendResult result = this.template.sendBatch(
				List.of(request("a"), request("b", EventBridgeTemplate.MAX_REQUEST_SIZE_BYTES + 1), request("c")));

		assertThat(this.sent).singleElement().satisfies(request -> assertThat(request.entries())
				.extracting(PutEventsRequestEntry::detailType).containsExactly("a", "c"));
		assertThat(result.entries()).extracting(Entry::isSuccessful).containsExactly(true, false, true);
		assertThat(result.failed()).singleElement().satisfies(entry -> {
			assertThat(entry.index()).isEqualTo(1);
			assertThat(entry.request().detailType()).isEqualTo("b");
			assertThat(entry.failure().errorCode()).isEqualTo(EventBridgeSendException.EVENT_TOO_LARGE);
			assertThat(entry.failure().errorMessage()).contains("1000001").contains("1000000");
		});
	}

	@Test
	void onlyTooLargeEventsNeitherResolveTheEventBusNorCallAws() {
		SendRequest tooLarge = request("a", EventBridgeTemplate.MAX_REQUEST_SIZE_BYTES + 1);

		assertThat(this.template.sendBatch(List.of(tooLarge)).failed()).hasSize(1);
		assertThatExceptionOfType(EventBridgeSendException.class).isThrownBy(() -> this.template.send(tooLarge))
				.satisfies(ex -> assertThat(ex.getErrorCode()).isEqualTo(EventBridgeSendException.EVENT_TOO_LARGE));
		verifyNoInteractions(this.client, this.resolver);
	}

	@Test
	void reportsPartialFailuresInRequestOrder() {
		answer(entry -> entry.detailType().equals("type-1") || entry.detailType().equals("type-150")
				? PutEventsResultEntry.builder().errorCode("Throttling").errorMessage("slow down").build()
				: published(entry));

		BatchSendResult result = this.template.sendBatch(requests(200));

		assertThat(result.hasFailures()).isTrue();
		assertThat(result.entries()).hasSize(200);
		assertThat(result.successful()).hasSize(198);
		assertThat(result.failed()).extracting(Entry::index).containsExactly(1, 150);
		assertThat(result.failed()).extracting(entry -> entry.request().detailType()).containsExactly("type-1",
				"type-150");
		assertThat(result.failed().get(0).failure()).isEqualTo(new BatchSendResult.Failure("Throttling", "slow down"));
	}

	@Test
	void sendsTheNextCallOnlyAfterThePreviousOne() {
		CompletableFuture<PutEventsResponse> firstCall = new CompletableFuture<>();
		when(this.client.putEvents(any(PutEventsRequest.class))).thenReturn(firstCall);

		CompletableFuture<BatchSendResult> result = this.template.sendBatchAsync(requests(150));
		verify(this.client, times(1)).putEvents(any(PutEventsRequest.class));

		firstCall.completeExceptionally(ResourceNotFoundException.builder().message("no bus").build());
		assertThat(result).failsWithin(Duration.ofSeconds(5));
		verify(this.client, times(1)).putEvents(any(PutEventsRequest.class));
	}

	@Test
	void failsWhenTheNumberOfResultsDoesNotMatch() {
		when(this.client.putEvents(any(PutEventsRequest.class)))
				.thenReturn(CompletableFuture.completedFuture(PutEventsResponse.builder().build()));

		assertThatExceptionOfType(IllegalStateException.class).isThrownBy(() -> this.template.send(request("a")))
				.withMessageContaining("0 results for 1 events");
	}

	@Test
	void aBatchMustTargetOneEventBus() {
		assertThatIllegalArgumentException()
				.isThrownBy(
						() -> this.template
								.sendBatchAsync(
										List.of(request("a"),
												SendRequest.builder().eventBus("other").source("com.example")
														.detailType("b").detail("{}").build())))
				.withMessageContaining("same event bus");
		assertThatIllegalArgumentException().isThrownBy(() -> this.template.sendBatchAsync(List.of()));
		verify(this.client, never()).putEvents(any(PutEventsRequest.class));
	}

	private void publishAll() {
		answer(EventBridgeTemplateTests::published);
	}

	/**
	 * Fails the given call, counted from 1. The other calls publish their events, except those of type "refused".
	 */
	private void failCall(int number, Throwable failure) {
		when(this.client.putEvents(any(PutEventsRequest.class))).thenAnswer(invocation -> {
			PutEventsRequest request = invocation.getArgument(0);
			this.sent.add(request);
			if (this.sent.size() == number) {
				return CompletableFuture.failedFuture(failure);
			}
			return CompletableFuture.completedFuture(PutEventsResponse.builder().entries(request.entries().stream()
					.map(entry -> entry.detailType().equals("refused")
							? PutEventsResultEntry.builder().errorCode("MalformedDetail").build()
							: published(entry))
					.toList()).build());
		});
	}

	private void answer(Function<PutEventsRequestEntry, PutEventsResultEntry> answer) {
		when(this.client.putEvents(any(PutEventsRequest.class))).thenAnswer(invocation -> {
			PutEventsRequest request = invocation.getArgument(0);
			this.sent.add(request);
			return CompletableFuture.completedFuture(
					PutEventsResponse.builder().entries(request.entries().stream().map(answer).toList()).build());
		});
	}

	private static PutEventsResultEntry published(PutEventsRequestEntry entry) {
		return PutEventsResultEntry.builder().eventId(entry.detailType().replace("type-", "id-"))
				.successCode(SuccessCode.PUBLISHED).build();
	}

	private static List<SendRequest> requests(int count) {
		return IntStream.range(0, count).mapToObj(i -> request("type-" + i)).toList();
	}

	private static SendRequest request(String detailType) {
		return json(detailType, "{}");
	}

	/**
	 * A request counted with exactly the given number of bytes.
	 */
	private static SendRequest request(String detailType, int sizeBytes) {
		int overhead = "com.example".length() + detailType.length() + "{\"id\":\"\"}".length();
		return json(detailType, "{\"id\":\"" + "x".repeat(sizeBytes - overhead) + "\"}");
	}

	private static SendRequest json(String detailType, String detail) {
		return SendRequest.builder().eventBus("orders").source("com.example").detailType(detailType).detail(detail)
				.build();
	}

	record Order(String orderId) {
	}

}
