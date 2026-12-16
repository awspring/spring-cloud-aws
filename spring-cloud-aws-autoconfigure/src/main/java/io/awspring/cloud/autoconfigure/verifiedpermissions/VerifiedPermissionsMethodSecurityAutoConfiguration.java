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

import io.awspring.cloud.verifiedpermissions.security.VerifiedPermissionsAuthorizer;
import io.awspring.cloud.verifiedpermissions.security.method.AvpPostAuthorizeAuthorizationManager;
import io.awspring.cloud.verifiedpermissions.security.method.AvpPostFilterMethodInterceptor;
import io.awspring.cloud.verifiedpermissions.security.method.AvpPreAuthorizeAuthorizationManager;
import io.micrometer.observation.ObservationRegistry;
import java.util.function.Supplier;
import org.aopalliance.intercept.MethodInvocation;
import org.springframework.aop.Advisor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Role;
import org.springframework.security.access.expression.method.DefaultMethodSecurityExpressionHandler;
import org.springframework.security.access.expression.method.MethodSecurityExpressionHandler;
import org.springframework.security.authorization.AuthorizationEventPublisher;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.ObservationAuthorizationManager;
import org.springframework.security.authorization.SpringAuthorizationEventPublisher;
import org.springframework.security.authorization.method.AuthorizationAdvisor;
import org.springframework.security.authorization.method.AuthorizationInterceptorsOrder;
import org.springframework.security.authorization.method.AuthorizationManagerAfterMethodInterceptor;
import org.springframework.security.authorization.method.AuthorizationManagerBeforeMethodInterceptor;
import org.springframework.security.authorization.method.MethodInvocationResult;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.util.function.SingletonSupplier;

