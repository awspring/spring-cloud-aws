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
package io.awspring.cloud.autoconfigure.eventbridgev2;

import io.awspring.cloud.autoconfigure.AwsClientProperties;
import io.awspring.cloud.eventbridgev2.support.resolver.EventBusNotFoundStrategy;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Properties related to the EventBridge V2 integration.
 *
 * @author Khaja Mohammed
 * @since 4.3.0
 */
@ConfigurationProperties(prefix = EventBridgeV2Properties.PREFIX)
public class EventBridgeV2Properties extends AwsClientProperties {

	/**
	 * The prefix used for EventBridge V2 configuration.
	 */
	public static final String PREFIX = "spring.cloud.aws.eventbridgev2";

	/**
	 * Name or ARN of the event bus that events are sent to when the request does not name one.
	 */
	private @Nullable String defaultEventBus;

	/**
	 * Source of the events that are sent without one.
	 */
	private @Nullable String defaultSource;

	/**
	 * What to do when an event bus does not exist: create it or fail.
	 */
	private EventBusNotFoundStrategy eventBusNotFoundStrategy = EventBusNotFoundStrategy.CREATE;

	/**
	 * Whether EventBridgeTemplate send operations are recorded as Micrometer observations.
	 */
	private boolean observationEnabled = false;

	public @Nullable String getDefaultEventBus() {
		return this.defaultEventBus;
	}

	public void setDefaultEventBus(@Nullable String defaultEventBus) {
		this.defaultEventBus = defaultEventBus;
	}

	public @Nullable String getDefaultSource() {
		return this.defaultSource;
	}

	public void setDefaultSource(@Nullable String defaultSource) {
		this.defaultSource = defaultSource;
	}

	public EventBusNotFoundStrategy getEventBusNotFoundStrategy() {
		return this.eventBusNotFoundStrategy;
	}

	public void setEventBusNotFoundStrategy(EventBusNotFoundStrategy eventBusNotFoundStrategy) {
		this.eventBusNotFoundStrategy = eventBusNotFoundStrategy;
	}

	public boolean isObservationEnabled() {
		return this.observationEnabled;
	}

	public void setObservationEnabled(boolean observationEnabled) {
		this.observationEnabled = observationEnabled;
	}

}
