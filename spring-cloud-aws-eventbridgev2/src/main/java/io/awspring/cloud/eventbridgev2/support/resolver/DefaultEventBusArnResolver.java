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

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.Assert;
import software.amazon.awssdk.services.eventbridgev2.EventBridgeV2AsyncClient;
import software.amazon.awssdk.services.eventbridgev2.model.BusState;
import software.amazon.awssdk.services.eventbridgev2.model.CreateEventBusRequest;
import software.amazon.awssdk.services.eventbridgev2.model.DescribeEventBusRequest;
import software.amazon.awssdk.services.eventbridgev2.model.EventBusSummary;
import software.amazon.awssdk.services.eventbridgev2.model.ListEventBusesRequest;
import software.amazon.awssdk.services.eventbridgev2.model.ResourceAlreadyExistsException;

/**
 * Default {@link EventBusArnResolver}. An ARN is returned as it is. A name is looked up among the event buses the
 * account owns and, depending on the {@link EventBusNotFoundStrategy}, created when it does not exist.
 * <p>
 * Each name is resolved once: callers asking for the same name at the same time share one lookup, and its result is
 * remembered. A failed lookup is not remembered, so the next call tries again. No thread is blocked while waiting for
 * AWS or for a new event bus to become active.
 *
 * @author Khaja Mohammed
 * @since 4.3.0
 */
public class DefaultEventBusArnResolver implements EventBusArnResolver {

	private static final Logger logger = LoggerFactory.getLogger(DefaultEventBusArnResolver.class);

	private static final String ARN_PREFIX = "arn:";

	private static final int MAX_BUSES_PER_PAGE = 100;

	/**
	 * How often the state of an event bus is checked, the same interval as the waiter of the AWS SDK.
	 */
	private static final Duration DEFAULT_POLL_INTERVAL = Duration.ofSeconds(2);

	/**
	 * How many times the state of an event bus is checked before giving up, the same as the waiter of the AWS SDK.
	 */
	private static final int MAX_STATE_CHECKS = 60;

	/**
	 * How many times an event bus that another instance has just created is looked up before giving up.
	 */
	private static final int MAX_LOOKUPS_AFTER_CONFLICT = 5;

	private final EventBridgeV2AsyncClient eventBridgeClient;

	private final EventBusNotFoundStrategy eventBusNotFoundStrategy;

	private final Duration pollInterval;

	private final Map<String, CompletableFuture<String>> eventBusArns = new ConcurrentHashMap<>();

	/**
	 * Create a resolver that creates missing event buses.
	 * @param eventBridgeClient the client to look up and create event buses with.
	 */
	public DefaultEventBusArnResolver(EventBridgeV2AsyncClient eventBridgeClient) {
		this(eventBridgeClient, EventBusNotFoundStrategy.CREATE);
	}

	/**
	 * Create a resolver.
	 * @param eventBridgeClient the client to look up and create event buses with.
	 * @param eventBusNotFoundStrategy what to do when an event bus does not exist.
	 */
	public DefaultEventBusArnResolver(EventBridgeV2AsyncClient eventBridgeClient,
			EventBusNotFoundStrategy eventBusNotFoundStrategy) {
		this(eventBridgeClient, eventBusNotFoundStrategy, DEFAULT_POLL_INTERVAL);
	}

	DefaultEventBusArnResolver(EventBridgeV2AsyncClient eventBridgeClient,
			EventBusNotFoundStrategy eventBusNotFoundStrategy, Duration pollInterval) {
		Assert.notNull(eventBridgeClient, "eventBridgeClient must not be null");
		Assert.notNull(eventBusNotFoundStrategy, "eventBusNotFoundStrategy must not be null");
		Assert.notNull(pollInterval, "pollInterval must not be null");
		this.eventBridgeClient = eventBridgeClient;
		this.eventBusNotFoundStrategy = eventBusNotFoundStrategy;
		this.pollInterval = pollInterval;
	}

	@Override
	public CompletableFuture<String> resolveEventBusArn(String eventBus) {
		Assert.hasText(eventBus, "eventBus must not be empty");
		if (eventBus.startsWith(ARN_PREFIX)) {
			return CompletableFuture.completedFuture(eventBus);
		}
		CompletableFuture<String> pending = new CompletableFuture<>();
		CompletableFuture<String> known = this.eventBusArns.putIfAbsent(eventBus, pending);
		if (known != null) {
			return known.copy();
		}
		startResolving(eventBus).whenComplete((arn, ex) -> {
			if (ex != null) {
				this.eventBusArns.remove(eventBus, pending);
				pending.completeExceptionally(unwrap(ex));
			}
			else {
				pending.complete(arn);
			}
		});
		// a copy, so that a caller cancelling its future does not affect the others
		return pending.copy();
	}

	private CompletableFuture<String> startResolving(String name) {
		try {
			return find(name).thenCompose(lookup -> resolve(name, lookup));
		}
		catch (RuntimeException ex) {
			return CompletableFuture.failedFuture(ex);
		}
	}

	private CompletableFuture<String> resolve(String name, Lookup lookup) {
		if (lookup.owned() != null) {
			return awaitReady(name, lookup.owned());
		}
		if (lookup.shared() != null) {
			return CompletableFuture.failedFuture(onlyShared(name, lookup.shared()));
		}
		if (this.eventBusNotFoundStrategy == EventBusNotFoundStrategy.FAIL) {
			return CompletableFuture.failedFuture(new EventBusResolvingException(
					"Event bus '" + name + "' does not exist in this account and Region"));
		}
		return create(name);
	}

