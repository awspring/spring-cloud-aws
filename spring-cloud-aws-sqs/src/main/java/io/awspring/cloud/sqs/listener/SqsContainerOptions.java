/*
 * Copyright 2013-2022 the original author or authors.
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
package io.awspring.cloud.sqs.listener;

import io.awspring.cloud.sqs.support.observation.SqsListenerObservation;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.util.Assert;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

/**
 * Sqs specific implementation of {@link ContainerOptions}.
 *
 * @author Tomaz Fernandes
 * @author Jeongmin Kim
 * @since 3.0
 */
public class SqsContainerOptions extends AbstractContainerOptions<SqsContainerOptions, SqsContainerOptionsBuilder> {

	@Nullable
	private final Duration messageVisibility;

	@Nullable
	private final Duration messageVisibilityHeartbeatInterval;

	@Nullable
	private final Duration messageVisibilityHeartbeatTimeout;

	private final FifoBatchGroupingStrategy fifoBatchGroupingStrategy;

	private final Collection<QueueAttributeName> queueAttributeNames;

	private final Collection<String> messageAttributeNames;

	private final Collection<String> messageSystemAttributeNames;

	private final QueueNotFoundStrategy queueNotFoundStrategy;

	private final boolean convertMessageIdToUuid;

	/**
	 * Create a {@link ContainerOptions} instance from the builder.
	 * @param builder the builder.
	 */
	private SqsContainerOptions(BuilderImpl builder) {
		super(builder);
		this.queueAttributeNames = builder.queueAttributeNames;
		this.messageAttributeNames = builder.messageAttributeNames;
		this.messageSystemAttributeNames = builder.messageSystemAttributeNames;
		this.messageVisibility = builder.messageVisibility;
		this.messageVisibilityHeartbeatInterval = builder.messageVisibilityHeartbeatInterval;
		this.messageVisibilityHeartbeatTimeout = builder.messageVisibilityHeartbeatTimeout;
		this.queueNotFoundStrategy = builder.queueNotFoundStrategy;
		this.fifoBatchGroupingStrategy = builder.fifoBatchGroupingStrategy;
		this.convertMessageIdToUuid = builder.convertMessageIdToUuid;
	}

	/**
	 * Create a new builder instance.
	 * @return the new builder instance.
	 */
	public static SqsContainerOptionsBuilder builder() {
		return new BuilderImpl();
	}

	/**
	 * Get the {@link QueueAttributeName}s that will be retrieved from the queue and added as headers to the messages.
	 * @return the names.
	 */
	public Collection<QueueAttributeName> getQueueAttributeNames() {
		return this.queueAttributeNames;
	}

	/**
	 * Get the messageAttributeNames that will be retrieved and added as headers in messages. Default is ALL.
	 * @return the names.
	 */
	public Collection<String> getMessageAttributeNames() {
		return this.messageAttributeNames;
	}

	/**
	 * Get the {@link MessageSystemAttributeName}s that will be retrieved and added as headers in messages.
	 * @return the names.
	 */
	public Collection<String> getMessageSystemAttributeNames() {
		return this.messageSystemAttributeNames;
	}

	/**
	 * Get the message visibility for messages retrieved by the container.
	 * @return the visibility.
	 */
	@Nullable
	public Duration getMessageVisibility() {
		return this.messageVisibility;
	}

	/**
	 * Get the interval between visibility heartbeat requests sent while a message is being processed.
	 * @return the heartbeat interval.
	 */
	@Nullable
	public Duration getMessageVisibilityHeartbeatInterval() {
		return this.messageVisibilityHeartbeatInterval;
	}

	/**
	 * Get the visibility timeout to apply on each visibility heartbeat request.
	 * @return the heartbeat timeout.
	 */
	@Nullable
	public Duration getMessageVisibilityHeartbeatTimeout() {
		return this.messageVisibilityHeartbeatTimeout;
	}

	/**
	 * Get messages grouping strategy in FIFO queues when retrieved by the container in listener mode
	 * {@link ListenerMode#BATCH}.
	 * @return the fifo batch message grouping strategy.
	 */
	public FifoBatchGroupingStrategy getFifoBatchGroupingStrategy() {
		return this.fifoBatchGroupingStrategy;
	}

	/**
	 * Get the {@link QueueNotFoundStrategy} for the container.
	 * @return the strategy.
	 */
	public QueueNotFoundStrategy getQueueNotFoundStrategy() {
		return this.queueNotFoundStrategy;
	}

