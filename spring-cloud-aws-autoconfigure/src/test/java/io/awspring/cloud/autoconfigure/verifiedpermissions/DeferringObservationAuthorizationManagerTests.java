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
package io.awspring.cloud.autoconfigure.verifiedpermissions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import org.aopalliance.intercept.MethodInvocation;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.authorization.method.MethodAuthorizationDeniedHandler;
import org.springframework.security.core.Authentication;

class DeferringObservationAuthorizationManagerTests {

	private final MethodInvocation invocation = mock(MethodInvocation.class);

	private final Supplier<Authentication> alice = () -> new TestingAuthenticationToken("alice", "pw");

	@Test
	@SuppressWarnings("unchecked")
	void doesNotLookUpTheRegistryWhenItIsCreated() {
		ObjectProvider<ObservationRegistry> registry = mock(ObjectProvider.class);

		new DeferringObservationAuthorizationManager<>(registry, new StubManager());

		verifyNoInteractions(registry);
	}

	@Test
	void recordsAnObservationWithTheRegistryFoundOnFirstUse() {
		ObservationRegistry registry = ObservationRegistry.create();
		List<String> started = new CopyOnWriteArrayList<>();
		registry.observationConfig().observationHandler(new ObservationHandler<>() {
			@Override
			public void onStart(Observation.Context context) {
				started.add(context.getName());
			}

			@Override
			public boolean supportsContext(Observation.Context context) {
				return true;
			}
		});
		StubManager manager = new StubManager();
		DeferringObservationAuthorizationManager<MethodInvocation> deferring = new DeferringObservationAuthorizationManager<>(
				provider(registry), manager);

		AuthorizationResult result = deferring.authorize(alice, invocation);

		assertThat(result.isGranted()).isTrue();
		assertThat(manager.calls).isEqualTo(1);
		assertThat(started).containsExactly("spring.security.authorizations");
	}

	@Test
	void callsTheManagerDirectlyWithoutARegistryAndForwardsDenialHandling() {
		StubManager manager = new StubManager();
		DeferringObservationAuthorizationManager<MethodInvocation> deferring = new DeferringObservationAuthorizationManager<>(
				new StaticListableBeanFactory().getBeanProvider(ObservationRegistry.class), manager);

		assertThat(deferring.authorize(alice, invocation).isGranted()).isTrue();
		assertThat(deferring.handleDeniedInvocation(invocation, new AuthorizationDecision(false))).isEqualTo("handled");
		assertThat(manager.calls).isEqualTo(1);
	}

	private static ObjectProvider<ObservationRegistry> provider(ObservationRegistry registry) {
		return new StaticListableBeanFactory(Map.of("observationRegistry", registry))
				.getBeanProvider(ObservationRegistry.class);
	}

	static final class StubManager implements AuthorizationManager<MethodInvocation>, MethodAuthorizationDeniedHandler {

		int calls;

		@Override
		public AuthorizationResult authorize(Supplier<? extends Authentication> authentication,
				MethodInvocation invocation) {
			calls++;
			return new AuthorizationDecision(true);
		}

		@Override
		public Object handleDeniedInvocation(MethodInvocation methodInvocation, AuthorizationResult result) {
			return "handled";
		}
	}
}
