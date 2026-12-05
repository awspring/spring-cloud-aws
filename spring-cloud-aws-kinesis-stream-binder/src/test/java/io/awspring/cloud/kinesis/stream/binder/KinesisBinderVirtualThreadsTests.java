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
package io.awspring.cloud.kinesis.stream.binder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import io.awspring.cloud.autoconfigure.core.AwsAutoConfiguration;
import io.awspring.cloud.autoconfigure.core.CredentialsProviderAutoConfiguration;
import io.awspring.cloud.autoconfigure.core.RegionProviderAutoConfiguration;
import io.awspring.cloud.kinesis.integration.KclMessageDrivenChannelAdapter;
import io.awspring.cloud.kinesis.integration.KinesisMessageDrivenChannelAdapter;
import io.awspring.cloud.kinesis.stream.binder.config.KinesisBinderConfiguration;
import io.awspring.cloud.kinesis.stream.binder.properties.KinesisConsumerProperties;
import io.awspring.cloud.kinesis.stream.binder.provisioning.KinesisConsumerDestination;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledForJreRange;
import org.junit.jupiter.api.condition.JRE;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.cloud.stream.binder.Binding;
import org.springframework.cloud.stream.binder.ExtendedConsumerProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.serializer.support.SerializingConverter;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.integration.channel.DirectChannel;
import org.springframework.integration.config.EnableIntegration;
import org.springframework.integration.metadata.ConcurrentMetadataStore;
import org.springframework.integration.metadata.SimpleMetadataStore;
import org.springframework.integration.support.locks.DefaultLockRegistry;
import org.springframework.integration.support.locks.LockRegistry;
import org.springframework.integration.test.util.TestUtils;
import org.springframework.messaging.MessageChannel;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.cloudwatch.CloudWatchAsyncClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbAsyncClient;
import software.amazon.awssdk.services.dynamodb.streams.DynamoDbStreamsClient;
import software.amazon.awssdk.services.kinesis.KinesisAsyncClient;
import software.amazon.awssdk.services.kinesis.model.DescribeStreamSummaryResponse;
import software.amazon.awssdk.services.kinesis.model.GetRecordsRequest;
import software.amazon.awssdk.services.kinesis.model.GetRecordsResponse;
import software.amazon.awssdk.services.kinesis.model.GetShardIteratorRequest;
import software.amazon.awssdk.services.kinesis.model.GetShardIteratorResponse;
import software.amazon.awssdk.services.kinesis.model.ListShardsRequest;
import software.amazon.awssdk.services.kinesis.model.ListShardsResponse;
import software.amazon.awssdk.services.kinesis.model.Record;
import software.amazon.awssdk.services.kinesis.model.Shard;
import software.amazon.kinesis.producer.KinesisProducerConfiguration;

class KinesisBinderVirtualThreadsTests {

	private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
			.withConfiguration(
					AutoConfigurations.of(AwsAutoConfiguration.class, CredentialsProviderAutoConfiguration.class,
							RegionProviderAutoConfiguration.class, KinesisBinderConfiguration.class))
			.withUserConfiguration(MockAwsConfiguration.class)
			.withPropertyValues("spring.cloud.aws.region.static=eu-west-1",
					"spring.cloud.aws.credentials.access-key=test", "spring.cloud.aws.credentials.secret-key=test");

	@Test
	void withDefaultConfigurationKeepsPlatformThreadExecutors() {
		this.contextRunner.run(context -> {
			assertThat(context).hasSingleBean(KinesisMessageChannelBinder.class);
			KinesisMessageChannelBinder binder = context.getBean(KinesisMessageChannelBinder.class);
			assertKinesisAdapterUsesPlatformExecutors(binder);
		});

		this.contextRunner.withPropertyValues("spring.cloud.stream.kinesis.binder.kpl-kcl-enabled=true")
				.run(context -> {
					assertThat(context).hasSingleBean(KinesisMessageChannelBinder.class);
					KinesisMessageChannelBinder binder = context.getBean(KinesisMessageChannelBinder.class);
					assertKclAdapterUsesPlatformExecutor(binder);
				});
	}

