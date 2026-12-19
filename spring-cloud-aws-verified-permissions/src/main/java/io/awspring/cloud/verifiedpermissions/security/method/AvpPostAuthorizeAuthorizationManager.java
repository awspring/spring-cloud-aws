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
package io.awspring.cloud.verifiedpermissions.security.method;

import io.awspring.cloud.verifiedpermissions.security.AvpAuthorizationResult;
import io.awspring.cloud.verifiedpermissions.security.VerifiedPermissionsAuthorizer;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;
import org.aopalliance.aop.Advice;
import org.aopalliance.intercept.MethodInvocation;
import org.jspecify.annotations.Nullable;
import org.springframework.aop.Pointcut;
import org.springframework.context.ApplicationContext;
import org.springframework.core.ReactiveAdapterRegistry;
import org.springframework.security.access.expression.method.MethodSecurityExpressionHandler;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.authorization.method.AuthorizationAdvisor;
import org.springframework.security.authorization.method.AuthorizationInterceptorsOrder;
import org.springframework.security.authorization.method.AuthorizationManagerAfterMethodInterceptor;
import org.springframework.security.authorization.method.HandleAuthorizationDenied;
import org.springframework.security.authorization.method.MethodAuthorizationDeniedHandler;
import org.springframework.security.authorization.method.MethodInvocationResult;
import org.springframework.security.core.Authentication;
import org.springframework.util.Assert;

