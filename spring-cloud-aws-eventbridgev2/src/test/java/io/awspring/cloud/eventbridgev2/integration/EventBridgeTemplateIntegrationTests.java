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
package io.awspring.cloud.eventbridgev2.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.awaitility.Awaitility.await;

import io.awspring.cloud.eventbridgev2.operations.BatchSendResult;
import io.awspring.cloud.eventbridgev2.operations.EventBridgeTemplate;
import io.awspring.cloud.eventbridgev2.operations.SendRequest;
import io.awspring.cloud.eventbridgev2.operations.SendResult;
import io.awspring.cloud.eventbridgev2.support.resolver.DefaultEventBusArnResolver;
import io.awspring.cloud.eventbridgev2.support.resolver.EventBusNotFoundStrategy;
import io.awspring.cloud.eventbridgev2.support.resolver.EventBusResolvingException;
import io.floci.testcontainers.FlociContainer;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.eventbridgev2.EventBridgeV2AsyncClient;
import software.amazon.awssdk.services.eventbridgev2.model.EventBusSummary;
import software.amazon.awssdk.services.eventbridgev2.model.OrderingType;
import software.amazon.awssdk.services.eventbridgev2.model.StartingPosition;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;
import tools.jackson.databind.json.JsonMapper;

/**
 * Integration tests for {@link EventBridgeTemplate}.
 *
 * @author Khaja Mohammed
 */
@Testcontainers
class EventBridgeTemplateIntegrationTests {

	@Container
	private static final FlociContainer floci = new FlociContainer(DockerImageName.parse("floci/floci:2.5.0"));

	private static EventBridgeV2AsyncClient client;

	private static SqsClient sqsClient;

	@BeforeAll
	static void createClients() {
		StaticCredentialsProvider credentials = StaticCredentialsProvider
				.create(AwsBasicCredentials.create(floci.getAccessKey(), floci.getSecretKey()));
		URI endpoint = URI.create(floci.getEndpoint());
		Region region = Region.of(floci.getRegion());
		client = EventBridgeV2AsyncClient.builder().credentialsProvider(credentials).endpointOverride(endpoint)
				.region(region).build();
		sqsClient = SqsClient.builder().credentialsProvider(credentials).endpointOverride(endpoint).region(region)
				.build();
	}

	@AfterAll
	static void closeClients() {
		client.close();
		sqsClient.close();
	}

	@Test
	void createsAMissingEventBusOnlyOnce() {
		SendResult first = template().send(request("created", 1));
		SendResult second = template().send(request("created", 2));

		assertThat(first.eventId()).isNotBlank().isNotEqualTo(second.eventId());
		assertThat(client.listEventBuses(r -> r.namePrefix("created")).join().eventBuses())
				.extracting(EventBusSummary::name).containsExactly("created");
	}

	@Test
	void failsForAMissingEventBusWhenConfigured() {
		EventBridgeTemplate template = new EventBridgeTemplate(client,
				new DefaultEventBusArnResolver(client, EventBusNotFoundStrategy.FAIL), new JsonMapper());

		assertThatExceptionOfType(EventBusResolvingException.class)
				.isThrownBy(() -> template.send(request("missing", 1))).withMessageContaining("missing");
		assertThat(client.listEventBuses(r -> r.namePrefix("missing")).join().eventBuses()).isEmpty();
	}

	@Test
	void sendsMoreEventsThanFitInARequest() {
		BatchSendResult result = template()
				.sendBatch(IntStream.range(0, 150).mapToObj(i -> request("batch", i)).toList());

		assertThat(result.hasFailures()).isFalse();
		assertThat(result.successful()).hasSize(150).extracting(SendResult::eventId).doesNotHaveDuplicates()
				.doesNotContainNull();
	}

	@Test
	void aSubscriberReceivesTheEvent() {
		String arn = new DefaultEventBusArnResolver(client).resolveEventBusArn("subscribed").join();
		String queueUrl = sqsClient.createQueue(r -> r.queueName("orders")).queueUrl();
		String queueArn = sqsClient
				.getQueueAttributes(r -> r.queueUrl(queueUrl).attributeNames(QueueAttributeName.QUEUE_ARN)).attributes()
				.get(QueueAttributeName.QUEUE_ARN);
		client.createSubscriber(r -> r.name("orders").eventBusArn(arn).type(OrderingType.UNORDERED)
				.startingPosition(StartingPosition.LATEST).invokeConfiguration(
						c -> c.targetArn(queueArn).roleArn("arn:aws:iam::000000000000:role/EventBusDelivery")))
				.join();

		template().send(request("subscribed", 42));

		await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
			List<Message> messages = sqsClient.receiveMessage(r -> r.queueUrl(queueUrl).waitTimeSeconds(1)).messages();
			assertThat(messages).singleElement().satisfies(message -> assertThat(message.body())
					.contains("com.example.orders").contains("OrderPlaced").contains("\"orderId\":42"));
		});
	}

	private static EventBridgeTemplate template() {
		return new EventBridgeTemplate(client, new JsonMapper());
	}

	private static SendRequest request(String eventBus, int orderId) {
		return SendRequest.builder().eventBus(eventBus).source("com.example.orders").detailType("OrderPlaced")
				.detail(new OrderPlaced(orderId)).build();
	}

	record OrderPlaced(int orderId) {
	}

}
