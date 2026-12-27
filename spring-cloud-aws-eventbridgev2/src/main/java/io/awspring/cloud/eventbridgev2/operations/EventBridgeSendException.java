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

import org.jspecify.annotations.Nullable;

/**
 * Thrown when a single event was not accepted.
 *
 * @author Khaja Mohammed
 * @since 4.3.0
 */
public class EventBridgeSendException extends RuntimeException {

	/**
	 * Error code of an event that was not sent, because it does not fit in a request.
	 */
	public static final String EVENT_TOO_LARGE = "EventTooLarge";

	private final String errorCode;

	/**
	 * Create an exception.
	 * @param errorCode the error code of EventBridge, or {@link #EVENT_TOO_LARGE}.
	 * @param errorMessage the error message, if there is one.
	 */
	public EventBridgeSendException(String errorCode, @Nullable String errorMessage) {
		super("Event was not accepted: " + errorCode + (errorMessage != null ? " - " + errorMessage : ""));
		this.errorCode = errorCode;
	}

	/**
	 * The error code of EventBridge, or {@link #EVENT_TOO_LARGE}.
	 * @return the error code.
	 */
	public String getErrorCode() {
		return this.errorCode;
	}

}
