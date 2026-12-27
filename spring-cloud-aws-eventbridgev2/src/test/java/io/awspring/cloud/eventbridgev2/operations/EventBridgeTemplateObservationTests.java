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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.awspring.cloud.eventbridgev2.support.observation.EventBridgeTemplateObservation;
import io.micrometer.common.KeyValues;
import io.micrometer.observation.tck.TestObservationRegistry;
import io.micrometer.observation.tck.TestObservationRegistryAssert;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.eventbridgev2.EventBridgeV2AsyncClient;
import software.amazon.awssdk.services.eventbridgev2.model.PutEventsRequest;
import software.amazon.awssdk.services.eventbridgev2.model.PutEventsResponse;
import software.amazon.awssdk.services.eventbridgev2.model.PutEventsResultEntry;
import software.amazon.awssdk.services.eventbridgev2.model.ResourceNotFoundException;
import software.amazon.awssdk.services.eventbridgev2.model.SuccessCode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Tests for the observation of {@link EventBridgeTemplate}.
 *
 * @author Khaja Mohammed
 */
class EventBridgeTemplateObservationTests {

	private static final String ARN = "arn:aws:events:eu-west-1:111122223333:event-busv2/orders/abcdefghijklmnopqrstuvwxy";

	private static final PutEventsResultEntry PUBLISHED = PutEventsResultEntry.builder().eventId("id-1")
			.successCode(SuccessCode.PUBLISHED).build();

	private static final PutEventsResultEntry THROTTLED = PutEventsResultEntry.builder().errorCode("Throttling")
			.build();

	private final EventBridgeV2AsyncClient client = mock(EventBridgeV2AsyncClient.class);

	private final TestObservationRegistry registry = TestObservationRegistry.create();

	@Test
	void sendIsObserved() {
		answer(PUBLISHED);

		template().send(request("orders"));

		TestObservationRegistryAssert.then(this.registry).hasNumberOfObservationsEqualTo(1).hasSingleObservationThat()
				.hasNameEqualTo("spring.aws.eventbridgev2.template").hasContextualNameEqualTo("orders send")
				.hasBeenStopped().doesNotHaveError().hasLowCardinalityKeyValue("messaging.system", "aws_eventbridge")
				.hasLowCardinalityKeyValue("messaging.operation", "publish")
				.hasLowCardinalityKeyValue("messaging.destination.name", "orders")
				.hasLowCardinalityKeyValue("messaging.destination.kind", "event_bus")
				.hasLowCardinalityKeyValue("messaging.batch", "false")
				.hasHighCardinalityKeyValue("messaging.message.id", "id-1")
				.hasHighCardinalityKeyValue("messaging.batch.message_count", "1")
				.hasHighCardinalityKeyValue("messaging.eventbridge.failed_count", "0");
	}

	@Test
	void anEventThatIsNotAcceptedIsRecordedAsAnError() {
		answer(THROTTLED);

		assertThatThrownBy(() -> template().send(request("orders"))).isInstanceOf(EventBridgeSendException.class);

		TestObservationRegistryAssert.then(this.registry).hasSingleObservationThat().hasBeenStopped()
				.hasHighCardinalityKeyValue("messaging.eventbridge.failed_count", "1").assertThatError()
				.isInstanceOf(EventBridgeSendException.class);
	}

	@Test
	void sendBatchIsObservedOnce() {
		answer(PUBLISHED, THROTTLED, THROTTLED);

		template().sendBatch(List.of(request("orders"), request("orders"), request("orders")));

		TestObservationRegistryAssert.then(this.registry).hasNumberOfObservationsEqualTo(1).hasSingleObservationThat()
				.hasBeenStopped().doesNotHaveError().hasLowCardinalityKeyValue("messaging.batch", "true")
				.hasHighCardinalityKeyValue("messaging.batch.message_count", "3")
				.hasHighCardinalityKeyValue("messaging.eventbridge.failed_count", "2");
	}

	@Test
	void aFailedCallOfABatchIsRecordedAsAnError() {
		when(this.client.putEvents(any(PutEventsRequest.class))).thenReturn(
				CompletableFuture.failedFuture(ResourceNotFoundException.builder().message("no bus").build()));

		assertThatThrownBy(() -> template().sendBatch(List.of(request("orders"))))
				.isInstanceOf(SendBatchOperationFailedException.class);

		TestObservationRegistryAssert.then(this.registry).hasSingleObservationThat().hasBeenStopped()
				.doesNotHaveHighCardinalityKeyValueWithKey("messaging.eventbridge.failed_count").assertThatError()
				.isInstanceOf(SendBatchOperationFailedException.class)
				.hasCauseInstanceOf(ResourceNotFoundException.class);
	}

	@Test
	void aSerializationFailureIsRecorded() {
		SendRequest request = SendRequest.builder().eventBus("orders").source("com.example").detailType("T")
				.detail(new Broken()).build();

		assertThatThrownBy(() -> template().sendAsync(request)).hasRootCauseMessage("broken");

		TestObservationRegistryAssert.then(this.registry).hasSingleObservationThat().hasBeenStopped().hasError();
	}

	@Test
	void usesTheNameOfAnEventBusGivenByItsArn() {
		assertThat(EventBridgeTemplateObservation.Context.forEvent(ARN).getEventBusName()).isEqualTo("orders");
		assertThat(EventBridgeTemplateObservation.Context.forEvent("orders").getEventBusName()).isEqualTo("orders");
	}

	@Test
	void appliesACustomConvention() {
		answer(PUBLISHED);
		EventBridgeTemplate template = template();
		template.setObservationConvention(new EventBridgeTemplateObservation.DefaultConvention() {
			@Override
			protected KeyValues getCustomLowCardinalityKeyValues(EventBridgeTemplateObservation.Context context) {
				return KeyValues.of("team", "checkout");
			}
		});

		template.send(request("orders"));

		TestObservationRegistryAssert.then(this.registry).hasSingleObservationThat()
				.hasLowCardinalityKeyValue("team", "checkout")
				.hasLowCardinalityKeyValue("messaging.system", "aws_eventbridge");
	}

	private EventBridgeTemplate template() {
		EventBridgeTemplate template = new EventBridgeTemplate(this.client,
				eventBus -> CompletableFuture.completedFuture(ARN), new JsonMapper());
		template.setObservationRegistry(this.registry);
		return template;
	}

	private void answer(PutEventsResultEntry... entries) {
		when(this.client.putEvents(any(PutEventsRequest.class)))
				.thenReturn(CompletableFuture.completedFuture(PutEventsResponse.builder().entries(entries).build()));
	}

	private static SendRequest request(String eventBus) {
		return SendRequest.builder().eventBus(eventBus).source("com.example").detailType("T").detail("{}").build();
	}

	static class Broken {

		public String getValue() {
			throw new IllegalStateException("broken");
		}

	}

}
