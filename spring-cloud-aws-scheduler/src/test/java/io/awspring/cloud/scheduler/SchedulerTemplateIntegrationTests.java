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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import io.floci.testcontainers.FlociContainer;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.client.builder.AwsClientBuilder;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.scheduler.SchedulerClient;
import software.amazon.awssdk.services.scheduler.model.ConflictException;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

/**
 * Integration tests for {@link SchedulerTemplate} against EventBridge Scheduler and SQS emulated by Floci, which runs
 * schedules and delivers them to their targets.
 *
 * @author Dominik Kovács
 */
@Testcontainers
class SchedulerTemplateIntegrationTests {

	private static final String ROLE_ARN = "arn:aws:iam::000000000000:role/scheduler";

	@Container
	private static final FlociContainer FLOCI = new FlociContainer(DockerImageName.parse("floci/floci:1.5.33"));

	private static SchedulerClient schedulerClient;

	private static SqsAsyncClient sqsAsyncClient;

	private static SchedulerTemplate template;

	@BeforeAll
	static void setUp() {
		schedulerClient = client(SchedulerClient.builder());
		sqsAsyncClient = client(SqsAsyncClient.builder());
		schedulerClient.createScheduleGroup(group -> group.name("orders"));
		template = SchedulerTemplate.builder().schedulerClient(schedulerClient)
				.queueResolver(new SqsAsyncClientQueueResolver(sqsAsyncClient)).defaultRoleArn(ROLE_ARN).build();
	}

	@AfterAll
	static void tearDown() {
		schedulerClient.close();
		sqsAsyncClient.close();
	}

	@Test
	void oneTimeScheduleDeliversItsJsonPayloadToAQueueByNameAndDeletesItself() {
		String queueUrl = createQueue("reminders", Map.of());

		template.schedule(s -> s.name("order-42-reminder").at(Instant.now().plusSeconds(10)).sqsTarget("reminders")
				.payload(new Reminder(42)));

		assertThat(awaitMessage(queueUrl).body()).isEqualTo("{\"orderId\":42}");
		await().atMost(Duration.ofSeconds(10)).until(() -> template.find("order-42-reminder").isEmpty());
	}

	@Test
	void oneTimeScheduleDeliversToAFifoQueueByUrlWithMessageGroupId() {
		String queueUrl = createQueue("jobs.fifo",
				Map.of(QueueAttributeName.FIFO_QUEUE, "true", QueueAttributeName.CONTENT_BASED_DEDUPLICATION, "true"));

		template.schedule(s -> s.name("cleanup-once").at(Instant.now().plusSeconds(10)).sqsTarget(queueUrl)
				.messageGroupId("cleanup").payload("run"));

		Message message = awaitMessage(queueUrl);
		assertThat(message.body()).isEqualTo("run");
		assertThat(message.attributes()).containsEntry(MessageSystemAttributeName.MESSAGE_GROUP_ID, "cleanup");
	}

	@Test
	void propagatedOneTimeScheduleDeliversItsBodyThroughTheUniversalTarget() {
		String queueUrl = createQueue("propagated", Map.of());

		Schedule schedule = template.schedule(s -> s.name("propagated-once").at(Instant.now().plusSeconds(10))
				.sqsTarget("propagated").propagateTraceContext().payload("hello"));

		assertThat(schedule.targetArn()).isEqualTo("arn:aws:scheduler:::aws-sdk:sqs:sendMessage");
		// The template here has no tracer, so no attributes are sent, and Floci would drop them anyway.
		// SchedulerTemplateTracingTests covers the attributes.
		assertThat(awaitMessage(queueUrl).body()).isEqualTo("hello");
	}

	@Test
	void scheduleWithMessageAttributesDeliversItsBodyThroughTheUniversalTarget() {
		String queueUrl = createQueue("attributed", Map.of());

		Schedule schedule = template.schedule(s -> s.name("attributed-once").at(Instant.now().plusSeconds(10))
				.sqsTarget(queueUrl).messageAttribute("tenant", "acme").payload("hello"));

		assertThat(schedule.targetArn()).isEqualTo("arn:aws:scheduler:::aws-sdk:sqs:sendMessage");
		// Floci drops the message attributes of universal targets, so only the body is checked here.
		assertThat(awaitMessage(queueUrl).body()).isEqualTo("hello");
	}

