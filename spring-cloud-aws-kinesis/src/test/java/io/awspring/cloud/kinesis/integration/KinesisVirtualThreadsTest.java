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
package io.awspring.cloud.kinesis.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledForJreRange;
import org.junit.jupiter.api.condition.JRE;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.serializer.support.SerializingConverter;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.integration.channel.DirectChannel;
import org.springframework.integration.test.util.TestUtils;
import org.springframework.mock.env.MockEnvironment;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.cloudwatch.CloudWatchAsyncClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbAsyncClient;
import software.amazon.awssdk.services.kinesis.KinesisAsyncClient;
import software.amazon.awssdk.services.kinesis.model.GetRecordsRequest;
import software.amazon.awssdk.services.kinesis.model.GetRecordsResponse;
import software.amazon.awssdk.services.kinesis.model.GetShardIteratorRequest;
import software.amazon.awssdk.services.kinesis.model.GetShardIteratorResponse;
import software.amazon.awssdk.services.kinesis.model.ListShardsRequest;
import software.amazon.awssdk.services.kinesis.model.ListShardsResponse;
import software.amazon.awssdk.services.kinesis.model.Record;
import software.amazon.awssdk.services.kinesis.model.Shard;

class KinesisVirtualThreadsTest {

	@Test
	@EnabledForJreRange(min = JRE.JAVA_21)
	void kinesisAdapterVirtualThreadsEnabled() {
		KinesisMessageDrivenChannelAdapter adapter = createKinesisAdapter("true", true);
		try {
			Object consumerExecutor = TestUtils.getPropertyValue(adapter, "consumerExecutor");
			Object dispatcherExecutor = TestUtils.getPropertyValue(adapter, "dispatcherExecutor");

			assertThat(consumerExecutor).isInstanceOf(SimpleAsyncTaskExecutor.class);
			assertThat(dispatcherExecutor).isInstanceOf(SimpleAsyncTaskExecutor.class);

			assertExecutesOnVirtualThread((AsyncTaskExecutor) consumerExecutor, "vt-adapter-kinesis-consumer-");
			assertExecutesOnVirtualThread((AsyncTaskExecutor) dispatcherExecutor, "vt-adapter-kinesis-dispatcher-");
		}
		finally {
			adapter.destroy();
		}
	}

	@Test
	@EnabledForJreRange(min = JRE.JAVA_21)
	void kinesisAdapterRunsMessageDispatchOnVirtualThreads() {
		GenericApplicationContext context = createContext("true");

		KinesisAsyncClient client = mock(KinesisAsyncClient.class);
		given(client.listShards(any(ListShardsRequest.class)))
				.willReturn(CompletableFuture.completedFuture(ListShardsResponse.builder()
						.shards(Shard.builder().shardId("shardId-000000000000").sequenceNumberRange(range -> {
						}).build()).build()));
		given(client.getShardIterator(any(GetShardIteratorRequest.class))).willReturn(
				CompletableFuture.completedFuture(GetShardIteratorResponse.builder().shardIterator("iter-1").build()));

		byte[] payload = new SerializingConverter().convert("hello-virtual-threads");
		given(client.getRecords(any(GetRecordsRequest.class)))
				.willReturn(CompletableFuture.completedFuture(GetRecordsResponse.builder()
						.records(Record.builder().data(SdkBytes.fromByteArray(payload)).sequenceNumber("1")
								.partitionKey("pk").build())
						.nextShardIterator("iter-2").build()))
				.willReturn(CompletableFuture
						.completedFuture(GetRecordsResponse.builder().nextShardIterator("iter-2").build()));

		DirectChannel outputChannel = new DirectChannel();
		CompletableFuture<Thread> handlerThread = new CompletableFuture<>();
		outputChannel.subscribe(message -> handlerThread.complete(Thread.currentThread()));

		KinesisMessageDrivenChannelAdapter adapter = new KinesisMessageDrivenChannelAdapter(client, "stream1");
		adapter.setBeanName("vt-adapter");
		adapter.setApplicationContext(context);
		adapter.setBeanFactory(context.getBeanFactory());
		adapter.setOutputChannel(outputChannel);
		adapter.setIdleBetweenPolls(250);
		adapter.setConsumerBackoff(1000);
		adapter.afterPropertiesSet();
		adapter.start();

		try {
			assertThat(handlerThread).succeedsWithin(Duration.ofSeconds(10)).satisfies(thread -> {
				assertThat(isVirtualThread(thread)).isTrue();
				assertThat(thread.getName()).startsWith("vt-adapter-kinesis-consumer-");
			});
		}
		finally {
			adapter.stop();
			adapter.destroy();
			context.close();
		}
	}

