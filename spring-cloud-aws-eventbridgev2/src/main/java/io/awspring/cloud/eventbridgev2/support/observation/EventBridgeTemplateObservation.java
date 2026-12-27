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
package io.awspring.cloud.eventbridgev2.support.observation;

import io.micrometer.common.KeyValues;
import io.micrometer.common.docs.KeyName;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationConvention;
import io.micrometer.observation.docs.ObservationDocumentation;
import io.micrometer.observation.transport.SenderContext;
import org.jspecify.annotations.Nullable;
import org.springframework.util.Assert;

/**
 * Observation for {@link io.awspring.cloud.eventbridgev2.operations.EventBridgeTemplate} send operations, following the
 * same messaging conventions as the SQS and Kinesis template observations.
 * <p>
 * An event sent with {@code PutEvents} carries no headers, so no trace context is added to it; the observation records
 * the producer side of the operation only.
 *
 * @author Khaja Mohammed
 * @since 4.3.0
 */
public final class EventBridgeTemplateObservation {

	private EventBridgeTemplateObservation() {
	}

	/**
	 * {@link ObservationDocumentation} for the template observation.
	 */
	public enum Documentation implements ObservationDocumentation {

		/**
		 * Observation created when the template sends a single event or a batch.
		 */
		TEMPLATE_OBSERVATION {
			@Override
			public Class<? extends ObservationConvention<? extends Observation.Context>> getDefaultConvention() {
				return DefaultConvention.class;
			}

			@Override
			public KeyName[] getLowCardinalityKeyNames() {
				return LowCardinalityTags.values();
			}

			@Override
			public KeyName[] getHighCardinalityKeyNames() {
				return HighCardinalityTags.values();
			}
		};

		/**
		 * Low cardinality tags.
		 */
		public enum LowCardinalityTags implements KeyName {

			/**
			 * Messaging system, always {@code aws_eventbridge}.
			 */
			MESSAGING_SYSTEM {
				@Override
				public String asString() {
					return "messaging.system";
				}
			},

			/**
			 * Messaging operation, always {@code publish}.
			 */
			MESSAGING_OPERATION {
				@Override
				public String asString() {
					return "messaging.operation";
				}
			},

			/**
			 * Name of the event bus events are sent to.
			 */
			MESSAGING_DESTINATION_NAME {
				@Override
				public String asString() {
					return "messaging.destination.name";
				}
			},

			/**
			 * Destination kind, always {@code event_bus}.
			 */
			MESSAGING_DESTINATION_KIND {
				@Override
				public String asString() {
					return "messaging.destination.kind";
				}
			},

			/**
			 * Whether the operation sent a single event ({@code false}) or a batch ({@code true}).
			 */
			MESSAGING_BATCH {
				@Override
				public String asString() {
					return "messaging.batch";
				}
			}

		}

		/**
		 * High cardinality tags.
		 */
		public enum HighCardinalityTags implements KeyName {

			/**
			 * Id of a successfully sent single event.
			 */
			MESSAGE_ID {
				@Override
				public String asString() {
					return "messaging.message.id";
				}
			},

			/**
			 * Number of events the operation was asked to send.
			 */
			MESSAGE_COUNT {
				@Override
				public String asString() {
					return "messaging.batch.message_count";
				}
			},

			/**
			 * Number of events that were not accepted. Absent when the operation failed as a whole, because it is
			 * unknown then.
			 */
			FAILED_COUNT {
				@Override
				public String asString() {
					return "messaging.eventbridge.failed_count";
				}
			}

		}

	}

	/**
	 * {@link SenderContext} for a template send operation.
	 */
	public static class Context extends SenderContext<Object> {

		private static final String EVENT_BUS_RESOURCE = ":event-busv2/";

		private final String eventBusName;

		private final int eventCount;

		private final boolean batch;

		private @Nullable String eventId;

		private @Nullable Integer failedEventCount;

		/**
		 * Context for a single event.
		 * @param eventBus the name or the ARN of the target event bus.
		 * @return the context.
		 */
		public static Context forEvent(String eventBus) {
			return new Context(eventBus, 1, false);
		}

		/**
		 * Context for a batch of events.
		 * @param eventBus the name or the ARN of the target event bus.
		 * @param eventCount the number of events in the batch.
		 * @return the context.
		 */
		public static Context forBatch(String eventBus, int eventCount) {
			return new Context(eventBus, eventCount, true);
		}

