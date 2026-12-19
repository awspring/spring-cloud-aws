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

import io.awspring.cloud.verifiedpermissions.AuthorizationRequest;
import io.awspring.cloud.verifiedpermissions.EntityRef;
import io.awspring.cloud.verifiedpermissions.security.AuthorizationQuery;
import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import org.aopalliance.intercept.MethodInvocation;
import org.jspecify.annotations.Nullable;
import org.springframework.core.annotation.MergedAnnotation;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.Expression;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.security.access.expression.method.MethodSecurityExpressionHandler;
import org.springframework.security.access.expression.method.MethodSecurityExpressionOperations;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.SecurityAnnotationScanners;
import org.springframework.util.StringUtils;

/**
 * Finds the Verified Permissions annotation of a method and evaluates its SpEL attributes with Spring Security's
 * {@link MethodSecurityExpressionHandler}. Parsed expressions are cached per method and target class.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
final class AvpExpressionEvaluator {

	private final Supplier<MethodSecurityExpressionHandler> expressionHandler;

	private final Map<CacheKey, Optional<Attributes>> cache = new ConcurrentHashMap<>();

	AvpExpressionEvaluator(Supplier<MethodSecurityExpressionHandler> expressionHandler) {
		this.expressionHandler = expressionHandler;
	}

	/**
	 * Returns the {@link Query} or {@link Target} of an {@link AvpPreAuthorize} or {@link AvpPostAuthorize} annotation,
	 * or {@code null} when the method has none. See {@link #attributes} for how the annotation is found.
	 */
	@Nullable
	Attributes authorizationAttributes(MethodInvocation invocation, Class<? extends Annotation> annotationType) {
		return attributes(invocation, annotationType, this::parseAuthorization);
	}

	/**
	 * Returns the {@link Query} or {@link Filter} of an {@link AvpPostFilter} annotation, or {@code null} when the
	 * method has none.
	 */
	@Nullable
	Attributes filterAttributes(MethodInvocation invocation) {
		return attributes(invocation, AvpPostFilter.class, this::parseFilter);
	}

	/**
	 * Finds the annotation of the given type with Spring Security's annotation scanner, exactly as it finds
	 * {@code @PreAuthorize}: on the method, on methods it overrides, then on the class that declares the method and
	 * that class's superclasses and interfaces, including composed annotations and their templates. The runtime class
	 * of the invocation target selects the most specific method, which matters when the target is itself a proxy, such
	 * as a Spring Data repository. A class-level annotation does not cover a method that the annotated class inherits
	 * from an unannotated superclass. More than one annotation of the type on the same element, directly or through
	 * meta-annotations, is rejected.
	 */
	@Nullable
	private Attributes attributes(MethodInvocation invocation, Class<? extends Annotation> annotationType,
			BiFunction<MergedAnnotation<?>, Method, Attributes> parser) {
		Method method = invocation.getMethod();
		Object target = invocation.getThis();
		Class<?> targetClass = target != null ? target.getClass() : method.getDeclaringClass();
		return cache.computeIfAbsent(new CacheKey(method, targetClass, annotationType), key -> {
			Annotation annotation = find(annotationType, method, targetClass);
			return Optional
					.ofNullable(annotation != null ? parser.apply(MergedAnnotation.from(annotation), method) : null);
		}).orElse(null);
	}

	@Nullable
	private static <A extends Annotation> A find(Class<A> annotationType, Method method, Class<?> targetClass) {
		return SecurityAnnotationScanners.requireUnique(annotationType).scan(method, targetClass);
	}

	Evaluation evaluateBefore(Attributes attributes, Supplier<? extends @Nullable Authentication> authentication,
			MethodInvocation invocation) {
		return evaluate(attributes, expressionHandler.get().createEvaluationContext(authentication, invocation));
	}

	Evaluation evaluateAfter(Attributes attributes, Supplier<? extends @Nullable Authentication> authentication,
			MethodInvocation invocation, @Nullable Object returnObject) {
		MethodSecurityExpressionHandler handler = expressionHandler.get();
		EvaluationContext context = handler.createEvaluationContext(authentication, invocation);
		handler.setReturnObject(returnObject, context);
		return evaluate(attributes, context);
	}

	EvaluationContext filterContext(Supplier<? extends @Nullable Authentication> authentication,
			MethodInvocation invocation) {
		return expressionHandler.get().createEvaluationContext(authentication, invocation);
	}

	static AuthorizationQuery evaluateFilterQuery(Query query, EvaluationContext context, Object filterObject) {
		setFilterObject(context, filterObject);
		return evaluateQuery(query.expression(), context);
	}

	static Map<String, @Nullable Object> evaluateFilterContext(Filter filter, EvaluationContext context,
			Object filterObject) {
		Expression expression = filter.context();
		if (expression == null) {
			return Map.of();
		}
		setFilterObject(context, filterObject);
		return toContext(expression, expression.getValue(context));
	}

	private static Evaluation evaluate(Attributes attributes, EvaluationContext context) {
		if (attributes instanceof Query query) {
			return new Resolved(evaluateQuery(query.expression(), context));
		}
		if (attributes instanceof Target target) {
			Object resource = target.resource().value(context);
			Expression expression = target.context();
			Map<String, @Nullable Object> cedarContext = expression != null
					? toContext(expression, expression.getValue(context))
					: Map.of();
			return resource != null ? new Resolved(new AuthorizationQuery(target.action(), resource, cedarContext))
					: new NullResource(target.action(), target.resource().description());
		}
		throw new IllegalStateException("Cannot evaluate " + attributes + " before or after a method call");
	}

	private static AuthorizationQuery evaluateQuery(Expression expression, EvaluationContext context) {
		Object value = expression.getValue(context);
		if (value instanceof AuthorizationQuery query) {
			return query;
		}
		if (value instanceof AuthorizationRequest) {
			throw new IllegalArgumentException("query expression '" + expression.getExpressionString()
					+ "' must evaluate to an AuthorizationQuery; an AuthorizationRequest carries an explicit principal"
					+ " and cannot override the authenticated principal");
		}
		throw new IllegalArgumentException(
				"query expression '" + expression.getExpressionString() + "' must evaluate to an AuthorizationQuery");
	}

	/**
	 * Copies the value of a {@code context} expression into a Cedar context. {@code null} means no context; any other
	 * value must be a Map with String keys.
	 */
	private static Map<String, @Nullable Object> toContext(Expression expression, @Nullable Object value) {
		if (value == null) {
			return Map.of();
		}
		if (!(value instanceof Map<?, ?> map)) {
			throw new IllegalArgumentException("context expression '" + expression.getExpressionString()
					+ "' must evaluate to a Map, got " + value.getClass().getName());
		}
		Map<String, @Nullable Object> result = new LinkedHashMap<>();
		map.forEach((key, element) -> {
			if (!(key instanceof String text)) {
				throw new IllegalArgumentException("context expression '" + expression.getExpressionString()
						+ "' keys must be Strings, got " + key);
			}
			result.put(text, element);
		});
		return result;
	}

	private static void setFilterObject(EvaluationContext context, Object filterObject) {
		if (context.getRootObject().getValue() instanceof MethodSecurityExpressionOperations operations) {
			operations.setFilterObject(filterObject);
		}
		if (context instanceof StandardEvaluationContext standard) {
			standard.setVariable("filterObject", filterObject);
		}
	}

	/**
	 * Parses {@link AvpPreAuthorize} and {@link AvpPostAuthorize}. A {@code resource} that differs from the
	 * annotation's default counts as set, so the {@code returnObject} default of {@code @AvpPostAuthorize} can be
	 * combined with {@code resourceType} and {@code resourceId}.
	 */
	private Attributes parseAuthorization(MergedAnnotation<?> annotation, Method method) {
		String description = "@" + annotation.getType().getSimpleName() + " on " + method;
		String query = annotation.getString("query");
		String action = annotation.getString("action");
		String context = annotation.getString("context");
		String resource = annotation.getString("resource");
		String resourceType = annotation.getString("resourceType");
		String resourceId = annotation.getString("resourceId");
		boolean explicitResource = !resource.equals(annotation.getDefaultValue("resource", String.class).orElse(""));
		if (StringUtils.hasText(query)) {
			if (StringUtils.hasText(action) || StringUtils.hasText(context) || explicitResource
					|| StringUtils.hasText(resourceType) || StringUtils.hasText(resourceId)) {
				throw new IllegalStateException(description
						+ " cannot combine query with action, resource, resourceType, resourceId or context");
			}
			return new Query(parse(query));
		}
		boolean byId = StringUtils.hasText(resourceId);
		if (byId != StringUtils.hasText(resourceType)) {
			throw new IllegalStateException(description + " must set resourceType and resourceId together");
		}
		if (byId && explicitResource) {
			throw new IllegalStateException(description + " sets both resource and resourceType/resourceId; use one");
		}
		if (!byId && !StringUtils.hasText(resource)) {
			throw new IllegalStateException(
					description + " needs a resource expression or resourceType and resourceId");
		}
		Resource target = byId ? new TypedResource(resourceType, parse(resourceId))
				: new ResourceExpression(parse(resource));
		return new Target(StringUtils.hasText(action) ? action : StringUtils.capitalize(method.getName()), target,
				parseIfSet(context));
	}

	private Attributes parseFilter(MergedAnnotation<?> annotation, Method method) {
		String description = "@AvpPostFilter on " + method;
		String query = annotation.getString("query");
		String action = annotation.getString("action");
		String context = annotation.getString("context");
		if (StringUtils.hasText(query)) {
			if (StringUtils.hasText(action) || StringUtils.hasText(context)) {
				throw new IllegalStateException(description + " cannot combine query with action or context");
			}
			return new Query(parse(query));
		}
		if (!StringUtils.hasText(action)) {
			throw new IllegalStateException(description + " needs an action or a query expression");
		}
		return new Filter(action, parseIfSet(context));
	}

	private Expression parse(String expression) {
		return expressionHandler.get().getExpressionParser().parseExpression(expression);
	}

	@Nullable
	private Expression parseIfSet(String expression) {
		return StringUtils.hasText(expression) ? parse(expression) : null;
	}

	/**
	 * The parsed attributes of an annotation: a {@link Query}, a {@link Target} or a {@link Filter}.
	 */
	interface Attributes {
	}

	/**
	 * A {@code query} expression that evaluates to an {@link AuthorizationQuery}.
	 */
	record Query(Expression expression) implements Attributes {
	}

	/**
	 * The convenience attributes of {@link AvpPreAuthorize} and {@link AvpPostAuthorize}.
	 */
	record Target(String action, Resource resource, @Nullable Expression context) implements Attributes {
	}

	/**
	 * The convenience attributes of {@link AvpPostFilter}; each element is the resource.
	 */
	record Filter(String action, @Nullable Expression context) implements Attributes {
	}

	/**
	 * Where the resource of a {@link Target} comes from.
	 */
	interface Resource {

		@Nullable
		Object value(EvaluationContext context);

		String description();
	}

	/**
	 * A {@code resource} expression, for example {@code #photo} or {@code returnObject}.
	 */
	static final class ResourceExpression implements Resource {

		private final Expression expression;

		ResourceExpression(Expression expression) {
			this.expression = expression;
		}

		@Override
		@Nullable
		public Object value(EvaluationContext context) {
			return unwrap(expression.getValue(context));
		}

		@Override
		public String description() {
			return "resource expression '" + expression.getExpressionString() + "'";
		}
	}

	/**
	 * Returns the value of an {@link Optional}, or {@code null} when it is empty, so an {@code Optional<Photo>} return
	 * value is authorized as its photo, and an empty one as a {@code null} resource.
	 */
	@Nullable
	private static Object unwrap(@Nullable Object value) {
		return value instanceof Optional<?> optional ? optional.orElse(null) : value;
	}

	/**
	 * A {@code resourceType} with a {@code resourceId} expression, sent as an {@link EntityRef}.
	 */
	static final class TypedResource implements Resource {

		private final String type;

		private final Expression id;

		TypedResource(String type, Expression id) {
			this.type = type;
			this.id = id;
		}

		@Override
		@Nullable
		public Object value(EvaluationContext context) {
			Object value = unwrap(id.getValue(context));
			return value != null ? EntityRef.of(type, value) : null;
		}

		@Override
		public String description() {
			return "resourceId expression '" + id.getExpressionString() + "'";
		}
	}

	/**
	 * The evaluated target of an annotation: either {@link Resolved} or {@link NullResource}.
	 */
	interface Evaluation {
	}

	record Resolved(AuthorizationQuery query) implements Evaluation {
	}

	record NullResource(String action, String source) implements Evaluation {
	}

	private record CacheKey(Method method, Class<?> targetClass, Class<? extends Annotation> annotationType) {
	}
}
