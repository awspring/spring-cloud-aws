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
import io.awspring.cloud.verifiedpermissions.security.AuthorizationCall;
import io.awspring.cloud.verifiedpermissions.security.AuthorizationQuery;
import io.awspring.cloud.verifiedpermissions.security.TokenModeOverride;
import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.aopalliance.intercept.MethodInvocation;
import org.jspecify.annotations.Nullable;
import org.springframework.core.annotation.AnnotationConfigurationException;
import org.springframework.core.annotation.MergedAnnotation;
import org.springframework.core.annotation.MergedAnnotations;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.Expression;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.security.access.expression.method.MethodSecurityExpressionHandler;
import org.springframework.security.access.expression.method.MethodSecurityExpressionOperations;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.SecurityAnnotationScanner;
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

	private static final Map<Class<? extends Annotation>, SecurityAnnotationScanner<? extends Annotation>> SCANNERS = new ConcurrentHashMap<>();

	private final Map<CacheKey, Optional<Attributes>> cache = new ConcurrentHashMap<>();

	public AvpExpressionEvaluator(Supplier<MethodSecurityExpressionHandler> expressionHandler) {
		this.expressionHandler = expressionHandler;
	}

	/**
	 * Finds the annotation of the given type the way Spring Security finds {@code @PreAuthorize}: on the method, on
	 * methods it overrides, then on the class and its interfaces, using the runtime class of the invocation target. The
	 * runtime class matters when the target is itself a proxy, such as a Spring Data repository, whose annotated
	 * interface the unwrapped implementation does not implement. More than one annotation of the type on the same
	 * element, directly or through meta-annotations, is rejected.
	 */
	@Nullable
	public Attributes attributes(MethodInvocation invocation, Class<? extends Annotation> annotationType) {
		Method method = invocation.getMethod();
		Object target = invocation.getThis();
		Class<?> targetClass = target != null ? target.getClass() : method.getDeclaringClass();
		return cache.computeIfAbsent(new CacheKey(method, targetClass, annotationType),
				key -> Optional.ofNullable(parse(method, targetClass, annotationType))).orElse(null);
	}

	public Target evaluate(Attributes attributes, Supplier<? extends @Nullable Authentication> authentication,
			MethodInvocation invocation, @Nullable Object returnObject, boolean afterInvocation) {
		MethodSecurityExpressionHandler handler = expressionHandler.get();
		EvaluationContext context = handler.createEvaluationContext(authentication, invocation);
		if (afterInvocation) {
			handler.setReturnObject(returnObject, context);
		}
		if (attributes.query() != null) {
			AuthorizationQuery query = withDepth(evaluateQuery(attributes.query(), context), attributes);
			if (afterInvocation && query.returnObject() == null) {
				query = query.withReturnObject(returnObject);
			}
			return new Target(query.action(), query.resource(), query.context(), attributes.tokenMode(), query);
		}
		Object resource = null;
		if (attributes.resourceId() != null && attributes.resourceType() != null) {
			Object id = attributes.resourceId().getValue(context);
			if (id == null && !afterInvocation) {
				throw new IllegalArgumentException("resourceId expression '"
						+ attributes.resourceId().getExpressionString() + "' evaluated to null");
			}
			if (id != null) {
				resource = EntityRef.of(attributes.resourceType(), id);
			}
		}
		else if (attributes.resource() != null) {
			resource = attributes.resource().getValue(context);
		}
		Map<String, @Nullable Object> cedarContext = new LinkedHashMap<>();
		if (attributes.context() != null) {
			Object value = attributes.context().getValue(context);
			if (value != null) {
				cedarContext = toContext(attributes.context(), value);
			}
		}
		return new Target(attributes.action(), resource, cedarContext, attributes.tokenMode(), null);
	}

	/**
	 * Returns the query for a convenience-attribute target, carrying the annotation's depth.
	 */
	public AuthorizationQuery query(Attributes attributes, Target target, Object resource,
			@Nullable Object returnObject) {
		return new AuthorizationQuery(target.action(), resource, target.context(), returnObject, List.of(), null,
				attributes.maxDepth());
	}

	/**
	 * Applies the annotation's depth to a query that does not set its own.
	 */
	private static AuthorizationQuery withDepth(AuthorizationQuery query, Attributes attributes) {
		return query.maxDepth() == AuthorizationCall.DEFAULT_MAX_DEPTH ? query.withMaxDepth(attributes.maxDepth())
				: query;
	}

	public Map<String, @Nullable Object> evaluateFilterContext(Attributes attributes,
			Supplier<? extends @Nullable Authentication> authentication, MethodInvocation invocation,
			Object filterObject) {
		if (attributes.context() == null) {
			return Map.of();
		}
		EvaluationContext context = filterContext(authentication, invocation, filterObject);
		Object value = attributes.context().getValue(context);
		if (value == null) {
			throw new IllegalArgumentException(
					"context expression '" + attributes.context().getExpressionString() + "' must evaluate to a Map");
		}
		return toContext(attributes.context(), value);
	}

	/**
	 * Copies the value of a {@code context} expression into a Cedar context, checking that it is a Map with String
	 * keys.
	 */
	private static Map<String, @Nullable Object> toContext(Expression expression, Object value) {
		if (!(value instanceof Map<?, ?> map)) {
			throw new IllegalArgumentException("context expression '" + expression.getExpressionString()
					+ "' must evaluate to a Map, got " + value.getClass().getName());
		}
		Map<String, @Nullable Object> result = new LinkedHashMap<>();
		map.forEach((key, element) -> {
			if (!(key instanceof String text)) {
				throw new IllegalArgumentException("context expression keys must be Strings, got " + key);
			}
			result.put(text, element);
		});
		return result;
	}

	public AuthorizationQuery evaluateFilterQuery(Attributes attributes,
			Supplier<? extends @Nullable Authentication> authentication, MethodInvocation invocation,
			Object filterObject) {
		AuthorizationQuery query = withDepth(
				evaluateQuery(attributes.query(), filterContext(authentication, invocation, filterObject)), attributes);
		return query.returnObject() != null ? query : query.withReturnObject(filterObject);
	}

	private EvaluationContext filterContext(Supplier<? extends @Nullable Authentication> authentication,
			MethodInvocation invocation, Object filterObject) {
		EvaluationContext context = expressionHandler.get().createEvaluationContext(authentication, invocation);
		if (context.getRootObject().getValue() instanceof MethodSecurityExpressionOperations operations) {
			operations.setFilterObject(filterObject);
		}
		if (context instanceof StandardEvaluationContext standard) {
			standard.setVariable("filterObject", filterObject);
		}
		return context;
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

	@Nullable
	private Attributes parse(Method method, Class<?> targetClass, Class<? extends Annotation> annotationType) {
		MergedAnnotation<? extends Annotation> annotation = find(method, targetClass, annotationType);
		if (annotation == null) {
			return null;
		}
		ExpressionParser parser = expressionHandler.get().getExpressionParser();
		String action = annotation.getString("action");
		String contextExpression = annotation.getString("context");
		String queryExpression = annotation.getString("query");
		TokenModeOverride tokenMode = annotation.getEnum("tokenMode", TokenModeOverride.class);
		int maxDepth = annotation.getInt("maxDepth");
		if (maxDepth < AuthorizationCall.DEFAULT_MAX_DEPTH) {
			throw new IllegalStateException("@" + annotationType.getSimpleName() + " on " + method + " has maxDepth "
					+ maxDepth + "; use -1 for the configured default or a depth of 0 or more");
		}
		if (StringUtils.hasText(queryExpression)) {
			boolean convenienceAttributes = StringUtils.hasText(action) || StringUtils.hasText(contextExpression);
			if (annotationType != AvpPostFilter.class) {
				String resource = annotation.getString("resource");
				String resourceType = annotation.getString("resourceType");
				String resourceId = annotation.getString("resourceId");
				boolean explicitResource = StringUtils.hasText(resource)
						&& !(annotationType == AvpPostAuthorize.class && "returnObject".equals(resource));
				convenienceAttributes = convenienceAttributes || explicitResource || StringUtils.hasText(resourceType)
						|| StringUtils.hasText(resourceId);
			}
			if (convenienceAttributes) {
				throw new IllegalStateException("@" + annotationType.getSimpleName() + " on " + method
						+ " cannot combine query with action, resource, resourceType, resourceId or context");
			}
			return new Attributes(null, null, null, null, null, tokenMode, parser.parseExpression(queryExpression),
					maxDepth);
		}
		if (annotationType == AvpPostFilter.class) {
			if (!StringUtils.hasText(action)) {
				throw new IllegalStateException(
						"@AvpPostFilter on " + method + " needs an action or a query expression");
			}
			return new Attributes(action, null, null, null,
					StringUtils.hasText(contextExpression) ? parser.parseExpression(contextExpression) : null,
					tokenMode, null, maxDepth);
		}
		if (!StringUtils.hasText(action)) {
			action = StringUtils.capitalize(method.getName());
		}
		String resource = annotation.getString("resource");
		String resourceType = annotation.getString("resourceType");
		String resourceId = annotation.getString("resourceId");
		boolean byId = StringUtils.hasText(resourceId);
		if (byId != StringUtils.hasText(resourceType)) {
			throw new IllegalStateException("@" + annotationType.getSimpleName() + " on " + method
					+ " must set resourceType and resourceId together");
		}
		boolean explicitResource = StringUtils.hasText(resource)
				&& !(annotationType == AvpPostAuthorize.class && "returnObject".equals(resource));
		if (byId && explicitResource) {
			throw new IllegalStateException("@" + annotationType.getSimpleName() + " on " + method
					+ " sets both resource and resourceType/resourceId; use one");
		}
		if (!byId && !StringUtils.hasText(resource)) {
			throw new IllegalStateException("@" + annotationType.getSimpleName() + " on " + method
					+ " needs a resource expression or resourceType and resourceId");
		}
		return new Attributes(action, byId ? null : parser.parseExpression(resource), byId ? resourceType : null,
				byId ? parser.parseExpression(resourceId) : null,
				StringUtils.hasText(contextExpression) ? parser.parseExpression(contextExpression) : null, tokenMode,
				null, maxDepth);
	}

	@Nullable
	private static MergedAnnotation<? extends Annotation> find(Method method, Class<?> targetClass,
			Class<? extends Annotation> annotationType) {
		Annotation annotation = SCANNERS.computeIfAbsent(annotationType, AvpExpressionEvaluator::scanner).scan(method,
				targetClass);
		if (annotation != null) {
			return MergedAnnotation.from(annotation);
		}
		return findOnTargetClass(method, targetClass, annotationType);
	}

	/**
	 * Spring Security looks for class-level annotations only on the class that declares the method. The AVP pointcut
	 * also matches methods a class-annotated subclass inherits without overriding, so look at the target class as well;
	 * otherwise such a method would run unchecked.
	 */
	@Nullable
	private static MergedAnnotation<? extends Annotation> findOnTargetClass(Method method, Class<?> targetClass,
			Class<? extends Annotation> annotationType) {
		List<? extends MergedAnnotation<? extends Annotation>> found = MergedAnnotations
				.from(targetClass, MergedAnnotations.SearchStrategy.TYPE_HIERARCHY).stream(annotationType).toList();
		if (found.isEmpty()) {
			return null;
		}
		int nearest = found.stream().mapToInt(MergedAnnotation::getAggregateIndex).min().orElseThrow();
		List<? extends Annotation> closest = found.stream()
				.filter(candidate -> candidate.getAggregateIndex() == nearest).map(MergedAnnotation::synthesize)
				.distinct().toList();
		if (closest.size() > 1) {
			throw new AnnotationConfigurationException(
					"Found " + closest.size() + " competing @" + annotationType.getSimpleName() + " annotations on "
							+ targetClass.getName() + " for " + method + ": " + closest);
		}
		return MergedAnnotation.from(closest.get(0));
	}

	private static <A extends Annotation> SecurityAnnotationScanner<A> scanner(Class<A> annotationType) {
		return SecurityAnnotationScanners.requireUnique(annotationType);
	}

	public record Attributes(@Nullable String action, @Nullable Expression resource, @Nullable String resourceType,
			@Nullable Expression resourceId, @Nullable Expression context, TokenModeOverride tokenMode,
			@Nullable Expression query, int maxDepth) {
	}

	public record Target(String action, @Nullable Object resource, Map<String, ?> context, TokenModeOverride tokenMode,
			@Nullable AuthorizationQuery query) {
	}

	private record CacheKey(Method method, Class<?> targetClass, Class<? extends Annotation> annotationType) {
	}
}
