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

import io.awspring.cloud.eventbridgev2.operations.BatchSendResult.Entry;
import io.awspring.cloud.eventbridgev2.operations.BatchSendResult.Failure;
import io.awspring.cloud.eventbridgev2.support.resolver.DefaultEventBusArnResolver;
import io.awspring.cloud.eventbridgev2.support.resolver.EventBusArnResolver;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.jspecify.annotations.Nullable;
import org.springframework.util.Assert;
import software.amazon.awssdk.services.eventbridgev2.EventBridgeV2AsyncClient;
import software.amazon.awssdk.services.eventbridgev2.model.PutEventsRequest;
import software.amazon.awssdk.services.eventbridgev2.model.PutEventsRequestEntry;
import software.amazon.awssdk.services.eventbridgev2.model.PutEventsResultEntry;
import software.amazon.awssdk.services.eventbridgev2.model.PutEventsSystemMetadata;
import software.amazon.awssdk.services.eventbridgev2.model.SuccessCode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Default {@link EventBridgeOperations} implementation, sending events through an {@link EventBridgeV2AsyncClient}.
 * <p>
 * Synchronous methods delegate to their asynchronous counterparts and unwrap the {@link CompletionException} so callers
 * see the original exception. A batch is split into {@code PutEvents} calls of at most 100 events and 1,000,000 bytes
 * each, a little below the limit of 1 MiB; the calls are made one after another and their results merged in request
 * order.
 * <p>
 * An event that does not fit in a request by itself is not sent. It fails with
 * {@link EventBridgeSendException#EVENT_TOO_LARGE}, without affecting the other events of a batch.
 *
 * @author Khaja Mohammed
 * @since 4.3.0
 */
public class EventBridgeTemplate implements EventBridgeOperations {

	/**
	 * Maximum number of events a single {@code PutEvents} call accepts.
	 */
	private static final int MAX_EVENTS_PER_REQUEST = 100;

	/**
	 * Maximum total size of the events in a single {@code PutEvents} call. EventBridge accepts 1,048,576 bytes. The
	 * difference leaves room for the envelope it builds around each event.
	 */
	static final int MAX_REQUEST_SIZE_BYTES = 1_000_000;

	private final EventBridgeV2AsyncClient eventBridgeClient;

	private final EventBusArnResolver eventBusArnResolver;

	private final JsonMapper jsonMapper;

	private @Nullable String defaultEventBus;

	private @Nullable String defaultSource;

	/**
	 * Create a template that creates missing event buses.
	 * @param eventBridgeClient the client to send events with.
	 * @param jsonMapper the mapper used to serialize the detail of an event.
	 */
	public EventBridgeTemplate(EventBridgeV2AsyncClient eventBridgeClient, JsonMapper jsonMapper) {
		this(eventBridgeClient, new DefaultEventBusArnResolver(eventBridgeClient), jsonMapper);
	}

	/**
	 * Create a template.
	 * @param eventBridgeClient the client to send events with.
	 * @param eventBusArnResolver the resolver used to find the ARN of an event bus.
	 * @param jsonMapper the mapper used to serialize the detail of an event.
	 */
	public EventBridgeTemplate(EventBridgeV2AsyncClient eventBridgeClient, EventBusArnResolver eventBusArnResolver,
			JsonMapper jsonMapper) {
		Assert.notNull(eventBridgeClient, "eventBridgeClient must not be null");
		Assert.notNull(eventBusArnResolver, "eventBusArnResolver must not be null");
		Assert.notNull(jsonMapper, "jsonMapper must not be null");
		this.eventBridgeClient = eventBridgeClient;
		this.eventBusArnResolver = eventBusArnResolver;
		this.jsonMapper = jsonMapper;
	}

	/**
	 * Set the event bus of requests that do not name one.
	 * @param defaultEventBus the name or the ARN of the event bus, or {@code null} for no default.
	 */
	public void setDefaultEventBus(@Nullable String defaultEventBus) {
		this.defaultEventBus = defaultEventBus;
	}

	/**
	 * Set the source of requests that do not have one.
	 * @param defaultSource the source, or {@code null} for no default.
	 */
	public void setDefaultSource(@Nullable String defaultSource) {
		this.defaultSource = defaultSource;
	}

	/**
	 * {@inheritDoc}
	 * <p>
	 * Blocks on {@link #sendAsync(SendRequest)} and rethrows a failure as the original exception instead of a
	 * {@link CompletionException}.
	 */
	@Override
	public SendResult send(SendRequest request) {
		return join(sendAsync(request));
	}

	/**
	 * {@inheritDoc}
	 * <p>
	 * The detail is serialized on the calling thread, so a serialization failure is thrown by this method rather than
	 * returned as a failed future.
	 */
	@Override
	public CompletableFuture<SendResult> sendAsync(SendRequest request) {
		Assert.notNull(request, "request must not be null");
		String eventBus = eventBusOf(request);
		return sendEvents(eventBus, List.of(toEvent(0, request))).thenApply(outcomes -> {
			EventOutcome outcome = outcomes.get(0);
			if (outcome.failure() != null) {
				throw new EventBridgeSendException(outcome.failure().errorCode(), outcome.failure().errorMessage());
			}
			return outcome.requiredResult();
		});
	}

	/**
	 * {@inheritDoc}
	 * <p>
	 * Blocks on {@link #sendBatchAsync(List)} and rethrows a failure of a whole {@code PutEvents} call as the original
	 * exception instead of a {@link CompletionException}. Events that are not accepted individually do not throw; they
	 * are reported in {@link BatchSendResult#failed()}.
	 */
	@Override
	public BatchSendResult sendBatch(List<SendRequest> requests) {
		return join(sendBatchAsync(requests));
	}

	/**
	 * {@inheritDoc}
	 * <p>
	 * All details are serialized on the calling thread before the first call, so a serialization failure is thrown by
	 * this method and nothing is sent. The calls are made one after another, so events of an event group are sent in
	 * request order. If a {@code PutEvents} call fails as a whole, the future completes exceptionally, the remaining
	 * events are not sent, and events of earlier calls may already have been accepted.
	 */
	@Override
	public CompletableFuture<BatchSendResult> sendBatchAsync(List<SendRequest> requests) {
		Assert.notEmpty(requests, "requests must not be empty");
		Assert.noNullElements(requests, "requests must not contain null elements");
		List<SendRequest> snapshot = List.copyOf(requests);
		String eventBus = eventBusOf(snapshot.get(0));
		for (SendRequest request : snapshot) {
			Assert.isTrue(eventBus.equals(eventBusOf(request)),
					() -> "every request must target the same event bus " + eventBus);
		}
		List<Event> events = new ArrayList<>(snapshot.size());
		for (int i = 0; i < snapshot.size(); i++) {
			events.add(toEvent(i, snapshot.get(i)));
		}
		return sendEvents(eventBus, events).thenApply(EventBridgeTemplate::toBatchSendResult);
	}

	private String eventBusOf(SendRequest request) {
		String eventBus = request.eventBus() != null ? request.eventBus() : this.defaultEventBus;
		Assert.hasText(eventBus, "eventBus must be set on the request or as the default event bus of the template");
		return eventBus;
	}

	private Event toEvent(int index, SendRequest request) {
		String source = request.source() != null ? request.source() : this.defaultSource;
		Assert.hasText(source, "source must be set on the request or as the default source of the template");
		String detail = request.detail() instanceof String json ? json
				: this.jsonMapper.writeValueAsString(request.detail());
		PutEventsRequestEntry.Builder entry = PutEventsRequestEntry.builder().source(source)
				.detailType(request.detailType()).detail(detail);
		if (request.eventGroupId() != null || request.deduplicationId() != null) {
			entry.systemMetadata(PutEventsSystemMetadata.builder().eventGroupId(request.eventGroupId())
					.deduplicationId(request.deduplicationId()).build());
		}
		int size = sizeOf(source) + sizeOf(request.detailType()) + sizeOf(detail) + sizeOf(request.eventGroupId())
				+ sizeOf(request.deduplicationId());
		return new Event(index, request, entry.build(), size);
	}

	private static int sizeOf(@Nullable String value) {
		return value != null ? value.getBytes(StandardCharsets.UTF_8).length : 0;
	}

	/**
	 * Sends the events that fit in a request and returns the outcome of all events in the given order.
	 */
	private CompletableFuture<List<EventOutcome>> sendEvents(String eventBus, List<Event> events) {
		EventOutcome[] outcomes = new EventOutcome[events.size()];
		List<Event> sendable = new ArrayList<>(events.size());
		for (Event event : events) {
			if (event.sizeBytes() > MAX_REQUEST_SIZE_BYTES) {
				outcomes[event.index()] = EventOutcome.tooLarge(event);
			}
			else {
				sendable.add(event);
			}
		}
		if (sendable.isEmpty()) {
			return CompletableFuture.completedFuture(List.of(outcomes));
		}
		return this.eventBusArnResolver.resolveEventBusArn(eventBus)
				.thenCompose(arn -> sendChunksSequentially(arn, splitIntoChunks(sendable))).thenApply(sent -> {
					sent.forEach(outcome -> outcomes[outcome.event().index()] = outcome);
					return List.of(outcomes);
				});
	}

	private static List<List<Event>> splitIntoChunks(List<Event> events) {
		List<List<Event>> chunks = new ArrayList<>();
		List<Event> current = new ArrayList<>();
		int currentSize = 0;
		for (Event event : events) {
			if (current.size() >= MAX_EVENTS_PER_REQUEST || currentSize + event.sizeBytes() > MAX_REQUEST_SIZE_BYTES) {
				chunks.add(current);
				current = new ArrayList<>();
				currentSize = 0;
			}
			current.add(event);
			currentSize += event.sizeBytes();
		}
		chunks.add(current);
		return chunks;
	}

	/**
	 * Sends the chunks one after another, starting the next chunk only once the previous one has been answered, so that
	 * the events of an event group keep their request order.
	 */
	private CompletableFuture<List<EventOutcome>> sendChunksSequentially(String eventBusArn, List<List<Event>> chunks) {
		CompletableFuture<List<EventOutcome>> future = CompletableFuture.completedFuture(new ArrayList<>());
		for (List<Event> chunk : chunks) {
			future = future.thenCompose(all -> putEvents(eventBusArn, chunk).thenApply(outcomes -> {
				all.addAll(outcomes);
				return all;
			}));
		}
		return future;
	}

	/**
	 * Sends the events in a single {@code PutEvents} call and pairs each result entry with its event.
	 */
	private CompletableFuture<List<EventOutcome>> putEvents(String eventBusArn, List<Event> events) {
		PutEventsRequest request = PutEventsRequest.builder().eventBusArn(eventBusArn)
				.entries(events.stream().map(Event::entry).toList()).build();
		return this.eventBridgeClient.putEvents(request).thenApply(response -> {
			List<PutEventsResultEntry> results = response.entries();
			Assert.state(results.size() == events.size(),
					() -> "EventBridge returned " + results.size() + " results for " + events.size() + " events");
			List<EventOutcome> outcomes = new ArrayList<>(events.size());
			for (int i = 0; i < events.size(); i++) {
				outcomes.add(EventOutcome.of(events.get(i), results.get(i)));
			}
			return outcomes;
		});
	}

	private static BatchSendResult toBatchSendResult(List<EventOutcome> outcomes) {
		return new BatchSendResult(outcomes.stream().map(outcome -> new Entry(outcome.event().index(),
				outcome.event().request(), outcome.result(), outcome.failure())).toList());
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

	/**
	 * One event: its position in the batch, the original request, the serialized entry and its size.
	 */
	private record Event(int index, SendRequest request, PutEventsRequestEntry entry, int sizeBytes) {
	}

	/**
	 * The outcome of one event, holding either its result or its failure.
	 */
	private record EventOutcome(Event event, @Nullable SendResult result, @Nullable Failure failure) {

		static EventOutcome of(Event event, PutEventsResultEntry entry) {
			if (entry.errorCode() != null) {
				return new EventOutcome(event, null, new Failure(entry.errorCode(), entry.errorMessage()));
			}
			return new EventOutcome(event, new SendResult(entry.eventId(), entry.sequenceNumber(),
					entry.successCode() == SuccessCode.DEDUPLICATED), null);
		}

		static EventOutcome tooLarge(Event event) {
			return new EventOutcome(event, null, new Failure(EventBridgeSendException.EVENT_TOO_LARGE,
					"The event has " + event.sizeBytes() + " bytes, but a request can carry at most "
							+ MAX_REQUEST_SIZE_BYTES + " bytes"));
		}

		SendResult requiredResult() {
			Assert.state(this.result != null, "The event has no result");
			return this.result;
		}

	}

}