	@Test
	void recurringScheduleCanBeFoundReplacedAndCancelled() {
		String queueArn = queueArn(createQueue("nightly", Map.of()));

		Schedule created = template.schedule(s -> s.name("nightly-cleanup").groupName("orders").cron("0 2 * * ? *")
				.timezone(ZoneId.of("Europe/Vienna")).description("Nightly cleanup").target(queueArn).payload("{}"));

		assertThat(template.find("orders", "nightly-cleanup")).hasValueSatisfying(found -> {
			assertThat(found.arn()).isEqualTo(created.arn());
			assertThat(found.expression()).isEqualTo("cron(0 2 * * ? *)");
			assertThat(found.timezone()).isEqualTo(ZoneId.of("Europe/Vienna"));
			assertThat(found.targetArn()).isEqualTo(queueArn);
			assertThat(found.input()).isEqualTo("{}");
			assertThat(found.state()).isEqualTo(ScheduleState.ENABLED);
			assertThat(found.description()).isEqualTo("Nightly cleanup");
		});

		template.reschedule(s -> s.name("nightly-cleanup").groupName("orders").rate(Duration.ofHours(2))
				.target(queueArn).payload("{\"batch\":100}"));

		assertThat(template.find("orders", "nightly-cleanup")).hasValueSatisfying(found -> {
			assertThat(found.expression()).isEqualTo("rate(2 hours)");
			assertThat(found.input()).isEqualTo("{\"batch\":100}");
			assertThat(found.timezone()).isNotEqualTo(ZoneId.of("Europe/Vienna"));
		});
		assertThat(template.cancel("orders", "nightly-cleanup")).isTrue();
		assertThat(template.find("orders", "nightly-cleanup")).isEmpty();
		assertThat(template.cancel("orders", "nightly-cleanup")).isFalse();
	}

	@Test
	void schedulingATakenNameFails() {
		String queueArn = queueArn(createQueue("duplicates", Map.of()));
		template.schedule(s -> s.name("duplicate").rate(Duration.ofDays(1)).target(queueArn).payload("{}"));

		assertThatThrownBy(() -> template
				.schedule(s -> s.name("duplicate").rate(Duration.ofDays(1)).target(queueArn).payload("{}")))
				.isInstanceOf(SchedulerOperationException.class).hasCauseInstanceOf(ConflictException.class);
	}

	@Test
	void flexibleTimeWindowIsKept() {
		String queueArn = queueArn(createQueue("windowed", Map.of()));

		template.schedule(s -> s.name("windowed-daily").rate(Duration.ofDays(1))
				.flexibleTimeWindow(Duration.ofMinutes(15)).target(queueArn).payload("{}"));

		assertThat(template.find("windowed-daily"))
				.hasValueSatisfying(found -> assertThat(found.flexibleTimeWindow()).isEqualTo(Duration.ofMinutes(15)));
		assertThat(template.cancel("windowed-daily")).isTrue();
	}

	private static String createQueue(String name, Map<QueueAttributeName, String> attributes) {
		return sqsAsyncClient.createQueue(queue -> queue.queueName(name).attributes(attributes)).join().queueUrl();
	}

	private static String queueArn(String queueUrl) {
		return sqsAsyncClient
				.getQueueAttributes(queue -> queue.queueUrl(queueUrl).attributeNames(QueueAttributeName.QUEUE_ARN))
				.join().attributes().get(QueueAttributeName.QUEUE_ARN);
	}

	private static Message awaitMessage(String queueUrl) {
		return await().atMost(Duration.ofSeconds(60)).until(() -> receive(queueUrl), messages -> !messages.isEmpty())
				.get(0);
	}

	private static List<Message> receive(String queueUrl) {
		return sqsAsyncClient.receiveMessage(request -> request.queueUrl(queueUrl).waitTimeSeconds(1)
				.messageSystemAttributeNames(MessageSystemAttributeName.MESSAGE_GROUP_ID)).join().messages();
	}

	private static <B extends AwsClientBuilder<B, C>, C> C client(B builder) {
		return builder.endpointOverride(URI.create(FLOCI.getEndpoint())).region(Region.of(FLOCI.getRegion()))
				.credentialsProvider(StaticCredentialsProvider
						.create(AwsBasicCredentials.create(FLOCI.getAccessKey(), FLOCI.getSecretKey())))
				.build();
	}

	record Reminder(int orderId) {
	}

}