	@Test
	@EnabledForJreRange(min = JRE.JAVA_21)
	void withVirtualThreadsEnabled() {
		this.contextRunner.withPropertyValues("spring.threads.virtual.enabled=true").run(context -> {
			assertThat(context).hasSingleBean(KinesisMessageChannelBinder.class);
			KinesisMessageChannelBinder binder = context.getBean(KinesisMessageChannelBinder.class);
			KinesisMessageDrivenChannelAdapter adapter = createKinesisAdapter(binder);
			try {
				Object consumerExecutor = TestUtils.getPropertyValue(adapter, "consumerExecutor");
				Object dispatcherExecutor = TestUtils.getPropertyValue(adapter, "dispatcherExecutor");

				assertThat(consumerExecutor).isInstanceOf(SimpleAsyncTaskExecutor.class);
				assertThat(dispatcherExecutor).isInstanceOf(SimpleAsyncTaskExecutor.class);

				assertExecutesOnVirtualThread((AsyncTaskExecutor) consumerExecutor,
						"Consumer for [test-stream]-kinesis-consumer-");
				assertExecutesOnVirtualThread((AsyncTaskExecutor) dispatcherExecutor,
						"Consumer for [test-stream]-kinesis-dispatcher-");
			}
			finally {
				adapter.destroy();
			}
		});

		this.contextRunner.withPropertyValues("spring.threads.virtual.enabled=true",
				"spring.cloud.stream.kinesis.binder.kpl-kcl-enabled=true").run(context -> {
					assertThat(context).hasSingleBean(KinesisMessageChannelBinder.class);
					KinesisMessageChannelBinder binder = context.getBean(KinesisMessageChannelBinder.class);
					KclMessageDrivenChannelAdapter adapter = createKclAdapter(binder);
					Object executor = TestUtils.getPropertyValue(adapter, "executor");
					assertThat(executor).isInstanceOf(SimpleAsyncTaskExecutor.class);
					assertExecutesOnVirtualThread((AsyncTaskExecutor) executor, "Consumer for [test-stream]-kcl-");
				});
	}

	@Test
	@EnabledForJreRange(min = JRE.JAVA_21)
	@SuppressWarnings("unchecked")
	void withVirtualThreadsEnabledRunsConsumerOnVirtualThreads() {
		this.contextRunner.withPropertyValues("spring.threads.virtual.enabled=true").run(context -> {
			assertThat(context).hasNotFailed();
			KinesisAsyncClient client = context.getBean(KinesisAsyncClient.class);
			given(client.describeStreamSummary(any(Consumer.class)))
					.willReturn(CompletableFuture.completedFuture(DescribeStreamSummaryResponse.builder().build()));
			Shard shard = Shard.builder().shardId("shardId-000000000000").sequenceNumberRange(range -> {
			}).build();
			given(client.listShards(any(Consumer.class)))
					.willReturn(CompletableFuture.completedFuture(ListShardsResponse.builder().shards(shard).build()));
			given(client.listShards(any(ListShardsRequest.class)))
					.willReturn(CompletableFuture.completedFuture(ListShardsResponse.builder().shards(shard).build()));
			given(client.getShardIterator(any(GetShardIteratorRequest.class))).willReturn(CompletableFuture
					.completedFuture(GetShardIteratorResponse.builder().shardIterator("iter-1").build()));

			byte[] payload = new SerializingConverter().convert("binder-virtual-thread");
			given(client.getRecords(any(GetRecordsRequest.class)))
					.willReturn(CompletableFuture.completedFuture(GetRecordsResponse.builder()
							.records(Record.builder().data(SdkBytes.fromByteArray(payload)).sequenceNumber("1")
									.partitionKey("pk").build())
							.nextShardIterator("iter-2").build()))
					.willReturn(CompletableFuture
							.completedFuture(GetRecordsResponse.builder().nextShardIterator("iter-2").build()));

			KinesisMessageChannelBinder binder = context.getBean(KinesisMessageChannelBinder.class);
			DirectChannel outputChannel = new DirectChannel();
			CompletableFuture<Thread> listenerThread = new CompletableFuture<>();
			outputChannel.subscribe(message -> listenerThread.complete(Thread.currentThread()));

			KinesisConsumerProperties consumerProperties = new KinesisConsumerProperties();
			consumerProperties.setEmbedHeaders(false);
			consumerProperties.setIdleBetweenPolls(250);
			ExtendedConsumerProperties<KinesisConsumerProperties> extendedProperties = new ExtendedConsumerProperties<>(
					consumerProperties);
			extendedProperties.setUseNativeDecoding(true);

			Binding<MessageChannel> binding = binder.bindConsumer("test-stream", "test-group", outputChannel,
					extendedProperties);
			try {
				assertThat(listenerThread).succeedsWithin(Duration.ofSeconds(10)).satisfies(thread -> {
					assertThat(isVirtualThread(thread)).isTrue();
					assertThat(thread.getName()).startsWith("Consumer for [test-stream]-kinesis-consumer-");
				});
			}
			finally {
				binding.unbind();
			}
		});
	}

