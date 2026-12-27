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

/**
 * Thrown when an event bus name cannot be resolved to the ARN of an event bus that accepts events.
 *
 * @author Khaja Mohammed
 * @since 4.3.0
 */
public class EventBusResolvingException extends RuntimeException {

	/**
	 * Create an exception.
	 * @param message the reason the event bus could not be resolved.
	 */
	public EventBusResolvingException(String message) {
		super(message);
	}

}
