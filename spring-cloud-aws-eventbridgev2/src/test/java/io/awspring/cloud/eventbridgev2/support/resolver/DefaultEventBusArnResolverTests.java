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
package io.awspring.cloud.eventbridgev2.support.resolver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.eventbridgev2.EventBridgeV2AsyncClient;
import software.amazon.awssdk.services.eventbridgev2.model.AccessDeniedException;
import software.amazon.awssdk.services.eventbridgev2.model.BusState;
import software.amazon.awssdk.services.eventbridgev2.model.CreateEventBusRequest;
import software.amazon.awssdk.services.eventbridgev2.model.CreateEventBusResponse;
import software.amazon.awssdk.services.eventbridgev2.model.DescribeEventBusRequest;
import software.amazon.awssdk.services.eventbridgev2.model.DescribeEventBusResponse;
import software.amazon.awssdk.services.eventbridgev2.model.EventBusSummary;
import software.amazon.awssdk.services.eventbridgev2.model.ListEventBusesRequest;
import software.amazon.awssdk.services.eventbridgev2.model.ListEventBusesResponse;
import software.amazon.awssdk.services.eventbridgev2.model.ResourceAlreadyExistsException;

/**
 * Tests for {@link DefaultEventBusArnResolver}.
 *
 * @author Khaja Mohammed
 */
class DefaultEventBusArnResolverTests {

	private static final String ARN = "arn:aws:events:eu-west-1:111122223333:event-busv2/orders/abcdefghijklmnopqrstuvwxy";

	private static final String SHARED_ARN = "arn:aws:events:eu-west-1:444455556666:event-busv2/orders/zzzzzzzzzzzzzzzzzzzzzzzzz";

	private final EventBridgeV2AsyncClient client = mock(EventBridgeV2AsyncClient.class);

	private final DefaultEventBusArnResolver resolver = resolver(EventBusNotFoundStrategy.CREATE);

	@Test
	void returnsAnArnAsItIs() {
		assertThat(this.resolver.resolveEventBusArn(ARN)).isCompletedWithValue(ARN);
		verifyNoInteractions(this.client);
	}

	@Test
	void rejectsAnEmptyEventBus() {
		assertThatIllegalArgumentException().isThrownBy(() -> this.resolver.resolveEventBusArn(" "));
	}

	@Test
	void findsAnEventBusByItsExactName() {
		listReturns(page(null, owned("orders-archive", ARN + "-archive", BusState.ACTIVE),
				owned("orders", ARN, BusState.ACTIVE)));

		assertThat(resolve()).isEqualTo(ARN);

		ArgumentCaptor<ListEventBusesRequest> request = ArgumentCaptor.forClass(ListEventBusesRequest.class);
		verify(this.client).listEventBuses(request.capture());
		assertThat(request.getValue().namePrefix()).isEqualTo("orders");
		verify(this.client, never()).createEventBus(any(CreateEventBusRequest.class));
	}

	@Test
	void findsAnEventBusOnALaterPage() {
		listReturns(page("page-2", owned("orders-archive", ARN + "-archive", BusState.ACTIVE)),
				page(null, owned("orders", ARN, BusState.ACTIVE)));

		assertThat(resolve()).isEqualTo(ARN);

		ArgumentCaptor<ListEventBusesRequest> requests = ArgumentCaptor.forClass(ListEventBusesRequest.class);
		verify(this.client, times(2)).listEventBuses(requests.capture());
		assertThat(requests.getAllValues()).extracting(ListEventBusesRequest::nextToken).containsExactly(null,
				"page-2");
	}

	@Test
	void prefersTheOwnEventBusOverASharedOneOnAnEarlierPage() {
		listReturns(page("page-2", shared()), page(null, owned("orders", ARN, BusState.ACTIVE)));

		assertThat(resolve()).isEqualTo(ARN);
	}

	@ParameterizedTest
	@EnumSource(EventBusNotFoundStrategy.class)
	void failsWhenOnlyASharedEventBusHasTheName(EventBusNotFoundStrategy strategy) {
		listReturns(page(null, shared()));

		assertThat(resolver(strategy).resolveEventBusArn("orders")).failsWithin(Duration.ofSeconds(5))
				.withThrowableThat().havingCause().isInstanceOf(EventBusResolvingException.class)
				.withMessageContaining("444455556666").withMessageContaining(SHARED_ARN);
		verify(this.client, never()).createEventBus(any(CreateEventBusRequest.class));
	}

	@Test
	void failsWhenTheEventBusDoesNotExistAndTheStrategyIsFail() {
		listReturns(page(null));

		assertThat(resolver(EventBusNotFoundStrategy.FAIL).resolveEventBusArn("orders"))
				.failsWithin(Duration.ofSeconds(5)).withThrowableThat().havingCause()
				.isInstanceOf(EventBusResolvingException.class).withMessageContaining("does not exist");
		verify(this.client, never()).createEventBus(any(CreateEventBusRequest.class));
	}