	@Test
	@EnabledForJreRange(max = JRE.JAVA_20)
	void kinesisAdapterVirtualThreadsEnabledOnUnsupportedJavaVersionFallsBackToDefaultExecutors() {
		KinesisMessageDrivenChannelAdapter adapter = createKinesisAdapter("true", true);
		try {
			assertKinesisAdapterUsesPlatformExecutors(adapter);
		}
		finally {
			adapter.destroy();
		}
	}

	@Test
	@EnabledForJreRange(min = JRE.JAVA_21)
	void kinesisAdapterVirtualThreadsEnabledAndAdapterVirtualThreadsDisabledKeepsDefaultExecutors() {
		KinesisMessageDrivenChannelAdapter adapter = createKinesisAdapter("true", false);
		try {
			assertKinesisAdapterUsesPlatformExecutors(adapter);
		}
		finally {
			adapter.destroy();
		}
	}

	@Test
	void kinesisAdapterVirtualThreadsDisabled() {
		KinesisMessageDrivenChannelAdapter adapter = createKinesisAdapter("false", true);
		try {
			assertKinesisAdapterUsesPlatformExecutors(adapter);
		}
		finally {
			adapter.destroy();
		}
	}

	@Test
	@EnabledForJreRange(min = JRE.JAVA_21)
	void kclAdapterVirtualThreadsEnabled() {
		KclMessageDrivenChannelAdapter adapter = createKclAdapter("true", true);

		Object executor = TestUtils.getPropertyValue(adapter, "executor");
		assertThat(executor).isInstanceOf(SimpleAsyncTaskExecutor.class);
		assertExecutesOnVirtualThread((SimpleAsyncTaskExecutor) executor, "vt-kcl-adapter-kcl-");
	}

	@Test
	@EnabledForJreRange(max = JRE.JAVA_20)
	void kclAdapterVirtualThreadsEnabledOnUnsupportedJavaVersionFallsBackToDefaultExecutors() {
		KclMessageDrivenChannelAdapter adapter = createKclAdapter("true", true);
		assertKclAdapterUsesPlatformExecutor(adapter);
	}

	@Test
	@EnabledForJreRange(min = JRE.JAVA_21)
	void kclAdapterVirtualThreadsEnabledAndAdapterVirtualThreadsDisabledKeepsDefaultExecutors() {
		KclMessageDrivenChannelAdapter adapter = createKclAdapter("true", false);
		assertKclAdapterUsesPlatformExecutor(adapter);
	}

	@Test
	void kclAdapterVirtualThreadsDisabled() {
		KclMessageDrivenChannelAdapter adapter = createKclAdapter("false", true);
		assertKclAdapterUsesPlatformExecutor(adapter);
	}

