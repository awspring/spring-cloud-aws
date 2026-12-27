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
import org.jspecify.annotations.Nullable;

/**
 * Thrown when a whole {@code PutEvents} call failed while sending a batch, for example because the connection was lost.
 * The cause is the original exception.
 * <p>
 * Every event of the batch is in exactly one of two lists: {@link #getAccepted()} or {@link #getFailed()}. An event
 * counts as failed when it was <em>not confirmed</em>. EventBridge may still have stored the events of a call that
 * timed out, so sending them again can store them twice. A {@link SendRequest#deduplicationId() deduplication id}
 * guards against that.
 *
 * @author Khaja Mohammed
 * @since 4.3.0
 */
public class SendBatchOperationFailedException extends RuntimeException {

	private final List<SendRequest> accepted;

	private final List<SendRequest> failed;

	/**
	 * Create an exception.
	 * @param accepted the events EventBridge accepted, in request order.
	 * @param failed the events that were not confirmed, in request order.
	 * @param cause the exception the {@code PutEvents} call failed with.
	 */
	public SendBatchOperationFailedException(List<SendRequest> accepted, List<SendRequest> failed,
			@Nullable Throwable cause) {
		super("A PutEvents call failed: " + accepted.size() + " events were accepted, " + failed.size()
				+ " events were not confirmed", cause);
		this.accepted = List.copyOf(accepted);
		this.failed = List.copyOf(failed);
	}

	/**
	 * The events EventBridge accepted before the call failed.
	 * @return the accepted events, in request order.
	 */
	public List<SendRequest> getAccepted() {
		return this.accepted;
	}

	/**
	 * The events that were not confirmed: those of the failed call, those that were never sent, those that EventBridge
	 * refused individually in an earlier call, and those that are too large for a request. The list can be passed to
	 * {@link EventBridgeOperations#sendBatch(List)} again. Events that are too large or were refused because of their
	 * content fail again when they are sent unchanged.
	 * @return the failed events, in request order.
	 */
	public List<SendRequest> getFailed() {
		return this.failed;
	}

}
