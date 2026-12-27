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
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Outcome of a batch send, carrying one {@link Entry} for each request in request order. {@link #successful()} and
 * {@link #failed()} are views derived from the entries, both in request order.
 *
 * @param entries the outcome of each request, in request order.
 * @author Khaja Mohammed
 * @since 4.3.0
 */
public record BatchSendResult(List<Entry> entries) {

	public BatchSendResult {
		entries = List.copyOf(entries);
	}

	/**
	 * The results of the accepted events in request order.
	 * @return the successful results.
	 */
	public List<SendResult> successful() {
		return this.entries.stream().map(Entry::result).filter(Objects::nonNull).toList();
	}

	/**
	 * The entries of the events that were not accepted, in request order.
	 * @return the failed entries.
	 */
	public List<Entry> failed() {
		return this.entries.stream().filter(entry -> !entry.isSuccessful()).toList();
	}

	/**
	 * Whether at least one event was not accepted.
	 * @return {@code true} if there are failed entries.
	 */
	public boolean hasFailures() {
		return this.entries.stream().anyMatch(entry -> !entry.isSuccessful());
	}

	/**
	 * The outcome of one request, holding either its {@link SendResult} or its {@link Failure}.
	 *
	 * @param index the position of the request in the batch, starting at {@code 0}.
	 * @param request the original request.
	 * @param result the result when the event was accepted, otherwise {@code null}.
	 * @param failure the failure when the event was not accepted, otherwise {@code null}.
	 */
	public record Entry(int index, SendRequest request, @Nullable SendResult result, @Nullable Failure failure) {

		/**
		 * Whether the event was accepted.
		 * @return {@code true} if the event was accepted.
		 */
		public boolean isSuccessful() {
			return this.failure == null;
		}

	}

	/**
	 * Why an event was not accepted.
	 *
	 * @param errorCode the error code of EventBridge, or {@link EventBridgeSendException#EVENT_TOO_LARGE}.
	 * @param errorMessage the error message, if there is one.
	 */
	public record Failure(String errorCode, @Nullable String errorMessage) {
	}

}