	/**
	 * Get whether to convert SQS message IDs to UUIDs.
	 * @return whether to convert message IDs to UUIDs.
	 */
	public boolean getConvertMessageIdToUuid() {
		return this.convertMessageIdToUuid;
	}

	@Override
	public SqsContainerOptionsBuilder toBuilder() {
		return new BuilderImpl(this);
	}

	protected static class BuilderImpl
			extends AbstractContainerOptions.Builder<SqsContainerOptionsBuilder, SqsContainerOptions>
			implements SqsContainerOptionsBuilder {

		private static final List<QueueAttributeName> DEFAULT_QUEUE_ATTRIBUTES_NAMES = Collections.emptyList();

		private static final List<String> DEFAULT_MESSAGE_ATTRIBUTES_NAMES = Collections
				.singletonList(QueueAttributeName.ALL.toString());

		private static final List<String> DEFAULT_MESSAGE_SYSTEM_ATTRIBUTES = Collections
				.singletonList(QueueAttributeName.ALL.toString());

		private static final QueueNotFoundStrategy DEFAULT_QUEUE_NOT_FOUND_STRATEGY = QueueNotFoundStrategy.CREATE;

		private Collection<QueueAttributeName> queueAttributeNames = DEFAULT_QUEUE_ATTRIBUTES_NAMES;

		private Collection<String> messageAttributeNames = DEFAULT_MESSAGE_ATTRIBUTES_NAMES;

		private Collection<String> messageSystemAttributeNames = DEFAULT_MESSAGE_SYSTEM_ATTRIBUTES;

		private QueueNotFoundStrategy queueNotFoundStrategy = DEFAULT_QUEUE_NOT_FOUND_STRATEGY;

		private FifoBatchGroupingStrategy fifoBatchGroupingStrategy = FifoBatchGroupingStrategy.PROCESS_MESSAGE_GROUPS_IN_PARALLEL_BATCHES;

		@Nullable
		private Duration messageVisibility;

		@Nullable
		private Duration messageVisibilityHeartbeatInterval;

		@Nullable
		private Duration messageVisibilityHeartbeatTimeout;

		private boolean convertMessageIdToUuid = true;

		protected BuilderImpl() {
			super();
		}

		protected BuilderImpl(SqsContainerOptions options) {
			super(options);
			this.queueAttributeNames = options.queueAttributeNames;
			this.messageAttributeNames = options.messageAttributeNames;
			this.messageSystemAttributeNames = options.messageSystemAttributeNames;
			this.messageVisibility = options.messageVisibility;
			this.messageVisibilityHeartbeatInterval = options.messageVisibilityHeartbeatInterval;
			this.messageVisibilityHeartbeatTimeout = options.messageVisibilityHeartbeatTimeout;
			this.fifoBatchGroupingStrategy = options.fifoBatchGroupingStrategy;
			this.queueNotFoundStrategy = options.queueNotFoundStrategy;
			this.convertMessageIdToUuid = options.convertMessageIdToUuid;
		}

		protected BuilderImpl(BuilderImpl builder) {
			super(builder);
			this.queueAttributeNames = builder.queueAttributeNames;
			this.messageAttributeNames = builder.messageAttributeNames;
			this.messageSystemAttributeNames = builder.messageSystemAttributeNames;
			this.messageVisibility = builder.messageVisibility;
			this.messageVisibilityHeartbeatInterval = builder.messageVisibilityHeartbeatInterval;
			this.messageVisibilityHeartbeatTimeout = builder.messageVisibilityHeartbeatTimeout;
			this.fifoBatchGroupingStrategy = builder.fifoBatchGroupingStrategy;
			this.queueNotFoundStrategy = builder.queueNotFoundStrategy;
			this.convertMessageIdToUuid = builder.convertMessageIdToUuid;
		}

		@Override
		public SqsContainerOptionsBuilder queueAttributeNames(Collection<QueueAttributeName> queueAttributeNames) {
			Assert.notEmpty(queueAttributeNames, "queueAttributeNames cannot be empty");
			this.queueAttributeNames = Collections.unmodifiableCollection(new ArrayList<>(queueAttributeNames));
			return this;
		}

		@Override
		public SqsContainerOptionsBuilder messageAttributeNames(Collection<String> messageAttributeNames) {
			Assert.notEmpty(messageAttributeNames, "messageAttributeNames cannot be empty");
			this.messageAttributeNames = Collections.unmodifiableCollection(new ArrayList<>(messageAttributeNames));
			return this;
		}

		@Override
		public SqsContainerOptionsBuilder messageSystemAttributeNames(
				Collection<MessageSystemAttributeName> messageSystemAttributeNames) {
			Assert.notEmpty(messageSystemAttributeNames, "messageSystemAttributeNames cannot be empty");
			this.messageSystemAttributeNames = messageSystemAttributeNames.stream()
					.map(MessageSystemAttributeName::toString).toList();
			return this;
		}

		@Override
		public SqsContainerOptionsBuilder messageVisibility(Duration messageVisibility) {
			Assert.notNull(messageVisibility, "messageVisibility cannot be null");
			this.messageVisibility = messageVisibility;
			return this;
		}

		@Override
		public SqsContainerOptionsBuilder messageVisibilityHeartbeatInterval(
				Duration messageVisibilityHeartbeatInterval) {
			Assert.notNull(messageVisibilityHeartbeatInterval, "messageVisibilityHeartbeatInterval cannot be null");
			Assert.isTrue(
					!messageVisibilityHeartbeatInterval.isNegative() && !messageVisibilityHeartbeatInterval.isZero(),
					"messageVisibilityHeartbeatInterval must be greater than zero");
			this.messageVisibilityHeartbeatInterval = messageVisibilityHeartbeatInterval;
			return this;
		}

		@Override
		public SqsContainerOptionsBuilder messageVisibilityHeartbeatTimeout(
				Duration messageVisibilityHeartbeatTimeout) {
			Assert.notNull(messageVisibilityHeartbeatTimeout, "messageVisibilityHeartbeatTimeout cannot be null");
			Assert.isTrue(
					!messageVisibilityHeartbeatTimeout.isNegative() && !messageVisibilityHeartbeatTimeout.isZero(),
					"messageVisibilityHeartbeatTimeout must be greater than zero");
			this.messageVisibilityHeartbeatTimeout = messageVisibilityHeartbeatTimeout;
			return this;
		}

		@Override
		public SqsContainerOptionsBuilder fifoBatchGroupingStrategy(
				FifoBatchGroupingStrategy fifoBatchGroupingStrategy) {
			Assert.notNull(fifoBatchGroupingStrategy, "fifoBatchGroupingStrategy cannot be null");
			this.fifoBatchGroupingStrategy = fifoBatchGroupingStrategy;
			return this;
		}

		@Override
		public SqsContainerOptionsBuilder queueNotFoundStrategy(QueueNotFoundStrategy queueNotFoundStrategy) {
			Assert.notNull(queueNotFoundStrategy, "queueNotFoundStrategy cannot be null");
			this.queueNotFoundStrategy = queueNotFoundStrategy;
			return this;
		}

		@Override
		public SqsContainerOptionsBuilder observationConvention(
				SqsListenerObservation.Convention observationConvention) {
			Assert.notNull(observationConvention, "observationConvention cannot be null");
			super.observationConvention(observationConvention);
			return this;
		}

		@Override
		public SqsContainerOptionsBuilder convertMessageIdToUuid(boolean convertMessageIdToUuid) {
			this.convertMessageIdToUuid = convertMessageIdToUuid;
			return this;
		}

		@Override
		public SqsContainerOptions build() {
			return new SqsContainerOptions(this);
		}

		@Override
		public SqsContainerOptionsBuilder createCopy() {
			return new BuilderImpl(this);
		}

		@Override
		public void fromBuilder(SqsContainerOptionsBuilder builder) {
			Assert.notNull(builder, "builder cannot be null");
			BuilderImpl source = builder instanceof BuilderImpl ? (BuilderImpl) builder
					: new BuilderImpl(builder.build());
			super.copyStateFrom(source);
			this.queueAttributeNames = source.queueAttributeNames;
			this.messageAttributeNames = source.messageAttributeNames;
			this.messageSystemAttributeNames = source.messageSystemAttributeNames;
			this.messageVisibility = source.messageVisibility;
			this.messageVisibilityHeartbeatInterval = source.messageVisibilityHeartbeatInterval;
			this.messageVisibilityHeartbeatTimeout = source.messageVisibilityHeartbeatTimeout;
			this.fifoBatchGroupingStrategy = source.fifoBatchGroupingStrategy;
			this.queueNotFoundStrategy = source.queueNotFoundStrategy;
			this.convertMessageIdToUuid = source.convertMessageIdToUuid;
		}
	}

}
