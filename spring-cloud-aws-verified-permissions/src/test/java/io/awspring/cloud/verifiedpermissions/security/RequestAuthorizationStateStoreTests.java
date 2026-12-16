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
package io.awspring.cloud.verifiedpermissions.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

class RequestAuthorizationStateStoreTests {

	@AfterEach
	void clearRequest() {
		RequestContextHolder.resetRequestAttributes();
	}

	@Test
	void isolatesServletRequestStatePerStoreInstance() {
		RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
		RequestAuthorizationStateStore first = new RequestAuthorizationStateStore();
		RequestAuthorizationStateStore second = new RequestAuthorizationStateStore();

		RequestAuthorizationState firstState = first.current();
		RequestAuthorizationState secondState = second.current();

		assertThat(first.current()).isSameAs(firstState);
		assertThat(second.current()).isSameAs(secondState);
		assertThat(secondState).isNotSameAs(firstState);
	}

	@Test
	void initializesServletRequestStateOnceUnderSimultaneousFirstAccess() throws Exception {
		CyclicBarrier firstReads = new CyclicBarrier(2);
		AtomicInteger reads = new AtomicInteger();
		MockHttpServletRequest request = new MockHttpServletRequest() {
			@Override
			public Object getAttribute(String name) {
				if (name.contains("RequestAuthorizationStateStore.STATE") && reads.incrementAndGet() <= 2) {
					await(firstReads);
				}
				return super.getAttribute(name);
			}
		};
		ServletRequestAttributes attributes = new ServletRequestAttributes(request);
		RequestAuthorizationStateStore store = new RequestAuthorizationStateStore();
		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			Future<RequestAuthorizationState> first = executor.submit(() -> current(store, attributes));
			Future<RequestAuthorizationState> second = executor.submit(() -> current(store, attributes));

			assertThat(second.get(10, TimeUnit.SECONDS)).isSameAs(first.get(10, TimeUnit.SECONDS));
		}
		finally {
			executor.shutdownNow();
			assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
		}
	}

	private static RequestAuthorizationState current(RequestAuthorizationStateStore store,
			ServletRequestAttributes attributes) {
		RequestContextHolder.setRequestAttributes(attributes);
		try {
			return store.current();
		}
		finally {
			RequestContextHolder.resetRequestAttributes();
		}
	}

	private static void await(CyclicBarrier barrier) {
		try {
			barrier.await(10, TimeUnit.SECONDS);
		}
		catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}
}
