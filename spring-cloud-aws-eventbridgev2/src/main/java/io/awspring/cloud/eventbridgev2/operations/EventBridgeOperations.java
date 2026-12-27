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

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Operations for sending events to EventBridge V2 event buses.
 * <p>
 * Each method has a synchronous variant that blocks until EventBridge has answered and an {@code Async} variant
 * returning a {@link CompletableFuture}. A successful result means that EventBridge accepted the event, not that it was
 * delivered to a subscriber.
 *
 * @author Khaja Mohammed
 * @since 4.3.0
 */
public interface EventBridgeOperations {

	/**
	 * Sends an event.
	 * @param request the event to send.
	 * @return the result of the accepted event.
	 * @throws EventBridgeSendException if the event was not accepted.
	 */
	SendResult send(SendRequest request);

	/**
	 * Asynchronously sends an event.
	 * @param request the event to send.
	 * @return a future completing with the result of the accepted event, or exceptionally with an
	 * {@link EventBridgeSendException} if the event was not accepted.
	 */
	CompletableFuture<SendResult> sendAsync(SendRequest request);

	/**
	 * Sends any number of events to the same event bus, splitting them into as many {@code PutEvents} calls as needed.
	 * Individual events can fail while the others are accepted, so check the result.
	 * @param requests the events to send, which must all target the same event bus.
	 * @return the outcome of each event, in request order.
	 * @throws SendBatchOperationFailedException if a whole {@code PutEvents} call failed. It carries the accepted
	 *     events and the failed events, which are those that were not confirmed.
	 */
	BatchSendResult sendBatch(List<SendRequest> requests);

	/**
	 * Asynchronously sends any number of events to the same event bus, splitting them into as many {@code PutEvents}
	 * calls as needed.
	 * @param requests the events to send, which must all target the same event bus.
	 * @return a future completing with the outcome of each event, in request order, or exceptionally with a
	 * {@link SendBatchOperationFailedException} if a whole {@code PutEvents} call failed.
	 */
	CompletableFuture<BatchSendResult> sendBatchAsync(List<SendRequest> requests);

}