/**
 * Spring Security method-security integration for Amazon Verified Permissions.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
@AutoConfiguration(after = { VerifiedPermissionsAutoConfiguration.class,
		VerifiedPermissionsSecurityAutoConfiguration.class })
@ConditionalOnClass(name = {
		"io.awspring.cloud.verifiedpermissions.security.method.AvpPreAuthorizeAuthorizationManager",
		"org.springframework.security.authorization.AuthorizationManager",
		"org.springframework.security.access.expression.method.MethodSecurityExpressionHandler",
		"org.springframework.security.access.expression.method.DefaultMethodSecurityExpressionHandler",
		"org.springframework.security.core.context.SecurityContextHolderStrategy", "org.springframework.aop.Advisor",
		"org.aopalliance.intercept.MethodInvocation" })
@ConditionalOnBooleanProperty(prefix = VerifiedPermissionsProperties.PREFIX, name = { "enabled",
		"method-security.enabled" }, matchIfMissing = true)
public class VerifiedPermissionsMethodSecurityAutoConfiguration {

	private static final String PRE_AUTHORIZE_ADVISOR = "preAuthorizeAuthorizationMethodInterceptor";

	private static final String POST_AUTHORIZE_ADVISOR = "postAuthorizeAuthorizationMethodInterceptor";

	private static final String POST_FILTER_ADVISOR = "postFilterAuthorizationMethodInterceptor";

	@Bean
	@Role(BeanDefinition.ROLE_INFRASTRUCTURE)
	static Advisor avpPreAuthorizeAdvisor(ObjectProvider<VerifiedPermissionsAuthorizer> authorizer,
			ObjectProvider<MethodSecurityExpressionHandler> handlers,
			ObjectProvider<ObservationRegistry> observationRegistry,
			ObjectProvider<AuthorizationEventPublisher> eventPublisher,
			ObjectProvider<SecurityContextHolderStrategy> securityContextHolderStrategy, ApplicationContext context) {
		AuthorizationManager<MethodInvocation> manager = new AvpPreAuthorizeAuthorizationManager(
				SingletonSupplier.of(authorizer::getObject), expressionHandler(handlers, context));
		ObservationRegistry registry = observationRegistry.getIfAvailable(() -> ObservationRegistry.NOOP);
		manager = new ObservationAuthorizationManager<>(registry, manager);
		AuthorizationManagerBeforeMethodInterceptor interceptor = AvpPreAuthorizeAuthorizationManager
				.interceptor(manager);
		interceptor.setOrder(
				advisorOrder(context, PRE_AUTHORIZE_ADVISOR, AuthorizationInterceptorsOrder.PRE_AUTHORIZE) + 1);
		securityContextHolderStrategy.ifAvailable(interceptor::setSecurityContextHolderStrategy);
		interceptor.setAuthorizationEventPublisher(
				eventPublisher.getIfAvailable(() -> new SpringAuthorizationEventPublisher(context)));
		return interceptor;
	}

	@Bean
	@Role(BeanDefinition.ROLE_INFRASTRUCTURE)
	static Advisor avpPostAuthorizeAdvisor(ObjectProvider<VerifiedPermissionsAuthorizer> authorizer,
			ObjectProvider<MethodSecurityExpressionHandler> handlers,
			ObjectProvider<ObservationRegistry> observationRegistry,
			ObjectProvider<AuthorizationEventPublisher> eventPublisher,
			ObjectProvider<SecurityContextHolderStrategy> securityContextHolderStrategy,
			VerifiedPermissionsProperties properties, ApplicationContext context) {
		AuthorizationManager<MethodInvocationResult> manager = new AvpPostAuthorizeAuthorizationManager(
				SingletonSupplier.of(authorizer::getObject), expressionHandler(handlers, context),
				properties.getMethodSecurity().isDenyNullPostResource());
		ObservationRegistry registry = observationRegistry.getIfAvailable(() -> ObservationRegistry.NOOP);
		manager = new ObservationAuthorizationManager<>(registry, manager);
		AuthorizationManagerAfterMethodInterceptor interceptor = AvpPostAuthorizeAuthorizationManager
				.interceptor(manager);
		interceptor.setOrder(
				advisorOrder(context, POST_AUTHORIZE_ADVISOR, AuthorizationInterceptorsOrder.POST_AUTHORIZE) - 1);
		securityContextHolderStrategy.ifAvailable(interceptor::setSecurityContextHolderStrategy);
		interceptor.setAuthorizationEventPublisher(
				eventPublisher.getIfAvailable(() -> new SpringAuthorizationEventPublisher(context)));
		return interceptor;
	}

	@Bean
	@Role(BeanDefinition.ROLE_INFRASTRUCTURE)
	static Advisor avpPostFilterAdvisor(ObjectProvider<VerifiedPermissionsAuthorizer> authorizer,
			ObjectProvider<MethodSecurityExpressionHandler> handlers,
			ObjectProvider<ObservationRegistry> observationRegistry,
			ObjectProvider<AuthorizationEventPublisher> eventPublisher,
			ObjectProvider<SecurityContextHolderStrategy> securityContextHolderStrategy, ApplicationContext context) {
		AvpPostFilterMethodInterceptor interceptor = new AvpPostFilterMethodInterceptor(
				SingletonSupplier.of(authorizer::getObject), expressionHandler(handlers, context));
		interceptor
				.setOrder(advisorOrder(context, POST_FILTER_ADVISOR, AuthorizationInterceptorsOrder.POST_FILTER) - 1);
		securityContextHolderStrategy.ifAvailable(interceptor::setSecurityContextHolderStrategy);
		interceptor.setObservationRegistry(observationRegistry.getIfAvailable(() -> ObservationRegistry.NOOP));
		interceptor.setAuthorizationEventPublisher(
				eventPublisher.getIfAvailable(() -> new SpringAuthorizationEventPublisher(context)));
		return interceptor;
	}

	private static int advisorOrder(ApplicationContext context, String advisorBeanName,
			AuthorizationInterceptorsOrder fallback) {
		return context.containsBean(advisorBeanName)
				? context.getBean(advisorBeanName, AuthorizationAdvisor.class).getOrder()
				: fallback.getOrder();
	}

	static Supplier<MethodSecurityExpressionHandler> expressionHandler(
			ObjectProvider<MethodSecurityExpressionHandler> expressionHandler, ApplicationContext context) {
		return SingletonSupplier.of(() -> expressionHandler.getIfAvailable(() -> {
			DefaultMethodSecurityExpressionHandler handler = new DefaultMethodSecurityExpressionHandler();
			handler.setApplicationContext(context);
			return handler;
		}));
	}

	/**
	 * Only Spring MVC and non-web applications are supported. In a WebFlux application the interceptors would read an
	 * empty {@code SecurityContextHolder}, so fail at startup instead of running annotated methods unchecked.
	 */
	@Configuration(proxyBeanMethods = false)
	@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.REACTIVE)
	static class ReactiveApplicationConfiguration {

		@Bean
		static Object verifiedPermissionsReactiveApplicationCheck() {
			throw new IllegalStateException("Verified Permissions method security does not support reactive web"
					+ " applications. Set " + VerifiedPermissionsProperties.PREFIX
					+ ".method-security.enabled=false to disable AVP method-security advisors.");
		}
	}
}
