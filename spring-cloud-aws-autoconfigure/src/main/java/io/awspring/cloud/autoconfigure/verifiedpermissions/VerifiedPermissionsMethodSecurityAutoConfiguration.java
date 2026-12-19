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
import org.springframework.security.access.PermissionEvaluator;
import org.springframework.security.access.expression.method.DefaultMethodSecurityExpressionHandler;
import org.springframework.security.access.expression.method.MethodSecurityExpressionHandler;
import org.springframework.security.access.hierarchicalroles.RoleHierarchy;
import org.springframework.security.authorization.AuthorizationEventPublisher;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.method.AuthorizationInterceptorsOrder;
import org.springframework.security.authorization.method.AuthorizationManagerAfterMethodInterceptor;
import org.springframework.security.authorization.method.AuthorizationManagerBeforeMethodInterceptor;
import org.springframework.security.authorization.method.MethodInvocationResult;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.core.GrantedAuthorityDefaults;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.util.ClassUtils;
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

	private static final boolean SECURITY_CONFIG_PRESENT = ClassUtils.isPresent(
			"org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity",
			VerifiedPermissionsMethodSecurityAutoConfiguration.class.getClassLoader());

	@Bean
	@Role(BeanDefinition.ROLE_INFRASTRUCTURE)
	static Advisor avpPreAuthorizeAdvisor(ObjectProvider<MethodSecurityExpressionHandler> handlers,
			ObjectProvider<ObservationRegistry> observationRegistry,
			ObjectProvider<AuthorizationEventPublisher> eventPublisher,
			ObjectProvider<SecurityContextHolderStrategy> securityContextHolderStrategy, ApplicationContext context) {
		AvpPreAuthorizeAuthorizationManager avpManager = new AvpPreAuthorizeAuthorizationManager(authorizer(context),
				expressionHandler(handlers, context));
		avpManager.setApplicationContext(context);
		AuthorizationManager<MethodInvocation> manager = new DeferringObservationAuthorizationManager<>(
				observationRegistry, avpManager);
		AuthorizationManagerBeforeMethodInterceptor interceptor = AvpPreAuthorizeAuthorizationManager
				.interceptor(manager);
		interceptor
				.setOrder(AuthorizationInterceptorsOrder.PRE_AUTHORIZE.getOrder() + methodSecurityOffset(context) + 1);
		securityContextHolderStrategy.ifAvailable(interceptor::setSecurityContextHolderStrategy);
		eventPublisher.ifAvailable(interceptor::setAuthorizationEventPublisher);
		return interceptor;
	}

	@Bean
	@Role(BeanDefinition.ROLE_INFRASTRUCTURE)
	static Advisor avpPostAuthorizeAdvisor(ObjectProvider<MethodSecurityExpressionHandler> handlers,
			ObjectProvider<ObservationRegistry> observationRegistry,
			ObjectProvider<AuthorizationEventPublisher> eventPublisher,
			ObjectProvider<SecurityContextHolderStrategy> securityContextHolderStrategy,
			VerifiedPermissionsProperties properties, ApplicationContext context) {
		AvpPostAuthorizeAuthorizationManager avpManager = new AvpPostAuthorizeAuthorizationManager(authorizer(context),
				expressionHandler(handlers, context), properties.getMethodSecurity().isDenyNullPostResource());
		avpManager.setApplicationContext(context);
		AuthorizationManager<MethodInvocationResult> manager = new DeferringObservationAuthorizationManager<>(
				observationRegistry, avpManager);
		AuthorizationManagerAfterMethodInterceptor interceptor = AvpPostAuthorizeAuthorizationManager
				.interceptor(manager);
		interceptor
				.setOrder(AuthorizationInterceptorsOrder.POST_AUTHORIZE.getOrder() + methodSecurityOffset(context) - 1);
		securityContextHolderStrategy.ifAvailable(interceptor::setSecurityContextHolderStrategy);
		eventPublisher.ifAvailable(interceptor::setAuthorizationEventPublisher);
		return interceptor;
	}

	@Bean
	@Role(BeanDefinition.ROLE_INFRASTRUCTURE)
	static Advisor avpPostAuthorizeAsynchronousReturnCheck(ObjectProvider<MethodSecurityExpressionHandler> handlers,
			VerifiedPermissionsProperties properties, ApplicationContext context) {
		return new AvpPostAuthorizeAuthorizationManager(authorizer(context), expressionHandler(handlers, context),
				properties.getMethodSecurity().isDenyNullPostResource()).asynchronousReturnCheck();
	}

	@Bean
	@Role(BeanDefinition.ROLE_INFRASTRUCTURE)
	static Advisor avpPostFilterAdvisor(ObjectProvider<MethodSecurityExpressionHandler> handlers,
			ObjectProvider<SecurityContextHolderStrategy> securityContextHolderStrategy, ApplicationContext context) {
		AvpPostFilterMethodInterceptor interceptor = new AvpPostFilterMethodInterceptor(authorizer(context),
				expressionHandler(handlers, context));
		interceptor.setOrder(AuthorizationInterceptorsOrder.POST_FILTER.getOrder() + methodSecurityOffset(context) - 1);
		securityContextHolderStrategy.ifAvailable(interceptor::setSecurityContextHolderStrategy);
		return interceptor;
	}

	/**
	 * The AVP annotations use the authorizer named {@code avp}, the same one as the {@code @avp} SpEL bean.
	 * {@link VerifiedPermissionsSecurityAutoConfiguration} makes sure that name points to exactly one authorizer.
	 */
	private static Supplier<VerifiedPermissionsAuthorizer> authorizer(ApplicationContext context) {
		return SingletonSupplier.of(() -> context.getBean(VerifiedPermissionsSecurityAutoConfiguration.AUTHORIZER_BEAN,
				VerifiedPermissionsAuthorizer.class));
	}

	/**
	 * Spring Security adds the {@code offset} of {@code @EnableMethodSecurity} to the order of its own advisors, so the
	 * AVP advisors add it too and keep their place next to them. Without {@code @EnableMethodSecurity} it is 0.
	 */
	private static int methodSecurityOffset(ApplicationContext context) {
		return SECURITY_CONFIG_PRESENT ? SecurityConfigSupport.methodSecurityOffset(context) : 0;
	}

	static Supplier<MethodSecurityExpressionHandler> expressionHandler(
			ObjectProvider<MethodSecurityExpressionHandler> expressionHandler, ApplicationContext context) {
		return SingletonSupplier.of(() -> expressionHandler.getIfAvailable(() -> defaultExpressionHandler(context)));
	}

	/**
	 * Configures the handler like the one {@code @EnableMethodSecurity} creates for its own annotations: with the
	 * application's {@code RoleHierarchy}, {@code PermissionEvaluator} and {@code GrantedAuthorityDefaults} beans,
	 * through the same setters that Spring Security's {@code PrePostMethodSecurityConfiguration} calls.
	 */
	@SuppressWarnings("deprecation")
	private static MethodSecurityExpressionHandler defaultExpressionHandler(ApplicationContext context) {
		DefaultMethodSecurityExpressionHandler handler = new DefaultMethodSecurityExpressionHandler();
		handler.setApplicationContext(context);
		context.getBeanProvider(RoleHierarchy.class).ifAvailable(handler::setRoleHierarchy);
		context.getBeanProvider(PermissionEvaluator.class).ifAvailable(handler::setPermissionEvaluator);
		if (SECURITY_CONFIG_PRESENT) {
			SecurityConfigSupport.applyGrantedAuthorityDefaults(context, handler);
		}
		return handler;
	}

	/**
	 * Keeps the types of the optional {@code spring-security-config}, {@code EnableMethodSecurity} and
	 * {@code GrantedAuthorityDefaults}, out of the method signatures of the auto-configuration class.
	 */
	private static final class SecurityConfigSupport {

		/**
		 * Reads the offset from the bean definition that carries {@code @EnableMethodSecurity}, without creating beans.
		 */
		static int methodSecurityOffset(ApplicationContext context) {
			for (String name : context.getBeanDefinitionNames()) {
				EnableMethodSecurity enableMethodSecurity = context.findAnnotationOnBean(name,
						EnableMethodSecurity.class, false);
				if (enableMethodSecurity != null) {
					return enableMethodSecurity.offset();
				}
			}
			return 0;
		}

		@SuppressWarnings("deprecation")
		static void applyGrantedAuthorityDefaults(ApplicationContext context,
				DefaultMethodSecurityExpressionHandler handler) {
			context.getBeanProvider(GrantedAuthorityDefaults.class)
					.ifAvailable(defaults -> handler.setDefaultRolePrefix(defaults.getRolePrefix()));
		}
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
