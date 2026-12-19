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
import java.util.function.Supplier;
import org.aopalliance.intercept.MethodInvocation;
import org.jspecify.annotations.Nullable;
import org.springframework.core.annotation.MergedAnnotation;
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

	private static final Map<Class<? extends Annotation>, SecurityAnnotationScanner<? extends Annotation>> SCANNERS = new ConcurrentHashMap<>();

	private final Supplier<MethodSecurityExpressionHandler> expressionHandler;

	private final Map<CacheKey, Optional<Attributes>> cache = new ConcurrentHashMap<>();

	AvpExpressionEvaluator(Supplier<MethodSecurityExpressionHandler> expressionHandler) {
		this.expressionHandler = expressionHandler;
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
	Attributes attributes(MethodInvocation invocation, Class<? extends Annotation> annotationType) {
		Method method = invocation.getMethod();
		Object target = invocation.getThis();
		Class<?> targetClass = target != null ? target.getClass() : method.getDeclaringClass();
		return cache.computeIfAbsent(new CacheKey(method, targetClass, annotationType),
				key -> Optional.ofNullable(parse(method, targetClass, annotationType))).orElse(null);
	}

	Evaluation evaluateBefore(Attributes attributes, Supplier<? extends @Nullable Authentication> authentication,
			MethodInvocation invocation) {
		EvaluationContext context = expressionHandler.get().createEvaluationContext(authentication, invocation);
		AuthorizationQuery query = evaluateExplicitQuery(attributes, context);
		return query != null ? new Resolved(query) : evaluateConvenience(attributes, context);
	}

	Evaluation evaluateAfter(Attributes attributes, Supplier<? extends @Nullable Authentication> authentication,
			MethodInvocation invocation, @Nullable Object returnObject) {
		MethodSecurityExpressionHandler handler = expressionHandler.get();
		EvaluationContext context = handler.createEvaluationContext(authentication, invocation);
		handler.setReturnObject(returnObject, context);
		AuthorizationQuery query = evaluateExplicitQuery(attributes, context);
		return query != null ? new Resolved(query) : evaluateConvenience(attributes, context);
	}

	private static Evaluation evaluateConvenience(Attributes attributes, EvaluationContext context) {
		Object resource = null;
		if (attributes.resourceId() != null && attributes.resourceType() != null) {
			Object id = attributes.resourceId().getValue(context);
			if (id != null) {
				resource = EntityRef.of(attributes.resourceType(), id);
			}
		}
		else if (attributes.resource() != null) {
			resource = attributes.resource().getValue(context);
		}
		Map<String, @Nullable Object> cedarContext = attributes.context() != null
				? toContext(attributes.context(), attributes.context().getValue(context))
				: Map.of();
		if (resource == null) {
			String source = attributes.resourceId() != null
					? "resourceId expression '" + attributes.resourceId().getExpressionString() + "'"
					: "resource expression '" + attributes.resource().getExpressionString() + "'";
			return new NullResource(attributes.action(), source);
		}
		return new Resolved(new AuthorizationQuery(attributes.action(), resource, cedarContext));
	}

	@Nullable
	private static AuthorizationQuery evaluateExplicitQuery(Attributes attributes, EvaluationContext context) {
		if (attributes.query() == null) {
			return null;
		}
		return evaluateQuery(attributes.query(), context);
	}

	EvaluationContext filterContext(Supplier<? extends @Nullable Authentication> authentication,
			MethodInvocation invocation) {
		return expressionHandler.get().createEvaluationContext(authentication, invocation);
	}

	Map<String, @Nullable Object> evaluateFilterContext(Attributes attributes, EvaluationContext context,
			Object filterObject) {
		if (attributes.context() == null) {
			return Map.of();
		}
		setFilterObject(context, filterObject);
		return toContext(attributes.context(), attributes.context().getValue(context));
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

	AuthorizationQuery evaluateFilterQuery(Attributes attributes, EvaluationContext context, Object filterObject) {
		setFilterObject(context, filterObject);
		return evaluateQuery(attributes.query(), context);
	}

	private static void setFilterObject(EvaluationContext context, Object filterObject) {
		if (context.getRootObject().getValue() instanceof MethodSecurityExpressionOperations operations) {
			operations.setFilterObject(filterObject);
		}
		if (context instanceof StandardEvaluationContext standard) {
			standard.setVariable("filterObject", filterObject);
		}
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
		ResourceAttributes resource = annotationType == AvpPostFilter.class ? ResourceAttributes.NONE
				: resourceAttributes(annotation, annotationType);
		if (StringUtils.hasText(queryExpression)) {
			boolean convenienceAttributes = StringUtils.hasText(action) || StringUtils.hasText(contextExpression)
					|| resource.isSet();
			if (convenienceAttributes) {
				throw new IllegalStateException("@" + annotationType.getSimpleName() + " on " + method
						+ " cannot combine query with action, resource, resourceType, resourceId or context");
			}
			return new Attributes(null, null, null, null, null, parser.parseExpression(queryExpression));
		}
		if (annotationType == AvpPostFilter.class) {
			if (!StringUtils.hasText(action)) {
				throw new IllegalStateException(
						"@AvpPostFilter on " + method + " needs an action or a query expression");
			}
			return new Attributes(action, null, null, null,
					StringUtils.hasText(contextExpression) ? parser.parseExpression(contextExpression) : null, null);
		}
		if (!StringUtils.hasText(action)) {
			action = StringUtils.capitalize(method.getName());
		}
		boolean byId = StringUtils.hasText(resource.resourceId());
		if (byId != StringUtils.hasText(resource.resourceType())) {
			throw new IllegalStateException("@" + annotationType.getSimpleName() + " on " + method
					+ " must set resourceType and resourceId together");
		}
		if (byId && resource.explicitResource()) {
			throw new IllegalStateException("@" + annotationType.getSimpleName() + " on " + method
					+ " sets both resource and resourceType/resourceId; use one");
		}
		if (!byId && !StringUtils.hasText(resource.resource())) {
			throw new IllegalStateException("@" + annotationType.getSimpleName() + " on " + method
					+ " needs a resource expression or resourceType and resourceId");
		}
		return new Attributes(action, byId ? null : parser.parseExpression(resource.resource()),
				byId ? resource.resourceType() : null, byId ? parser.parseExpression(resource.resourceId()) : null,
				StringUtils.hasText(contextExpression) ? parser.parseExpression(contextExpression) : null, null);
	}

	private static ResourceAttributes resourceAttributes(MergedAnnotation<? extends Annotation> annotation,
			Class<? extends Annotation> annotationType) {
		String resource = annotation.getString("resource");
		String resourceType = annotation.getString("resourceType");
		String resourceId = annotation.getString("resourceId");
		boolean explicitResource = StringUtils.hasText(resource)
				&& !(annotationType == AvpPostAuthorize.class && "returnObject".equals(resource));
		return new ResourceAttributes(resource, resourceType, resourceId, explicitResource);
	}

	@Nullable
	private static MergedAnnotation<? extends Annotation> find(Method method, Class<?> targetClass,
			Class<? extends Annotation> annotationType) {
		Annotation annotation = SCANNERS.computeIfAbsent(annotationType, AvpExpressionEvaluator::scanner).scan(method,
				targetClass);
		return annotation != null ? MergedAnnotation.from(annotation) : null;
	}

	private static <A extends Annotation> SecurityAnnotationScanner<A> scanner(Class<A> annotationType) {
		return SecurityAnnotationScanners.requireUnique(annotationType);
	}

	record Attributes(@Nullable String action, @Nullable Expression resource, @Nullable String resourceType,
			@Nullable Expression resourceId, @Nullable Expression context, @Nullable Expression query) {
	}

	/**
	 * The evaluated target of an annotation: either {@link Resolved} or {@link NullResource}.
	 */
	sealed

	interface Evaluation
	permits Resolved, NullResource
	{
		}

	record Resolved(AuthorizationQuery query) implements Evaluation {
	}

	record NullResource(String action, String source) implements Evaluation {
	}

	private record ResourceAttributes(String resource, String resourceType, String resourceId,
			boolean explicitResource) {

		private static final ResourceAttributes NONE = new ResourceAttributes("", "", "", false);

	boolean isSet() {
		return explicitResource || StringUtils.hasText(resourceType) || StringUtils.hasText(resourceId);
	}

	}

	private record CacheKey(Method method, Class<?> targetClass, Class<? extends Annotation> annotationType) {
	}
}
