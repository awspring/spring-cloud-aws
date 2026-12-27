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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import brave.Tracing;
import brave.handler.MutableSpan;
import brave.handler.SpanHandler;
import brave.propagation.ThreadLocalCurrentTraceContext;
import brave.propagation.TraceContext;
import brave.propagation.tracecontext.TraceContextPropagation;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.brave.bridge.BraveBaggageManager;
import io.micrometer.tracing.brave.bridge.BraveCurrentTraceContext;
import io.micrometer.tracing.brave.bridge.BravePropagator;
import io.micrometer.tracing.brave.bridge.BraveTracer;
import io.micrometer.tracing.handler.DefaultTracingObservationHandler;
import io.micrometer.tracing.handler.PropagatingSenderTracingObservationHandler;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.scheduler.SchedulerClient;
import software.amazon.awssdk.services.scheduler.model.CreateScheduleRequest;
import software.amazon.awssdk.services.scheduler.model.CreateScheduleResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Trace propagation test with a real Brave tracer and W3C propagation: a propagated schedule carries the
 * {@code traceparent} of its client span as an SQS message attribute.
 *
 * @author Dominik Kovács
 */
class SchedulerTemplateTracingTests {

	private final List<MutableSpan> spans = new CopyOnWriteArrayList<>();

	private final Tracing tracing = Tracing.newBuilder().currentTraceContext(ThreadLocalCurrentTraceContext.create())
			.propagationFactory(TraceContextPropagation.FACTORY).addSpanHandler(new SpanHandler() {
				@Override
				public boolean end(TraceContext context, MutableSpan span, Cause cause) {
					spans.add(span);
					return true;
				}
			}).build();

	private final Tracer tracer = new BraveTracer(this.tracing.tracer(),
			new BraveCurrentTraceContext(this.tracing.currentTraceContext()), new BraveBaggageManager());

	private final ObservationRegistry registry = createRegistry();

	private final SchedulerClient client = mock(SchedulerClient.class);

	private ObservationRegistry createRegistry() {
		ObservationRegistry observationRegistry = ObservationRegistry.create();
		observationRegistry.observationConfig()
				.observationHandler(
						new ObservationHandler.FirstMatchingCompositeObservationHandler(
								new PropagatingSenderTracingObservationHandler<>(this.tracer,
										new BravePropagator(this.tracing)),
								new DefaultTracingObservationHandler(this.tracer)));
		return observationRegistry;
	}

	@AfterEach
	void closeTracing() {
		this.tracing.close();
	}

	@Test
	void propagatedScheduleCarriesTheTraceparentOfItsClientSpan() {
		SchedulerTemplate template = tracingTemplate();

		Observation.createNotStarted("order.placed", this.registry)
				.observe(() -> template.schedule(s -> s.name("reminder").at(Instant.parse("2027-01-05T09:00:00Z"))
						.sqsTarget("reminders").propagateTraceContext().payload("{}")));

		ArgumentCaptor<CreateScheduleRequest> request = ArgumentCaptor.forClass(CreateScheduleRequest.class);
		verify(this.client).createSchedule(request.capture());
		JsonNode input = new JsonMapper().readTree(request.getValue().target().input());
		JsonNode traceparent = input.path("MessageAttributes").path("traceparent");
		assertThat(traceparent.path("DataType").asString()).isEqualTo("String");

		MutableSpan clientSpan = this.spans.stream().filter(span -> span.kind() == brave.Span.Kind.CLIENT).findFirst()
				.orElseThrow();
		MutableSpan parentSpan = this.spans.stream().filter(span -> span.kind() == null).findFirst().orElseThrow();
		assertThat(clientSpan.remoteServiceName()).isEqualToIgnoringCase("AWS EventBridge Scheduler");
		assertThat(clientSpan.traceId()).isEqualTo(parentSpan.traceId());
		assertThat(clientSpan.parentId()).isEqualTo(parentSpan.id());
		assertThat(traceparent.path("StringValue").asString()).matches("00-[0-9a-f]{32}-" + clientSpan.id() + "-01")
				.contains(clientSpan.traceId());
	}

	@Test
	void propagatedScheduleKeepsCustomMessageAttributes() {
		SchedulerTemplate template = tracingTemplate();

		Observation.createNotStarted("order.placed", this.registry)
				.observe(() -> template.schedule(
						s -> s.name("reminder").at(Instant.parse("2027-01-05T09:00:00Z")).sqsTarget("reminders")
								.messageAttribute("tenant", "acme").propagateTraceContext().payload("{}")));

		ArgumentCaptor<CreateScheduleRequest> request = ArgumentCaptor.forClass(CreateScheduleRequest.class);
		verify(this.client).createSchedule(request.capture());
		JsonNode attributes = new JsonMapper().readTree(request.getValue().target().input()).path("MessageAttributes");
		assertThat(attributes.path("tenant").path("StringValue").asString()).isEqualTo("acme");
		assertThat(attributes.path("traceparent").path("StringValue").asString()).startsWith("00-");
	}

	@Test
	void messageAttributesWithoutPropagationCarryNoTraceContext() {
		SchedulerTemplate template = tracingTemplate();

		Observation.createNotStarted("order.placed", this.registry)
				.observe(() -> template.schedule(s -> s.name("reminder").at(Instant.parse("2027-01-05T09:00:00Z"))
						.sqsTarget("reminders").messageAttribute("tenant", "acme").payload("{}")));

		ArgumentCaptor<CreateScheduleRequest> request = ArgumentCaptor.forClass(CreateScheduleRequest.class);
		verify(this.client).createSchedule(request.capture());
		JsonNode attributes = new JsonMapper().readTree(request.getValue().target().input()).path("MessageAttributes");
		assertThat(attributes.size()).isEqualTo(1);
		assertThat(attributes.path("tenant").path("StringValue").asString()).isEqualTo("acme");
		assertThat(attributes.has("traceparent")).isFalse();
	}

	@Test
	void userTraceparentIsKeptWithoutPropagation() {
		SchedulerTemplate template = tracingTemplate();

		Observation.createNotStarted("order.placed", this.registry).observe(() -> template
				.schedule(s -> s.name("reminder").at(Instant.parse("2027-01-05T09:00:00Z")).sqsTarget("reminders")
						.messageAttribute("traceparent", "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01")
						.payload("{}")));

		ArgumentCaptor<CreateScheduleRequest> request = ArgumentCaptor.forClass(CreateScheduleRequest.class);
		verify(this.client).createSchedule(request.capture());
		JsonNode attributes = new JsonMapper().readTree(request.getValue().target().input()).path("MessageAttributes");
		assertThat(attributes.path("traceparent").path("StringValue").asString())
				.isEqualTo("00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01");
	}

	private SchedulerTemplate tracingTemplate() {
		when(this.client.createSchedule(any(CreateScheduleRequest.class))).thenReturn(CreateScheduleResponse
				.builder().scheduleArn("arn:aws:scheduler:eu-west-1:123456789012:schedule/default/reminder").build());
		return SchedulerTemplate.builder().schedulerClient(this.client)
				.defaultRoleArn("arn:aws:iam::123456789012:role/scheduler").observationRegistry(this.registry)
				.queueResolver(queue -> new SqsQueue("arn:aws:sqs:eu-west-1:123456789012:" + queue,
						"https://sqs.eu-west-1.amazonaws.com/123456789012/" + queue))
				.build();
	}

}