/**
 * {@link AuthorizationManager} for {@link AvpPostAuthorize} on blocking methods. A {@code null} resource is denied when
 * {@code denyNullResource} is {@code true}, the default, and abstains otherwise.
 * <p>
 * A denial is handled by the {@link HandleAuthorizationDenied} handler of the method, as for {@code @PostAuthorize}.
 * Without one, it throws {@link org.springframework.security.authorization.AuthorizationDeniedException}.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
public final class AvpPostAuthorizeAuthorizationManager
		implements AuthorizationManager<MethodInvocationResult>, MethodAuthorizationDeniedHandler {

	private static final ReactiveAdapterRegistry REACTIVE_ADAPTERS = ReactiveAdapterRegistry.getSharedInstance();

	private final Supplier<VerifiedPermissionsAuthorizer> authorizer;

	private final AvpExpressionEvaluator evaluator;

	private final boolean denyNullResource;

	private final AvpDeniedHandlers deniedHandlers = new AvpDeniedHandlers();

	public AvpPostAuthorizeAuthorizationManager(Supplier<VerifiedPermissionsAuthorizer> authorizer,
			Supplier<MethodSecurityExpressionHandler> expressionHandler) {
		this(authorizer, expressionHandler, true);
	}

	public AvpPostAuthorizeAuthorizationManager(Supplier<VerifiedPermissionsAuthorizer> authorizer,
			Supplier<MethodSecurityExpressionHandler> expressionHandler, boolean denyNullResource) {
		Assert.notNull(authorizer, "authorizer must not be null");
		Assert.notNull(expressionHandler, "expressionHandler must not be null");
		this.authorizer = authorizer;
		this.evaluator = new AvpExpressionEvaluator(expressionHandler);
		this.denyNullResource = denyNullResource;
	}

	/**
	 * Looks up {@link HandleAuthorizationDenied} handlers as beans of the given context, as Spring Security does for
	 * {@code @PostAuthorize}. Without a context, a handler is created with its no-argument constructor.
	 * @param context the application context
	 */
	public void setApplicationContext(ApplicationContext context) {
		Assert.notNull(context, "context must not be null");
		this.deniedHandlers.setApplicationContext(context);
	}

	/**
	 * Wraps a manager for {@link AvpPostAuthorize} in the method interceptor that runs right after Spring Security's
	 * {@code @PostAuthorize}. Publish it from a {@code static} {@code @Bean} method with
	 * {@code @Role(BeanDefinition.ROLE_INFRASTRUCTURE)}; the auto-configuration does this for you.
	 */
	public static AuthorizationManagerAfterMethodInterceptor interceptor(
			AuthorizationManager<MethodInvocationResult> manager) {
		return AvpMethodSecurityAdvisors.postAuthorize(manager);
	}

	@Override
	@Nullable
	public AuthorizationResult authorize(Supplier<? extends @Nullable Authentication> authentication,
			MethodInvocationResult result) {
		AvpExpressionEvaluator.Attributes attributes = evaluator.authorizationAttributes(result.getMethodInvocation(),
				AvpPostAuthorize.class);
		if (attributes == null) {
			return null;
		}
		rejectAsynchronousReturn(result);
		AvpExpressionEvaluator.Evaluation evaluation = evaluator.evaluateAfter(attributes, authentication,
				result.getMethodInvocation(), result.getResult());
		if (evaluation instanceof AvpExpressionEvaluator.Resolved resolved) {
			return authorizer.get().authorize(authentication.get(), resolved.query());
		}
		if (evaluation instanceof AvpExpressionEvaluator.NullResource nullResource) {
			return denyNullResource
					? AvpAuthorizationResult.denied(nullResource.action(), null, "post-authorization resource is null")
					: null;
		}
		throw new IllegalStateException("Unsupported AVP evaluation " + evaluation);
	}

	@Override
	@Nullable
	public Object handleDeniedInvocation(MethodInvocation invocation, AuthorizationResult result) {
		return deniedHandlers.handler(invocation).handleDeniedInvocation(invocation, result);
	}

	@Override
	@Nullable
	public Object handleDeniedInvocationResult(MethodInvocationResult invocationResult, AuthorizationResult result) {
		return deniedHandlers.handler(invocationResult.getMethodInvocation())
				.handleDeniedInvocationResult(invocationResult, result);
	}

	private static void rejectAsynchronousReturn(MethodInvocationResult result) {
		Class<?> declaredType = result.getMethodInvocation().getMethod().getReturnType();
		Object value = result.getResult();
		if (isAsynchronous(declaredType)
				|| value != null && (value instanceof CompletionStage<?> || isAsynchronous(value.getClass()))) {
			throw asynchronousReturn(result.getMethodInvocation());
		}
	}

	private static boolean isAsynchronous(Class<?> type) {
		return CompletionStage.class.isAssignableFrom(type) || REACTIVE_ADAPTERS.getAdapter(type) != null;
	}

	private static IllegalStateException asynchronousReturn(MethodInvocation invocation) {
		return new IllegalStateException("@AvpPostAuthorize supports blocking return values only, got "
				+ invocation.getMethod().getReturnType().getName() + " on " + invocation.getMethod());
	}

	/**
	 * Returns an advisor that rejects an {@link AvpPostAuthorize} method whose declared return type is a
	 * {@code CompletionStage} or a reactive type before the method runs, so that its side effects do not happen.
	 * Without it, such a method is rejected only after it returned. A method declared to return {@code Object} that
	 * returns such a value is still rejected after it returned. Publish it from a {@code static} {@code @Bean} method
	 * with {@code @Role(BeanDefinition.ROLE_INFRASTRUCTURE)}, next to {@link #interceptor}; the auto-configuration does
	 * this for you.
	 * @return the advisor
	 */
	public AuthorizationAdvisor asynchronousReturnCheck() {
		return new AsynchronousReturnCheck();
	}

	/**
	 * Checks the declared return type of an {@link AvpPostAuthorize} method before it runs.
	 */
	private final class AsynchronousReturnCheck implements AuthorizationAdvisor {

		private final Pointcut pointcut = AvpMethodSecurityAdvisors.pointcut(AvpPostAuthorize.class);

		@Override
		@Nullable
		public Object invoke(MethodInvocation invocation) throws Throwable {
			if (isAsynchronous(invocation.getMethod().getReturnType())
					&& evaluator.authorizationAttributes(invocation, AvpPostAuthorize.class) != null) {
				throw asynchronousReturn(invocation);
			}
			return invocation.proceed();
		}

		@Override
		public int getOrder() {
			// Runs before the method like every advisor; outside the post-authorization interceptor.
			return AuthorizationInterceptorsOrder.POST_AUTHORIZE.getOrder() - 2;
		}

		@Override
		public Pointcut getPointcut() {
			return pointcut;
		}

		@Override
		public Advice getAdvice() {
			return this;
		}

		@Override
		public boolean isPerInstance() {
			return true;
		}
	}
}