	@Test
	@EnabledForJreRange(max = JRE.JAVA_20)
	void withVirtualThreadsEnabledOnUnsupportedJavaVersionFallsBackToDefaultExecutors() {
		this.contextRunner.withPropertyValues("spring.threads.virtual.enabled=true").run(context -> {
			assertThat(context).hasNotFailed();
			KinesisMessageChannelBinder binder = context.getBean(KinesisMessageChannelBinder.class);
			assertKinesisAdapterUsesPlatformExecutors(binder);
		});

		this.contextRunner.withPropertyValues("spring.threads.virtual.enabled=true",
				"spring.cloud.stream.kinesis.binder.kpl-kcl-enabled=true").run(context -> {
					assertThat(context).hasNotFailed();
					KinesisMessageChannelBinder binder = context.getBean(KinesisMessageChannelBinder.class);
					assertKclAdapterUsesPlatformExecutor(binder);
				});
	}

	@Test
	@EnabledForJreRange(min = JRE.JAVA_21)
	void withVirtualThreadsEnabledAndBinderVirtualThreadsDisabledKeepsDefaultExecutors() {
		this.contextRunner.withPropertyValues("spring.threads.virtual.enabled=true",
				"spring.cloud.stream.kinesis.binder.virtual-threads-enabled=false").run(context -> {
					assertThat(context).hasNotFailed();
					KinesisMessageChannelBinder binder = context.getBean(KinesisMessageChannelBinder.class);
					assertKinesisAdapterUsesPlatformExecutors(binder);
				});

		this.contextRunner.withPropertyValues("spring.threads.virtual.enabled=true",
				"spring.cloud.stream.kinesis.binder.virtual-threads-enabled=false",
				"spring.cloud.stream.kinesis.binder.kpl-kcl-enabled=true").run(context -> {
					assertThat(context).hasNotFailed();
					KinesisMessageChannelBinder binder = context.getBean(KinesisMessageChannelBinder.class);
					assertKclAdapterUsesPlatformExecutor(binder);
				});
	}

	@Test
	void withVirtualThreadsDisabled() {
		this.contextRunner.withPropertyValues("spring.threads.virtual.enabled=false").run(context -> {
			assertThat(context).hasNotFailed();
			KinesisMessageChannelBinder binder = context.getBean(KinesisMessageChannelBinder.class);
			assertKinesisAdapterUsesPlatformExecutors(binder);
		});
	}

	private static KinesisMessageDrivenChannelAdapter createKinesisAdapter(KinesisMessageChannelBinder binder) {
		KinesisMessageDrivenChannelAdapter adapter = (KinesisMessageDrivenChannelAdapter) binder.createConsumerEndpoint(
				new KinesisConsumerDestination("test-stream", List.of()), "test-group",
				new ExtendedConsumerProperties<>(new KinesisConsumerProperties()));
		adapter.afterPropertiesSet();
		return adapter;
	}

