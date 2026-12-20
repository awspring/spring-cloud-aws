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

import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.aopalliance.intercept.MethodInvocation;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.BeanUtils;
import org.springframework.context.ApplicationContext;
import org.springframework.core.MethodClassKey;
import org.springframework.security.authorization.method.HandleAuthorizationDenied;
import org.springframework.security.authorization.method.MethodAuthorizationDeniedHandler;
import org.springframework.security.authorization.method.ThrowingMethodAuthorizationDeniedHandler;
import org.springframework.security.core.annotation.SecurityAnnotationScanner;
import org.springframework.security.core.annotation.SecurityAnnotationScanners;

/**
 * Resolves the {@link HandleAuthorizationDenied} handler of a method when a denial has to be handled. With an
 * application context the handler class must be a bean, as in Spring Security; without one, it is created with its
 * no-argument constructor. A method without the annotation uses {@link ThrowingMethodAuthorizationDeniedHandler}.
 * Handlers are cached per method and target class.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
final class AvpDeniedHandlers {

	private static final MethodAuthorizationDeniedHandler THROWING = new ThrowingMethodAuthorizationDeniedHandler();

	private final SecurityAnnotationScanner<HandleAuthorizationDenied> scanner = SecurityAnnotationScanners
			.requireUnique(HandleAuthorizationDenied.class);

	private final Map<MethodClassKey, MethodAuthorizationDeniedHandler> handlers = new ConcurrentHashMap<>();

	@Nullable
	private ApplicationContext context;

	void setApplicationContext(ApplicationContext context) {
		this.context = context;
	}

	MethodAuthorizationDeniedHandler handler(MethodInvocation invocation) {
		Method method = invocation.getMethod();
		Object target = invocation.getThis();
		Class<?> targetClass = target != null ? target.getClass() : method.getDeclaringClass();
		return handlers.computeIfAbsent(new MethodClassKey(method, targetClass), key -> resolve(method, targetClass));
	}

	private MethodAuthorizationDeniedHandler resolve(Method method, Class<?> targetClass) {
		HandleAuthorizationDenied annotation = scanner.scan(method, targetClass);
		if (annotation == null || annotation.handlerClass() == ThrowingMethodAuthorizationDeniedHandler.class) {
			return THROWING;
		}
		Class<? extends MethodAuthorizationDeniedHandler> handlerClass = annotation.handlerClass();
		return context != null ? context.getBean(handlerClass) : BeanUtils.instantiateClass(handlerClass);
	}
}