	@Test
	void createsAMissingEventBusAndWaitsUntilItIsActive() {
		listReturns(page(null));
		createReturns(BusState.CREATING);
		describeReturns(BusState.CREATING, BusState.ACTIVE);

		assertThat(resolve()).isEqualTo(ARN);

		ArgumentCaptor<CreateEventBusRequest> request = ArgumentCaptor.forClass(CreateEventBusRequest.class);
		verify(this.client).createEventBus(request.capture());
		assertThat(request.getValue()).isEqualTo(CreateEventBusRequest.builder().name("orders").build());
		verify(this.client, times(2)).describeEventBus(any(DescribeEventBusRequest.class));
	}

	@Test
	void failsWhenTheCreationFails() {
		listReturns(page(null));
		createReturns(BusState.CREATING);
		when(this.client.describeEventBus(any(DescribeEventBusRequest.class)))
				.thenReturn(CompletableFuture.completedFuture(DescribeEventBusResponse.builder()
						.state(BusState.CREATE_FAILED).stateReason("the key is disabled").build()));

		assertThat(this.resolver.resolveEventBusArn("orders")).failsWithin(Duration.ofSeconds(5)).withThrowableThat()
				.havingCause().isInstanceOf(EventBusResolvingException.class).withMessageContaining("CREATE_FAILED")
				.withMessageContaining("the key is disabled");
	}

	@Test
	void givesUpWhenTheEventBusDoesNotBecomeActive() {
		listReturns(page(null, owned("orders", ARN, BusState.CREATING)));
		describeReturns(BusState.CREATING);

		assertThat(this.resolver.resolveEventBusArn("orders")).failsWithin(Duration.ofSeconds(20)).withThrowableThat()
				.havingCause().isInstanceOf(EventBusResolvingException.class)
				.withMessageContaining("did not become active in time");
	}

	@Test
	void waitsForAnExistingEventBusThatIsStillBeingCreated() {
		listReturns(page(null, owned("orders", ARN, BusState.CREATING)));
		describeReturns(BusState.ACTIVE);

		assertThat(resolve()).isEqualTo(ARN);
		verify(this.client, never()).createEventBus(any(CreateEventBusRequest.class));
	}

	@ParameterizedTest
	@EnumSource(value = BusState.class, names = { "ACTIVE", "UPDATING", "UPDATE_FAILED" })
	void usesAnEventBusInAStateThatAcceptsEvents(BusState state) {
		listReturns(page(null, owned("orders", ARN, state)));

		assertThat(resolve()).isEqualTo(ARN);
		verify(this.client, never()).describeEventBus(any(DescribeEventBusRequest.class));
	}

	@ParameterizedTest
	@EnumSource(value = BusState.class, names = { "CREATE_FAILED", "DELETING", "DELETE_FAILED" })
	void failsForAnEventBusInAStateThatAcceptsNoEvents(BusState state) {
		listReturns(page(null, owned("orders", ARN, state)));

		assertThat(this.resolver.resolveEventBusArn("orders")).failsWithin(Duration.ofSeconds(5)).withThrowableThat()
				.havingCause().isInstanceOf(EventBusResolvingException.class).withMessageContaining(state.toString());
	}

	@Test
	void usesTheEventBusAnotherInstanceCreatedFirst() {
		listReturns(page(null), page(null), page(null, owned("orders", ARN, BusState.CREATING)));
		createFailsWith(ResourceAlreadyExistsException.builder().message("exists").build());
		describeReturns(BusState.ACTIVE);

		assertThat(resolve()).isEqualTo(ARN);
		verify(this.client).createEventBus(any(CreateEventBusRequest.class));
		verify(this.client, times(3)).listEventBuses(any(ListEventBusesRequest.class));
	}

	@Test
	void failsWhenTheEventBusAnotherInstanceCreatedIsNeverListed() {
		listReturns(page(null));
		createFailsWith(ResourceAlreadyExistsException.builder().message("exists").build());

		assertThat(this.resolver.resolveEventBusArn("orders")).failsWithin(Duration.ofSeconds(5)).withThrowableThat()
				.havingCause().isInstanceOf(EventBusResolvingException.class).withMessageContaining("already exists");
	}

	@Test
	void passesOnTheErrorOfAFailedCreation() {
		listReturns(page(null));
		createFailsWith(AccessDeniedException.builder().message("events:CreateEventBus").build());

		assertThat(this.resolver.resolveEventBusArn("orders")).failsWithin(Duration.ofSeconds(5)).withThrowableThat()
				.havingCause().isInstanceOf(AccessDeniedException.class);
	}

	@Test
	void resolvesEachNameOnce() {
		listReturns(page(null, owned("orders", ARN, BusState.ACTIVE)));

		assertThat(resolve()).isEqualTo(ARN);
		assertThat(resolve()).isEqualTo(ARN);
		verify(this.client).listEventBuses(any(ListEventBusesRequest.class));
	}