	private static KclMessageDrivenChannelAdapter createKclAdapter(KinesisMessageChannelBinder binder) {
		KclMessageDrivenChannelAdapter adapter = (KclMessageDrivenChannelAdapter) binder.createConsumerEndpoint(
				new KinesisConsumerDestination("test-stream", List.of()), "test-group",
				new ExtendedConsumerProperties<>(new KinesisConsumerProperties()));
		adapter.afterPropertiesSet();
		return adapter;
	}

	private static void assertKinesisAdapterUsesPlatformExecutors(KinesisMessageChannelBinder binder) {
		KinesisMessageDrivenChannelAdapter adapter = createKinesisAdapter(binder);
		try {
			Object consumerExecutor = TestUtils.getPropertyValue(adapter, "consumerExecutor");
			Object dispatcherExecutor = TestUtils.getPropertyValue(adapter, "dispatcherExecutor");

			assertThat(consumerExecutor).isInstanceOf(ExecutorService.class);
			assertThat(dispatcherExecutor).isInstanceOf(ExecutorService.class);

			assertExecutesOnPlatformThread((ExecutorService) consumerExecutor);
			assertExecutesOnPlatformThread((ExecutorService) dispatcherExecutor);
		}
		finally {
			adapter.destroy();
		}
	}

	private static void assertKclAdapterUsesPlatformExecutor(KinesisMessageChannelBinder binder) {
		KclMessageDrivenChannelAdapter adapter = createKclAdapter(binder);
		Object executor = TestUtils.getPropertyValue(adapter, "executor");
		assertThat(executor).isInstanceOf(SimpleAsyncTaskExecutor.class);
		assertExecutesOnPlatformThread((SimpleAsyncTaskExecutor) executor);
	}

	private static void assertExecutesOnVirtualThread(AsyncTaskExecutor executor, String expectedNamePrefix) {
		try {
			executor.submit(() -> {
				assertThat(isVirtualThread(Thread.currentThread())).isTrue();
				assertThat(Thread.currentThread().getName()).startsWith(expectedNamePrefix);
			}).get();
		}
		catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	private static void assertExecutesOnPlatformThread(ExecutorService executor) {
		try {
			executor.submit(() -> assertThat(isVirtualThread(Thread.currentThread())).isFalse()).get();
		}
		catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	private static void assertExecutesOnPlatformThread(AsyncTaskExecutor executor) {
		try {
			executor.submit(() -> assertThat(isVirtualThread(Thread.currentThread())).isFalse()).get();
		}
		catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	private static boolean isVirtualThread(Thread thread) {
		try {
			return (boolean) Thread.class.getMethod("isVirtual").invoke(thread);
		}
		catch (NoSuchMethodException e) {
			return false;
		}
		catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	@Configuration(proxyBeanMethods = false)
	@EnableIntegration
	static class MockAwsConfiguration {

		@Bean
		KinesisAsyncClient amazonKinesis() {
			return mock(KinesisAsyncClient.class);
		}

		@Bean
		DynamoDbAsyncClient dynamoDB() {
			return mock(DynamoDbAsyncClient.class);
		}

		@Bean
		DynamoDbStreamsClient dynamoDBStreams() {
			return mock(DynamoDbStreamsClient.class);
		}

		@Bean
		CloudWatchAsyncClient cloudWatch() {
			return mock(CloudWatchAsyncClient.class);
		}

		@Bean
		KinesisProducerConfiguration kinesisProducerConfiguration() {
			return mock(KinesisProducerConfiguration.class);
		}

		@Bean
		ConcurrentMetadataStore kinesisCheckpointStore() {
			return new SimpleMetadataStore();
		}

		@Bean
		LockRegistry<?> dynamoDBLockRegistry() {
			return new DefaultLockRegistry();
		}

		@Bean
		ObservationRegistry observationRegistry() {
			return ObservationRegistry.NOOP;
		}

	}

}
