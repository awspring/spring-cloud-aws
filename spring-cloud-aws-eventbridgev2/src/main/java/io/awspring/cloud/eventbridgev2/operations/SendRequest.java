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
import org.springframework.util.Assert;

/**
 * An event to send to an event bus.
 * <p>
 * The event bus and the source are optional when the {@link EventBridgeTemplate} has a default for them. Instances are
 * immutable.
 *
 * @author Khaja Mohammed
 * @since 4.3.0
 */
public final class SendRequest {

	private final @Nullable String eventBus;

	private final @Nullable String source;

	private final String detailType;

	private final Object detail;

	private final @Nullable String eventGroupId;

	private final @Nullable String deduplicationId;

	private SendRequest(Builder builder) {
		Assert.hasText(builder.detailType, "detailType must not be empty");
		Assert.notNull(builder.detail, "detail must not be null");
		this.eventBus = builder.eventBus;
		this.source = builder.source;
		this.detailType = builder.detailType;
		this.detail = builder.detail;
		this.eventGroupId = builder.eventGroupId;
		this.deduplicationId = builder.deduplicationId;
	}

	/**
	 * Create a new {@link Builder}.
	 * @return a new builder.
	 */
	public static Builder builder() {
		return new Builder();
	}

	/**
	 * The name or the ARN of the event bus the event is sent to.
	 * @return the event bus, or {@code null} to use the default event bus of the template.
	 */
	public @Nullable String eventBus() {
		return this.eventBus;
	}

	/**
	 * The source of the event.
	 * @return the source, or {@code null} to use the default source of the template.
	 */
	public @Nullable String source() {
		return this.source;
	}

	/**
	 * The type of the event within its source.
	 * @return the detail type.
	 */
	public String detailType() {
		return this.detailType;
	}

	/**
	 * The content of the event.
	 * @return the detail.
	 */
	public Object detail() {
		return this.detail;
	}

	/**
	 * The event group within which a FIFO subscriber receives events in the order they were sent.
	 * @return the event group id, or {@code null} for an event without ordering.
	 */
	public @Nullable String eventGroupId() {
		return this.eventGroupId;
	}

	/**
	 * The id by which EventBridge recognizes a repeated event.
	 * @return the deduplication id, or {@code null} for an event that is not deduplicated.
	 */
	public @Nullable String deduplicationId() {
		return this.deduplicationId;
	}

	/**
	 * Builder for {@link SendRequest}. The detail type and the detail are required.
	 */
	public static final class Builder {

		private @Nullable String eventBus;

		private @Nullable String source;

		private @Nullable String detailType;

		private @Nullable Object detail;

		private @Nullable String eventGroupId;

		private @Nullable String deduplicationId;

		private Builder() {
		}

		/**
		 * Set the event bus to send the event to.
		 * @param eventBus the name or the ARN of the event bus, or {@code null} to use the default event bus of the
		 *     template.
		 * @return this builder.
		 */
		public Builder eventBus(@Nullable String eventBus) {
			this.eventBus = eventBus;
			return this;
		}

		/**
		 * Set the source of the event, such as {@code com.example.orders}. Sources starting with {@code aws.} are
		 * reserved for AWS.
		 * @param source the source, or {@code null} to use the default source of the template.
		 * @return this builder.
		 */
		public Builder source(@Nullable String source) {
			this.source = source;
			return this;
		}

		/**
		 * Set the type of the event within its source, such as {@code OrderPlaced}. Required.
		 * @param detailType the detail type.
		 * @return this builder.
		 */
		public Builder detailType(String detailType) {
			this.detailType = detailType;
			return this;
		}

		/**
		 * Set the content of the event. Required. It is serialized to JSON and must result in a JSON object. A
		 * {@link String} is expected to be JSON already and sent as it is.
		 * @param detail the detail.
		 * @return this builder.
		 */
		public Builder detail(Object detail) {
			this.detail = detail;
			return this;
		}

		/**
		 * Set the event group within which a FIFO subscriber receives events in the order they were sent.
		 * @param eventGroupId the event group id, or {@code null} for an event without ordering.
		 * @return this builder.
		 */
		public Builder eventGroupId(@Nullable String eventGroupId) {
			this.eventGroupId = eventGroupId;
			return this;
		}

		/**
		 * Set the id by which EventBridge recognizes a repeated event. An event with the same id in the same event
		 * group is stored only once within five minutes.
		 * @param deduplicationId the deduplication id, or {@code null} for an event that is not deduplicated.
		 * @return this builder.
		 */
		public Builder deduplicationId(@Nullable String deduplicationId) {
			this.deduplicationId = deduplicationId;
			return this;
		}

		/**
		 * Build the request.
		 * @return the request.
		 * @throws IllegalArgumentException if the detail type is empty or the detail is not set.
		 */
		public SendRequest build() {
			return new SendRequest(this);
		}

	}

}
