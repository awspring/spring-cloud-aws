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
package io.awspring.cloud.scheduler;

import io.micrometer.common.KeyValues;
import io.micrometer.common.docs.KeyName;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationConvention;
import io.micrometer.observation.docs.ObservationDocumentation;
import io.micrometer.observation.transport.Kind;
import io.micrometer.observation.transport.SenderContext;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.util.Assert;

/**
 * Observation recorded for every {@link SchedulerTemplate} operation: {@code schedule}, {@code reschedule},
 * {@code cancel} and {@code find}.
 *
 * @author Dominik Kovács
 * @since 4.3.0
 */
public final class SchedulerTemplateObservation {

	private SchedulerTemplateObservation() {
	}

	/**
	 * {@link ObservationDocumentation} for the template observation.
	 */
	public enum Documentation implements ObservationDocumentation {

		/**
		 * Observation created for every template operation.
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
			 * Template operation: {@code schedule}, {@code reschedule}, {@code cancel} or {@code find}.
			 */
			OPERATION {
				@Override
				public String asString() {
					return "aws.scheduler.operation";
				}
			},

			/**
			 * Schedule group the operation concerns.
			 */
			GROUP_NAME {
				@Override
				public String asString() {
					return "aws.scheduler.group_name";
				}
			}

		}

		/**
		 * High cardinality tags.
		 */
		public enum HighCardinalityTags implements KeyName {

			/**
			 * Name of the schedule the operation concerns.
			 */
			SCHEDULE_NAME {
				@Override
				public String asString() {
					return "aws.scheduler.schedule_name";
				}
			}

		}

	}

	/**
	 * Client {@link SenderContext} for one EventBridge Scheduler API call, with the remote service name
	 * {@code AWS EventBridge Scheduler}. The tracer injects the trace propagation headers into its carrier;
	 * {@link ScheduleOptions#propagateTraceContext()} passes them on to the SQS message the schedule sends.
	 */
	public static final class Context extends SenderContext<Map<String, String>> {

		private static final Set<String> PROPAGATION_HEADERS = Set.of("traceparent", "tracestate", "b3", "baggage");

		private final String operation;

		private final String groupName;

		private final String scheduleName;

		public Context(String operation, String groupName, String scheduleName) {
			super((carrier, key, value) -> {
				if (carrier != null && PROPAGATION_HEADERS.contains(key)) {
					carrier.put(key, value);
				}
			}, Kind.CLIENT);
			Assert.hasText(operation, "operation must not be empty");
			Assert.hasText(groupName, "groupName must not be empty");
			Assert.hasText(scheduleName, "scheduleName must not be empty");
			setCarrier(new HashMap<>());
			this.operation = operation;
			this.groupName = groupName;
			this.scheduleName = scheduleName;
			setRemoteServiceName("AWS EventBridge Scheduler");
		}

		public String getOperation() {
			return this.operation;
		}

		public String getGroupName() {
			return this.groupName;
		}

		public String getScheduleName() {
			return this.scheduleName;
		}

		/**
		 * The trace propagation headers ({@code traceparent}, {@code tracestate}, {@code b3}, {@code baggage}) the
		 * tracer injected when the observation started. Empty when no tracer is configured.
		 */
		public Map<String, String> getPropagationHeaders() {
			Map<String, String> carrier = getCarrier();
			return carrier != null ? carrier : Map.of();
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
			return "spring.aws.scheduler.template";
		}

	}

	/**
	 * Default {@link Convention}. Extend and override {@link #getCustomLowCardinalityKeyValues(Context)} or
	 * {@link #getCustomHighCardinalityKeyValues(Context)} to add key values.
	 */
	public static class DefaultConvention implements Convention {

		@Override
		public KeyValues getLowCardinalityKeyValues(Context context) {
			return KeyValues
					.of(Documentation.LowCardinalityTags.OPERATION.withValue(context.getOperation()),
							Documentation.LowCardinalityTags.GROUP_NAME.withValue(context.getGroupName()))
					.and(getCustomLowCardinalityKeyValues(context));
		}

		@Override
		public KeyValues getHighCardinalityKeyValues(Context context) {
			return KeyValues.of(Documentation.HighCardinalityTags.SCHEDULE_NAME.withValue(context.getScheduleName()))
					.and(getCustomHighCardinalityKeyValues(context));
		}

		@Override
		public String getContextualName(Context context) {
			return context.getGroupName() + " " + context.getOperation();
		}

		protected KeyValues getCustomLowCardinalityKeyValues(Context context) {
			return KeyValues.empty();
		}

		protected KeyValues getCustomHighCardinalityKeyValues(Context context) {
			return KeyValues.empty();
		}

	}

}
