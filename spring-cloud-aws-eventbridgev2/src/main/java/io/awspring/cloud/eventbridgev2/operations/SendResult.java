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
 * Result of an event that EventBridge accepted. It does not tell whether the event was delivered to a subscriber.
 *
 * @param eventId the id EventBridge assigned to the event.
 * @param sequenceNumber the position of the event within its event group, if EventBridge returned one.
 * @param deduplicated whether EventBridge recognized the event as a repeated one and did not store it again.
 * @author Khaja Mohammed
 * @since 4.3.0
 */
public record SendResult(@Nullable String eventId, @Nullable String sequenceNumber, boolean deduplicated) {
}