	@Test
	@EnabledForJreRange(min = JRE.JAVA_21)
	void kclAdapterExplicitExecutorIsNotOverridden() {
		GenericApplicationContext context = createContext("true");
		SimpleAsyncTaskExecutor customExecutor = new SimpleAsyncTaskExecutor("custom-kcl-");

		KinesisAsyncClient client = mock(KinesisAsyncClient.class);
		CloudWatchAsyncClient cloudWatch = mock(CloudWatchAsyncClient.class);
		DynamoDbAsyncClient dynamoDb = mock(DynamoDbAsyncClient.class);
		KclMessageDrivenChannelAdapter adapter = new KclMessageDrivenChannelAdapter(client, cloudWatch, dynamoDb,
				"stream1");
		adapter.setExecutor(customExecutor);
		adapter.setApplicationContext(context);
		adapter.setBeanFactory(context.getBeanFactory());
		adapter.afterPropertiesSet();

		Object executor = TestUtils.getPropertyValue(adapter, "executor");
		assertThat(executor).isSameAs(customExecutor);
		assertExecutesOnPlatformThread(customExecutor);
	}

	private static GenericApplicationContext createContext(String virtualThreadsEnabled) {
		GenericApplicationContext context = new GenericApplicationContext();
		MockEnvironment env = new MockEnvironment();
		env.setProperty("spring.threads.virtual.enabled", virtualThreadsEnabled);
		context.setEnvironment(env);
		context.refresh();
		return context;
	}

	private static KinesisMessageDrivenChannelAdapter createKinesisAdapter(String propertyValue,
			boolean adapterVirtualThreadsEnabled) {
		GenericApplicationContext context = createContext(propertyValue);
		KinesisAsyncClient client = mock(KinesisAsyncClient.class);
		KinesisMessageDrivenChannelAdapter adapter = new KinesisMessageDrivenChannelAdapter(client, "stream1");
		adapter.setBeanName("vt-adapter");
		adapter.setVirtualThreadsEnabled(adapterVirtualThreadsEnabled);
		adapter.setApplicationContext(context);
		adapter.setBeanFactory(context.getBeanFactory());
		adapter.afterPropertiesSet();
		return adapter;
	}

	private static KclMessageDrivenChannelAdapter createKclAdapter(String propertyValue,
			boolean adapterVirtualThreadsEnabled) {
		GenericApplicationContext context = createContext(propertyValue);
		KinesisAsyncClient client = mock(KinesisAsyncClient.class);
		CloudWatchAsyncClient cloudWatch = mock(CloudWatchAsyncClient.class);
		DynamoDbAsyncClient dynamoDb = mock(DynamoDbAsyncClient.class);
		KclMessageDrivenChannelAdapter adapter = new KclMessageDrivenChannelAdapter(client, cloudWatch, dynamoDb,
				"stream1");
		adapter.setBeanName("vt-kcl-adapter");
		adapter.setVirtualThreadsEnabled(adapterVirtualThreadsEnabled);
		adapter.setApplicationContext(context);
		adapter.setBeanFactory(context.getBeanFactory());
		adapter.afterPropertiesSet();
		return adapter;
	}

	private static void assertKinesisAdapterUsesPlatformExecutors(KinesisMessageDrivenChannelAdapter adapter) {
		Object consumerExecutor = TestUtils.getPropertyValue(adapter, "consumerExecutor");
		Object dispatcherExecutor = TestUtils.getPropertyValue(adapter, "dispatcherExecutor");

		assertThat(consumerExecutor).isInstanceOf(ExecutorService.class);
		assertThat(dispatcherExecutor).isInstanceOf(ExecutorService.class);

		assertExecutesOnPlatformThread((ExecutorService) consumerExecutor);
		assertExecutesOnPlatformThread((ExecutorService) dispatcherExecutor);
	}

	private static void assertKclAdapterUsesPlatformExecutor(KclMessageDrivenChannelAdapter adapter) {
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
			executor.submit(() -> {
				assertThat(isVirtualThread(Thread.currentThread())).isFalse();
			}).get();
		}
		catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	private static void assertExecutesOnPlatformThread(AsyncTaskExecutor executor) {
		try {
			executor.submit(() -> {
				assertThat(isVirtualThread(Thread.currentThread())).isFalse();
			}).get();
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

}
