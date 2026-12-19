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

import io.micrometer.observation.ObservationRegistry;
import java.util.function.Supplier;
import org.aopalliance.intercept.MethodInvocation;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.authorization.ObservationAuthorizationManager;
import org.springframework.security.authorization.method.MethodAuthorizationDeniedHandler;
import org.springframework.security.authorization.method.MethodInvocationResult;
import org.springframework.security.core.Authentication;
import org.springframework.util.Assert;
import org.springframework.util.function.SingletonSupplier;

/**
 * Wraps an AVP authorization manager in an {@link ObservationAuthorizationManager} on first use.
 * <p>
 * The method-security advisors are created while the bean post-processors are still being registered. Looking up the
 * {@link ObservationRegistry} then would create it before Spring Boot's post-processor configures it, and the
 * application would lose its observation handlers. Spring Security defers the lookup for the same reason.
 *
 * @param <T> the secured object type
 * @author Matej Nedic
 * @since 4.3.0
 */
final class DeferringObservationAuthorizationManager<T>
		implements AuthorizationManager<T>, MethodAuthorizationDeniedHandler {

	private final Supplier<AuthorizationManager<T>> delegate;

	private final MethodAuthorizationDeniedHandler deniedHandler;

	/**
	 * @param registry provider of the observation registry, read on the first authorization
	 * @param manager the AVP manager; it must also handle denied invocations
	 */
	<M extends AuthorizationManager<T> & MethodAuthorizationDeniedHandler> DeferringObservationAuthorizationManager(
			ObjectProvider<ObservationRegistry> registry, M manager) {
		Assert.notNull(registry, "registry must not be null");
		Assert.notNull(manager, "manager must not be null");
		this.deniedHandler = manager;
		this.delegate = SingletonSupplier.of(() -> {
			ObservationRegistry observationRegistry = registry.getIfUnique(() -> ObservationRegistry.NOOP);
			return observationRegistry.isNoop() ? manager
					: new ObservationAuthorizationManager<>(observationRegistry, manager);
		});
	}

	@Override
	@Nullable
	public AuthorizationResult authorize(Supplier<? extends @Nullable Authentication> authentication, T object) {
		return this.delegate.get().authorize(authentication, object);
	}

	@Override
	@Nullable
	public Object handleDeniedInvocation(MethodInvocation invocation, AuthorizationResult result) {
		return this.deniedHandler.handleDeniedInvocation(invocation, result);
	}

	@Override
	@Nullable
	public Object handleDeniedInvocationResult(MethodInvocationResult invocationResult, AuthorizationResult result) {
		return this.deniedHandler.handleDeniedInvocationResult(invocationResult, result);
	}
}
