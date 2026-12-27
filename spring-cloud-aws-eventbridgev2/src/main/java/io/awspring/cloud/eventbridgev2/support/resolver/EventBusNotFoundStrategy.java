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
 * What to do when the account owns no event bus with the given name.
 *
 * @author Khaja Mohammed
 * @since 4.3.0
 */
public enum EventBusNotFoundStrategy {

	/**
	 * Create the event bus with the AWS defaults and wait until it accepts events. A new event bus has no subscribers,
	 * so events sent to it reach no one until a subscriber is added.
	 */
	CREATE,

	/**
	 * Fail with an {@link EventBusResolvingException}.
	 */
	FAIL

}