		private Context(String eventBus, int eventCount, boolean batch) {
			super((carrier, key, value) -> {
				// an event has no headers that could carry the trace context
			});
			Assert.hasText(eventBus, "eventBus must not be empty");
			this.eventBusName = nameOf(eventBus);
			this.eventCount = eventCount;
			this.batch = batch;
			setRemoteServiceName("AWS EventBridge");
		}

		/**
		 * Extracts the name from an ARN such as {@code arn:aws:events:eu-west-1:111122223333:event-busv2/orders/id}.
		 */
		private static String nameOf(String eventBus) {
			int resource = eventBus.indexOf(EVENT_BUS_RESOURCE);
			if (resource < 0) {
				return eventBus;
			}
			String nameAndId = eventBus.substring(resource + EVENT_BUS_RESOURCE.length());
			int separator = nameAndId.indexOf('/');
			return separator > 0 ? nameAndId.substring(0, separator) : nameAndId;
		}

		public String getEventBusName() {
			return this.eventBusName;
		}

		public int getEventCount() {
			return this.eventCount;
		}

		public boolean isBatch() {
			return this.batch;
		}

		public @Nullable String getEventId() {
			return this.eventId;
		}

		/**
		 * Record the id of an accepted single event.
		 * @param eventId the id EventBridge assigned.
		 */
		public void setEventId(@Nullable String eventId) {
			this.eventId = eventId;
		}

		/**
		 * The number of events that were not accepted.
		 * @return the number of failed events, or {@code null} if it is unknown.
		 */
		public @Nullable Integer getFailedEventCount() {
			return this.failedEventCount;
		}

		/**
		 * Record the number of events that were not accepted.
		 * @param failedEventCount the number of failed events.
		 */
		public void setFailedEventCount(int failedEventCount) {
			this.failedEventCount = failedEventCount;
		}

	}

	/**
	 * {@link ObservationConvention} for the template observation. Implement to customize the name or key values.
	 */
	public interface Convention extends ObservationConvention<Context> {

		@Override
		default boolean supportsContext(Observation.Context context) {
			return context instanceof Context;
		}

		@Override
		default String getName() {
			return "spring.aws.eventbridgev2.template";
		}

	}

	/**
	 * Default {@link Convention}. Extend and override {@link #getCustomLowCardinalityKeyValues(Context)} or
	 * {@link #getCustomHighCardinalityKeyValues(Context)} to add tags.
	 */
	public static class DefaultConvention implements Convention {

		@Override
		public KeyValues getLowCardinalityKeyValues(Context context) {
			return KeyValues
					.of(Documentation.LowCardinalityTags.MESSAGING_SYSTEM.withValue("aws_eventbridge"),
							Documentation.LowCardinalityTags.MESSAGING_OPERATION.withValue("publish"),
							Documentation.LowCardinalityTags.MESSAGING_DESTINATION_NAME
									.withValue(context.getEventBusName()),
							Documentation.LowCardinalityTags.MESSAGING_DESTINATION_KIND.withValue("event_bus"),
							Documentation.LowCardinalityTags.MESSAGING_BATCH
									.withValue(String.valueOf(context.isBatch())))
					.and(getCustomLowCardinalityKeyValues(context));
		}

		@Override
		public KeyValues getHighCardinalityKeyValues(Context context) {
			KeyValues keyValues = KeyValues.of(
					Documentation.HighCardinalityTags.MESSAGE_COUNT.withValue(String.valueOf(context.getEventCount())));
			if (context.getFailedEventCount() != null) {
				keyValues = keyValues.and(Documentation.HighCardinalityTags.FAILED_COUNT
						.withValue(String.valueOf(context.getFailedEventCount())));
			}
			if (context.getEventId() != null) {
				keyValues = keyValues.and(Documentation.HighCardinalityTags.MESSAGE_ID.withValue(context.getEventId()));
			}
			return keyValues.and(getCustomHighCardinalityKeyValues(context));
		}

		@Override
		public String getContextualName(Context context) {
			return context.getEventBusName() + " send";
		}

		protected KeyValues getCustomLowCardinalityKeyValues(Context context) {
			return KeyValues.empty();
		}

		protected KeyValues getCustomHighCardinalityKeyValues(Context context) {
			return KeyValues.empty();
		}

	}

}
