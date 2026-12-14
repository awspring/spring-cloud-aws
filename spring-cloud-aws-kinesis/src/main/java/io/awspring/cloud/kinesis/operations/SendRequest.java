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
package io.awspring.cloud.kinesis.operations;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.messaging.Message;
import org.springframework.util.Assert;

/**
 * A record to send to Kinesis. The content is either a plain payload or a Spring {@link Message}, optionally combined
 * with custom headers.
 * <p>
 * When a {@link Builder#message(Message) message} is set, its headers are passed to the converter. A
 * {@link Builder#payload(Object) payload} set as well replaces the payload of the message and keeps its headers. Custom
 * {@link Builder#header(String, Object) headers} override message headers of the same name. Custom headers are only
 * visible on the wire when the converter embeds headers (see {@code EmbeddedHeadersKinesisMessageConverter}).
 * <p>
 * Instances are immutable: the custom headers are copied at build time.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
public final class SendRequest {

	private final String streamName;

	private final String partitionKey;

	private final Object payload;

	@Nullable
	private final Message<?> message;

	private final Map<String, Object> headers;

	@Nullable
	private final String explicitHashKey;

	@Nullable
	private final String sequenceNumberForOrdering;

	private SendRequest(Builder builder) {
		Assert.hasText(builder.streamName, "streamName must not be empty");
		Assert.hasText(builder.partitionKey, "partitionKey must not be empty");
		Assert.isTrue(builder.payload != null || builder.message != null, "payload or message must be set");
		this.streamName = builder.streamName;
		this.partitionKey = builder.partitionKey;
		this.message = builder.message;
		this.payload = builder.payload != null ? builder.payload : builder.message.getPayload();
		this.headers = Collections.unmodifiableMap(new LinkedHashMap<>(builder.headers));
		this.explicitHashKey = builder.explicitHashKey;
		this.sequenceNumberForOrdering = builder.sequenceNumberForOrdering;
	}

	/**
	 * Create a new {@link Builder}.
	 * @return a new builder.
	 */
	public static Builder builder() {
		return new Builder();
	}

	/**
	 * The name of the stream the record is sent to.
	 * @return the stream name.
	 */
	public String streamName() {
		return this.streamName;
	}

	/**
	 * The partition key Kinesis hashes to pick the shard, unless an {@link #explicitHashKey() explicit hash key} is
	 * set.
	 * @return the partition key.
	 */
	public String partitionKey() {
		return this.partitionKey;
	}

	/**
	 * The payload to serialize: the payload set on the builder, otherwise the payload of {@link #message()}.
	 * @return the payload.
	 */
	public Object payload() {
		return this.payload;
	}

	/**
	 * The message to send, if the request was built from one.
	 * @return the message, or {@code null} for a payload request.
	 */
	@Nullable
	public Message<?> message() {
		return this.message;
	}

	/**
	 * The custom headers, not including the headers of {@link #message()}.
	 * @return an immutable map of custom headers.
	 */
	public Map<String, Object> headers() {
		return this.headers;
	}

	/**
	 * The hash key that overrides the partition key hash when Kinesis picks the shard.
	 * @return the explicit hash key, or {@code null} to use the partition key hash.
	 */
	@Nullable
	public String explicitHashKey() {
		return this.explicitHashKey;
	}

	/**
	 * The sequence number of a previous record from the same partition key, used to keep strict ordering for
	 * single-record sends. Ignored by batch sends, because {@code PutRecords} does not support it.
	 * @return the sequence number for ordering, or {@code null} if not set.
	 */
	@Nullable
	public String sequenceNumberForOrdering() {
		return this.sequenceNumberForOrdering;
	}

	/**
	 * Builder for {@link SendRequest}. The stream name, the partition key, and either a payload or a message are
	 * required.
	 */
	public static final class Builder {

		@Nullable
		private String streamName;

		@Nullable
		private String partitionKey;

		@Nullable
		private Object payload;

		@Nullable
		private Message<?> message;

		private final Map<String, Object> headers = new LinkedHashMap<>();

		@Nullable
		private String explicitHashKey;

		@Nullable
		private String sequenceNumberForOrdering;

		private Builder() {
		}

		/**
		 * Set the name of the stream to send the record to. Required.
		 * @param streamName the stream name.
		 * @return this builder.
		 */
		public Builder streamName(String streamName) {
			this.streamName = streamName;
			return this;
		}

		/**
		 * Set the partition key that determines the shard. Required.
		 * @param partitionKey the partition key.
		 * @return this builder.
		 */
		public Builder partitionKey(String partitionKey) {
			this.partitionKey = partitionKey;
			return this;
		}

		/**
		 * Set the payload to send. When a {@link #message(Message) message} is also set, this payload replaces the
		 * message payload and the message headers are kept.
		 * @param payload the payload.
		 * @return this builder.
		 */
		public Builder payload(Object payload) {
			this.payload = payload;
			return this;
		}

		/**
		 * Set the message to send, keeping its headers.
		 * @param message the message.
		 * @return this builder.
		 */
		public Builder message(Message<?> message) {
			this.message = message;
			return this;
		}

		/**
		 * Add a custom header, overriding a message header of the same name.
		 * @param name the header name.
		 * @param value the header value.
		 * @return this builder.
		 */
		public Builder header(String name, Object value) {
			Assert.hasText(name, "header name must not be empty");
			Assert.notNull(value, "header value must not be null");
			this.headers.put(name, value);
			return this;
		}

		/**
		 * Add custom headers, overriding message headers of the same name.
		 * @param headers the headers.
		 * @return this builder.
		 */
		public Builder headers(Map<String, ?> headers) {
			Assert.notNull(headers, "headers must not be null");
			headers.forEach(this::header);
			return this;
		}

		/**
		 * Set a hash key that overrides the partition key hash when Kinesis picks the shard.
		 * @param explicitHashKey the explicit hash key, or {@code null} to use the partition key hash.
		 * @return this builder.
		 */
		public Builder explicitHashKey(@Nullable String explicitHashKey) {
			this.explicitHashKey = explicitHashKey;
			return this;
		}

		/**
		 * Set the sequence number of a previous record from the same partition key to keep strict ordering. Only
		 * applies to single-record sends; batch sends ignore it.
		 * @param sequenceNumberForOrdering the sequence number, or {@code null} for no ordering guarantee.
		 * @return this builder.
		 */
		public Builder sequenceNumberForOrdering(@Nullable String sequenceNumberForOrdering) {
			this.sequenceNumberForOrdering = sequenceNumberForOrdering;
			return this;
		}

		/**
		 * Build the request.
		 * @return the request.
		 * @throws IllegalArgumentException if the stream name or partition key is empty, or neither a payload nor a
		 *     message is set.
		 */
		public SendRequest build() {
			return new SendRequest(this);
		}

	}

}