	@Test
	void sharesOneLookupBetweenCallersAtTheSameTime() {
		CompletableFuture<ListEventBusesResponse> listing = new CompletableFuture<>();
		when(this.client.listEventBuses(any(ListEventBusesRequest.class))).thenReturn(listing);
		createReturns(BusState.ACTIVE);

		CompletableFuture<String> first = this.resolver.resolveEventBusArn("orders");
		CompletableFuture<String> second = this.resolver.resolveEventBusArn("orders");
		assertThat(first).isNotDone();
		assertThat(second).isNotDone();
		listing.complete(page(null));

		assertThat(first).succeedsWithin(Duration.ofSeconds(5)).isEqualTo(ARN);
		assertThat(second).succeedsWithin(Duration.ofSeconds(5)).isEqualTo(ARN);
		verify(this.client).listEventBuses(any(ListEventBusesRequest.class));
		verify(this.client).createEventBus(any(CreateEventBusRequest.class));
	}

	@Test
	void aCancelledCallerDoesNotAffectTheOthers() {
		CompletableFuture<ListEventBusesResponse> listing = new CompletableFuture<>();
		when(this.client.listEventBuses(any(ListEventBusesRequest.class))).thenReturn(listing);

		CompletableFuture<String> first = this.resolver.resolveEventBusArn("orders");
		CompletableFuture<String> second = this.resolver.resolveEventBusArn("orders");
		first.cancel(true);
		listing.complete(page(null, owned("orders", ARN, BusState.ACTIVE)));

		assertThat(second).succeedsWithin(Duration.ofSeconds(5)).isEqualTo(ARN);
	}

	@Test
	void doesNotRememberAFailedLookup() {
		when(this.client.listEventBuses(any(ListEventBusesRequest.class)))
				.thenReturn(CompletableFuture
						.failedFuture(new CompletionException(AccessDeniedException.builder().message("no").build())))
				.thenReturn(CompletableFuture
						.completedFuture(page(null, owned("orders", ARN, BusState.ACTIVE))));

		assertThat(this.resolver.resolveEventBusArn("orders")).failsWithin(Duration.ofSeconds(5)).withThrowableThat()
				.havingCause().isInstanceOf(AccessDeniedException.class);
		assertThat(resolve()).isEqualTo(ARN);
	}

	@Test
	void doesNotRememberALookupThatFailedOnTheCallingThread() {
		when(this.client.listEventBuses(any(ListEventBusesRequest.class))).thenThrow(new IllegalStateException("closed"))
				.thenReturn(CompletableFuture
						.completedFuture(page(null, owned("orders", ARN, BusState.ACTIVE))));

		assertThat(this.resolver.resolveEventBusArn("orders")).failsWithin(Duration.ofSeconds(5)).withThrowableThat()
				.havingCause().isInstanceOf(IllegalStateException.class);
		assertThat(resolve()).isEqualTo(ARN);
	}

	private String resolve() {
		CompletableFuture<String> arn = this.resolver.resolveEventBusArn("orders");
		assertThat(arn).succeedsWithin(Duration.ofSeconds(5));
		return arn.join();
	}

	private DefaultEventBusArnResolver resolver(EventBusNotFoundStrategy strategy) {
		return new DefaultEventBusArnResolver(this.client, strategy, Duration.ofMillis(1));
	}

	private void listReturns(ListEventBusesResponse first, ListEventBusesResponse... others) {
		var stubbing = when(this.client.listEventBuses(any(ListEventBusesRequest.class)))
				.thenReturn(CompletableFuture.completedFuture(first));
		for (ListEventBusesResponse other : others) {
			stubbing = stubbing.thenReturn(CompletableFuture.completedFuture(other));
		}
	}

	private void createReturns(BusState state) {
		when(this.client.createEventBus(any(CreateEventBusRequest.class))).thenReturn(CompletableFuture.completedFuture(
				CreateEventBusResponse.builder().name("orders").eventBusArn(ARN).state(state).build()));
	}

	private void createFailsWith(Exception ex) {
		when(this.client.createEventBus(any(CreateEventBusRequest.class)))
				.thenReturn(CompletableFuture.failedFuture(ex));
	}

	private void describeReturns(BusState first, BusState... others) {
		var stubbing = when(this.client.describeEventBus(any(DescribeEventBusRequest.class)))
				.thenReturn(CompletableFuture.completedFuture(DescribeEventBusResponse.builder().state(first).build()));
		for (BusState other : others) {
			stubbing = stubbing.thenReturn(
					CompletableFuture.completedFuture(DescribeEventBusResponse.builder().state(other).build()));
		}
	}

	private static ListEventBusesResponse page(String nextToken, EventBusSummary... eventBuses) {
		return ListEventBusesResponse.builder().eventBuses(eventBuses).nextToken(nextToken).build();
	}

	private static EventBusSummary owned(String name, String arn, BusState state) {
		return EventBusSummary.builder().name(name).eventBusArn(arn).eventBusAccountId("111122223333").state(state)
				.build();
	}

	private static EventBusSummary shared() {
		return EventBusSummary.builder().name("orders").eventBusArn(SHARED_ARN).eventBusAccountId("444455556666")
				.build();
	}

}
