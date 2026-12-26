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
package io.awspring.cloud.dynamodb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.integration.support.locks.DistributedLock;
import software.amazon.awssdk.services.dynamodb.DynamoDbAsyncClient;
import software.amazon.awssdk.services.dynamodb.model.DeleteItemRequest;
import software.amazon.awssdk.services.dynamodb.model.DeleteItemResponse;
import software.amazon.awssdk.services.dynamodb.model.DescribeTableResponse;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.PutItemResponse;

/**
 * Tests for how {@link DynamoDbLockRegistry} locks behave when the current thread is interrupted.
 *
 * @author Aryan Mori
 */
class DynamoDbLockRegistryInterruptionTests {

	private final DynamoDbAsyncClient dynamoDb = mock(DynamoDbAsyncClient.class);

	private DistributedLock lock;

	@BeforeEach
	@SuppressWarnings("unchecked")
	void setUp() {
		given(this.dynamoDb.describeTable(any(Consumer.class)))
				.willReturn(CompletableFuture.completedFuture(DescribeTableResponse.builder().build()));
		DynamoDbLockRepository repository = new DynamoDbLockRepository(this.dynamoDb);
		repository.afterPropertiesSet();
		this.lock = new DynamoDbLockRegistry(repository).obtain("foo");
	}

	@Test
	void lockIsAcquiredWhenThreadIsAlreadyInterrupted() throws Exception {
		given(this.dynamoDb.putItem(any(PutItemRequest.class)))
				.willReturn(CompletableFuture.completedFuture(PutItemResponse.builder().build()));
		CompletableFuture<Boolean> interruptedAfterLock = new CompletableFuture<>();

		startThread(interruptedAfterLock, () -> {
			Thread.currentThread().interrupt();
			this.lock.lock();
			return Thread.currentThread().isInterrupted();
		});

		assertThat(interruptedAfterLock.get(10, TimeUnit.SECONDS)).isTrue();
	}

	@Test
	void lockIsAcquiredWhenThreadIsInterruptedDuringRequest() throws Exception {
		CountDownLatch requestSent = new CountDownLatch(1);
		given(this.dynamoDb.putItem(any(PutItemRequest.class))).willAnswer(invocation -> {
			requestSent.countDown();
			return new CompletableFuture<>();
		}).willReturn(CompletableFuture.completedFuture(PutItemResponse.builder().build()));
		CompletableFuture<Boolean> interruptedAfterLock = new CompletableFuture<>();

		Thread thread = startThread(interruptedAfterLock, () -> {
			this.lock.lock();
			return Thread.currentThread().isInterrupted();
		});
		assertThat(requestSent.await(10, TimeUnit.SECONDS)).isTrue();
		thread.interrupt();

		assertThat(interruptedAfterLock.get(10, TimeUnit.SECONDS)).isTrue();
		verify(this.dynamoDb, times(2)).putItem(any(PutItemRequest.class));
	}

	@Test
	void unlockWaitsForReleaseWhenThreadIsInterrupted() throws Exception {
		given(this.dynamoDb.putItem(any(PutItemRequest.class)))
				.willReturn(CompletableFuture.completedFuture(PutItemResponse.builder().build()));
		CountDownLatch deleteSent = new CountDownLatch(1);
		CompletableFuture<DeleteItemResponse> deleteResponse = new CompletableFuture<>();
		given(this.dynamoDb.deleteItem(any(DeleteItemRequest.class))).willAnswer(invocation -> {
			deleteSent.countDown();
			return deleteResponse;
		});
		CompletableFuture<Boolean> interruptedAfterUnlock = new CompletableFuture<>();

		startThread(interruptedAfterUnlock, () -> {
			this.lock.lock();
			Thread.currentThread().interrupt();
			this.lock.unlock();
			return Thread.currentThread().isInterrupted();
		});
		assertThat(deleteSent.await(10, TimeUnit.SECONDS)).isTrue();
		deleteResponse.completeOnTimeout(DeleteItemResponse.builder().build(), 200, TimeUnit.MILLISECONDS);

		assertThat(interruptedAfterUnlock.get(10, TimeUnit.SECONDS)).isTrue();
	}

	private static <T> Thread startThread(CompletableFuture<T> result, Callable<T> action) {
		Thread thread = new Thread(() -> {
			try {
				result.complete(action.call());
			}
			catch (Throwable ex) {
				result.completeExceptionally(ex);
			}
		});
		thread.setDaemon(true);
		thread.start();
		return thread;
	}

}