	private CompletableFuture<Lookup> find(String name) {
		return find(name, null, null);
	}

	/**
	 * Goes through the pages of event buses whose name starts with the given name, until it finds the one the account
	 * owns. A bus of another account is only remembered, as the own one may follow.
	 */
	private CompletableFuture<Lookup> find(String name, @Nullable String nextToken, @Nullable EventBusSummary shared) {
		ListEventBusesRequest request = ListEventBusesRequest.builder().namePrefix(name).maxResults(MAX_BUSES_PER_PAGE)
				.nextToken(nextToken).build();
		return this.eventBridgeClient.listEventBuses(request).thenCompose(response -> {
			EventBusSummary sharedSoFar = shared;
			for (EventBusSummary eventBus : response.eventBuses()) {
				if (name.equals(eventBus.name())) {
					if (isOwned(eventBus)) {
						return CompletableFuture.completedFuture(new Lookup(eventBus, sharedSoFar));
					}
					sharedSoFar = eventBus;
				}
			}
			if (response.nextToken() != null) {
				return find(name, response.nextToken(), sharedSoFar);
			}
			return CompletableFuture.completedFuture(new Lookup(null, sharedSoFar));
		});
	}

	/**
	 * AWS lists an event bus shared by another account without its state, and an own one with it.
	 */
	private static boolean isOwned(EventBusSummary eventBus) {
		return eventBus.stateAsString() != null;
	}

	private CompletableFuture<String> create(String name) {
		return this.eventBridgeClient.createEventBus(CreateEventBusRequest.builder().name(name).build())
				.handle((response, ex) -> {
					if (ex == null) {
						logger.info(
								"Created event bus '{}' ({}) because it did not exist. It has no subscribers, "
										+ "so events sent to it reach no one until a subscriber is added.",
								name, response.eventBusArn());
						return awaitReady(name, response.eventBusArn(), response.state(), response.stateReason(),
								MAX_STATE_CHECKS);
					}
					if (unwrap(ex) instanceof ResourceAlreadyExistsException) {
						logger.debug("Event bus '{}' was created by someone else in the meantime", name);
						return findCreatedElsewhere(name, MAX_LOOKUPS_AFTER_CONFLICT);
					}
					return CompletableFuture.<String> failedFuture(unwrap(ex));
				}).thenCompose(Function.identity());
	}

	/**
	 * Looks up an event bus that is known to exist, trying again when it is not listed yet.
	 */
	private CompletableFuture<String> findCreatedElsewhere(String name, int lookupsLeft) {
		return find(name).thenCompose(lookup -> {
			if (lookup.owned() != null) {
				return awaitReady(name, lookup.owned());
			}
			if (lookupsLeft <= 1) {
				return CompletableFuture.failedFuture(new EventBusResolvingException(
						"Event bus '" + name + "' already exists, but AWS does not list it"));
			}
			return afterPollInterval(() -> findCreatedElsewhere(name, lookupsLeft - 1));
		});
	}

	private CompletableFuture<String> awaitReady(String name, EventBusSummary eventBus) {
		return awaitReady(name, eventBus.eventBusArn(), eventBus.state(), eventBus.stateReason(), MAX_STATE_CHECKS);
	}

	/**
	 * Completes once the event bus accepts events. An event bus being updated, or whose update failed, keeps accepting
	 * them.
	 */
	private CompletableFuture<String> awaitReady(String name, String arn, @Nullable BusState state,
			@Nullable String stateReason, int checksLeft) {
		if (state == BusState.ACTIVE || state == BusState.UPDATING || state == BusState.UPDATE_FAILED) {
			return CompletableFuture.completedFuture(arn);
		}
		if (state == BusState.CREATE_FAILED || state == BusState.DELETING || state == BusState.DELETE_FAILED) {
			return CompletableFuture.failedFuture(new EventBusResolvingException("Event bus '" + name + "' (" + arn
					+ ") does not accept events, its state is " + state + reason(stateReason)));
		}
		if (checksLeft <= 0) {
			return CompletableFuture.failedFuture(new EventBusResolvingException("Event bus '" + name + "' (" + arn
					+ ") did not become active in time, its state is " + state + reason(stateReason)));
		}
		DescribeEventBusRequest request = DescribeEventBusRequest.builder().eventBusArn(arn).build();
		return afterPollInterval(() -> this.eventBridgeClient.describeEventBus(request).thenCompose(
				response -> awaitReady(name, arn, response.state(), response.stateReason(), checksLeft - 1)));
	}

	private <T> CompletableFuture<T> afterPollInterval(Supplier<CompletableFuture<T>> action) {
		Executor delayed = CompletableFuture.delayedExecutor(this.pollInterval.toMillis(), TimeUnit.MILLISECONDS);
		return CompletableFuture.supplyAsync(action, delayed).thenCompose(Function.identity());
	}

	private static String reason(@Nullable String stateReason) {
		return stateReason != null ? ": " + stateReason : "";
	}

	private static EventBusResolvingException onlyShared(String name, EventBusSummary shared) {
		return new EventBusResolvingException("Event bus '" + name
				+ "' is not owned by this account, but shared by account " + shared.eventBusAccountId()
				+ ". To send events to it, use its ARN instead of its name: " + shared.eventBusArn());
	}

	private static Throwable unwrap(Throwable ex) {
		return ex instanceof CompletionException && ex.getCause() != null ? ex.getCause() : ex;
	}

	/**
	 * The event buses with exactly the name looked up.
	 */
	private record Lookup(@Nullable EventBusSummary owned, @Nullable EventBusSummary shared) {
	}

}
