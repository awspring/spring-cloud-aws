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

import io.awspring.cloud.verifiedpermissions.EntityRef;
import io.awspring.cloud.verifiedpermissions.VerifiedPermissionsRequestFactory;
import io.awspring.cloud.verifiedpermissions.security.AuthorizationQuery;
import io.awspring.cloud.verifiedpermissions.security.AvpAuthorizationResult;
import io.awspring.cloud.verifiedpermissions.security.VerifiedPermissionsAuthorizer;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.lang.reflect.Array;
import java.lang.reflect.TypeVariable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.aopalliance.aop.Advice;
import org.aopalliance.intercept.MethodInvocation;
import org.jspecify.annotations.Nullable;
import org.springframework.aop.Pointcut;
import org.springframework.core.CollectionFactory;
import org.springframework.expression.EvaluationContext;
import org.springframework.security.access.expression.method.MethodSecurityExpressionHandler;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.AuthenticationTrustResolver;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.authorization.AuthorizationEventPublisher;
import org.springframework.security.authorization.AuthorizationObservationContext;
import org.springframework.security.authorization.AuthorizationObservationConvention;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.authorization.method.AuthorizationAdvisor;
import org.springframework.security.authorization.method.AuthorizationInterceptorsOrder;
import org.springframework.security.authorization.method.MethodInvocationResult;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.util.Assert;
import org.springframework.util.function.SingletonSupplier;

/**
 * Applies {@link AvpPostFilter} to blocking methods. Runs right after Spring Security's own {@code @PostFilter}.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
public final class AvpPostFilterMethodInterceptor implements AuthorizationAdvisor {

	private static final AuthenticationTrustResolver TRUST_RESOLVER = new AuthenticationTrustResolverImpl();

	private final Supplier<VerifiedPermissionsAuthorizer> authorizer;

	private final AvpExpressionEvaluator evaluator;

	private final Pointcut pointcut = AvpMethodSecurityAdvisors.pointcut(AvpPostFilter.class);

	private int order = AuthorizationInterceptorsOrder.POST_FILTER.getOrder() - 1;

	private SecurityContextHolderStrategy securityContextHolderStrategy = SecurityContextHolder
			.getContextHolderStrategy();

	private ObservationRegistry observationRegistry = ObservationRegistry.NOOP;

	private AuthorizationEventPublisher authorizationEventPublisher = new AuthorizationEventPublisher() {
		@Override
		public <T> void publishAuthorizationEvent(Supplier<Authentication> authentication, T object,
				@Nullable AuthorizationResult result) {
		}
	};

	public AvpPostFilterMethodInterceptor(Supplier<VerifiedPermissionsAuthorizer> authorizer,
			Supplier<MethodSecurityExpressionHandler> expressionHandler) {
		Assert.notNull(authorizer, "authorizer must not be null");
		Assert.notNull(expressionHandler, "expressionHandler must not be null");
		this.authorizer = authorizer;
		this.evaluator = new AvpExpressionEvaluator(expressionHandler);
	}

	@Override
	@Nullable
	public Object invoke(MethodInvocation invocation) throws Throwable {
		AvpExpressionEvaluator.Attributes attributes = evaluator.attributes(invocation, AvpPostFilter.class);
		if (attributes == null) {
			return invocation.proceed();
		}
		if (!isSupported(invocation.getMethod().getReturnType())) {
			throw unsupported(invocation.getMethod().getReturnType());
		}
		Authentication authentication = authentication();
		if (!TRUST_RESOLVER.isAuthenticated(authentication)) {
			throw unauthenticated(authentication, invocation, attributes);
		}
		Object result = invocation.proceed();
		if (result == null) {
			return null;
		}
		return filter(result, attributes, authentication, invocation);
	}

	private Object filter(Object result, AvpExpressionEvaluator.Attributes attributes, Authentication authentication,
			MethodInvocation invocation) {
		VerifiedPermissionsAuthorizer authorizer = this.authorizer.get();
		Function<Object, Object> resource = result instanceof Map ? element -> ((Map.Entry<?, ?>) element).getValue()
				: Function.identity();
		Function<Object, AuthorizationQuery> query;
		if (attributes.query() != null) {
			Supplier<EvaluationContext> context = SingletonSupplier
					.of(() -> evaluator.filterContext(() -> authentication, invocation));
			query = element -> evaluator.evaluateFilterQuery(attributes, context.get(), element);
		}
		else if (attributes.context() != null) {
			Supplier<EvaluationContext> context = SingletonSupplier
					.of(() -> evaluator.filterContext(() -> authentication, invocation));
			query = element -> new AuthorizationQuery(attributes.action(), resource.apply(element),
					evaluator.evaluateFilterContext(attributes, context.get(), element));
		}
		else {
			query = element -> new AuthorizationQuery(attributes.action(), resource.apply(element), Map.of());
		}
		Function<List<Object>, List<Object>> filter = elements -> filterQueries(elements, query, authorizer,
				authentication, invocation);
		Class<?> returnType = invocation.getMethod().getReturnType();
		boolean preserveRuntimeType = invocation.getMethod().getGenericReturnType() instanceof TypeVariable<?>;
		if (result instanceof Collection<?> collection) {
			List<Object> allowed = filter.apply(new ArrayList<>(collection));
			Collection<Object> filtered = filteredCollection(collection, returnType, allowed.size(),
					preserveRuntimeType);
			filtered.addAll(allowed);
			return filtered;
		}
		if (result instanceof Map<?, ?> map) {
			List<Object> allowed = filter.apply(new ArrayList<>(map.entrySet()));
			Map<Object, Object> filtered = filteredMap(map, returnType, allowed.size(), preserveRuntimeType);
			for (Object element : allowed) {
				Map.Entry<?, ?> entry = (Map.Entry<?, ?>) element;
				filtered.put(entry.getKey(), entry.getValue());
			}
			return filtered;
		}
		if (result.getClass().isArray()) {
			List<Object> elements = new ArrayList<>(Array.getLength(result));
			for (int i = 0; i < Array.getLength(result); i++) {
				elements.add(Array.get(result, i));
			}
			List<Object> allowed = filter.apply(elements);
			Object filtered = Array.newInstance(result.getClass().getComponentType(), allowed.size());
			for (int i = 0; i < allowed.size(); i++) {
				Array.set(filtered, i, allowed.get(i));
			}
			return filtered;
		}
		if (result instanceof Optional<?> optional) {
			if (optional.isEmpty()) {
				return Optional.empty();
			}
			List<Object> allowed = filter.apply(List.of(optional.get()));
			return allowed.isEmpty() ? Optional.empty() : Optional.of(allowed.get(0));
		}
		if (result instanceof Stream<?> stream) {
			if (preserveRuntimeType) {
				throw new IllegalStateException(
						"@AvpPostFilter cannot preserve the concrete Stream type of generic return "
								+ invocation.getMethod() + ". Declare Stream as the return type.");
			}
			return lazilyFiltered(stream, filter);
		}
		throw unsupported(result.getClass());
	}

	/**
	 * Creates the collection for the allowed elements. Sets keep their kind (including a sorted set's comparator);
	 * every other collection becomes a list so that order and duplicates survive. When that does not fit the declared
	 * return type, for example {@code ArrayDeque}, a new instance of the returned collection's class is used.
	 */
	private static Collection<Object> filteredCollection(Collection<?> source, Class<?> returnType, int size,
			boolean preserveRuntimeType) {
		Collection<Object> filtered = source instanceof Set
				? CollectionFactory.createApproximateCollection(source, size)
				: new ArrayList<>(size);
		if (preserveRuntimeType && !source.getClass().isInstance(filtered)) {
			filtered = newInstance(source.getClass(), returnType, size);
		}
		return returnType.isInstance(filtered) ? filtered : newInstance(source.getClass(), returnType, size);
	}

	private static Map<Object, Object> filteredMap(Map<?, ?> source, Class<?> returnType, int size,
			boolean preserveRuntimeType) {
		Map<Object, Object> filtered = CollectionFactory.createApproximateMap(source, size);
		if ((!preserveRuntimeType && returnType.isInstance(filtered))
				|| (preserveRuntimeType && source.getClass().isInstance(filtered))) {
			return filtered;
		}
		try {
			return CollectionFactory.createMap(source.getClass(), size);
		}
		catch (IllegalArgumentException ex) {
			throw cannotCreate(source.getClass(), returnType, ex);
		}
	}

	private static Collection<Object> newInstance(Class<?> type, Class<?> returnType, int size) {
		try {
			return CollectionFactory.createCollection(type, size);
		}
		catch (IllegalArgumentException ex) {
			throw cannotCreate(type, returnType, ex);
		}
	}

	private static IllegalStateException cannotCreate(Class<?> type, Class<?> returnType, Exception cause) {
		return new IllegalStateException(
				"@AvpPostFilter cannot create a filtered " + type.getName() + " for the declared return type "
						+ returnType.getName() + ". Declare an interface such as List, Set, Collection or Map instead.",
				cause);
	}

	private static boolean isSupported(Class<?> type) {
		return type == Object.class || type.isArray() || Collection.class.isAssignableFrom(type)
				|| Map.class.isAssignableFrom(type) || Optional.class.isAssignableFrom(type) || type == Stream.class;
	}

	private static IllegalStateException unsupported(Class<?> type) {
		return new IllegalStateException("@AvpPostFilter supports Collection, array, Map, Optional and Stream return"
				+ " values, got " + type.getName() + ". Supported: "
				+ Arrays.asList("Collection", "array", "Map", "Optional", "Stream"));
	}

	private Authentication authentication() {
		Authentication authentication = this.securityContextHolderStrategy.getContext().getAuthentication();
		if (authentication == null) {
			throw new AuthenticationCredentialsNotFoundException(
					"An Authentication object was not found in the SecurityContext");
		}
		return authentication;
	}

	private AuthorizationDeniedException unauthenticated(Authentication authentication, MethodInvocation invocation,
			AvpExpressionEvaluator.Attributes attributes) {
		String action = attributes.action() != null ? attributes.action() : "Unknown";
		AvpAuthorizationResult decision = AvpAuthorizationResult.unauthenticated(action,
				EntityRef.of("Unknown", "post-filter"));
		AuthorizationDeniedException denied = new AuthorizationDeniedException("no authenticated principal", decision);
		AuthorizationObservationContext<MethodInvocation> observationContext = new AuthorizationObservationContext<>(
				invocation);
		observationContext.setAuthentication(authentication);
		observationContext.setAuthorizationResult(decision);
		Observation observation = Observation.createNotStarted(new AuthorizationObservationConvention(),
				() -> observationContext, this.observationRegistry).start();
		Observation.Scope scope = observation.openScope();
		try {
			this.authorizationEventPublisher.publishAuthorizationEvent(() -> authentication, invocation, decision);
			observation.error(denied);
		}
		catch (RuntimeException | Error ex) {
			observation.error(ex);
			throw ex;
		}
		finally {
			scope.close();
			observation.stop();
		}
		return denied;
	}

	private List<Object> filterQueries(List<Object> elements, Function<Object, AuthorizationQuery> query,
			VerifiedPermissionsAuthorizer authorizer, Authentication authentication, MethodInvocation invocation) {
		MethodInvocationResult observationObject = new MethodInvocationResult(invocation, elements);
		AuthorizationObservationContext<MethodInvocationResult> observationContext = new AuthorizationObservationContext<>(
				observationObject);
		observationContext.setAuthentication(authentication);
		Observation observation = Observation.createNotStarted(new AuthorizationObservationConvention(),
				() -> observationContext, this.observationRegistry).start();
		Observation.Scope scope = observation.openScope();
		try {
			List<AuthorizationQuery> queries = elements.stream().map(query).toList();
			List<AvpAuthorizationResult> results = authorizer.authorizeAll(authentication, queries);
			List<Object> allowed = new ArrayList<>();
			boolean granted = true;
			for (int i = 0; i < elements.size(); i++) {
				AvpAuthorizationResult result = results.get(i);
				this.authorizationEventPublisher.publishAuthorizationEvent(() -> authentication,
						new MethodInvocationResult(invocation, elements.get(i)), result);
				if (result.isUnauthenticated()) {
					throw new AuthorizationDeniedException(String.valueOf(result.getReason()), result);
				}
				if (result.isGranted()) {
					allowed.add(elements.get(i));
				}
				else {
					granted = false;
				}
			}
			AuthorizationDecision decision = new AuthorizationDecision(granted);
			observationContext.setAuthorizationResult(decision);
			return allowed;
		}
		catch (Throwable ex) {
			observation.error(ex);
			throw ex;
		}
		finally {
			scope.close();
			observation.stop();
		}
	}

	/**
	 * Filters a stream lazily, pulling and authorizing at most one batch of {@code MAX_BATCH_SIZE} elements at a time,
	 * so large or unbounded streams are never buffered whole. Closing the result closes the source.
	 */
	private static Stream<Object> lazilyFiltered(Stream<?> source, Function<List<Object>, List<Object>> filter) {
		Iterator<?> iterator = source.iterator();
		Iterator<Object> filtered = new Iterator<>() {
			private Iterator<Object> current = Collections.emptyIterator();

			@Override
			public boolean hasNext() {
				while (!current.hasNext() && iterator.hasNext()) {
					List<Object> chunk = new ArrayList<>(VerifiedPermissionsRequestFactory.MAX_BATCH_SIZE);
					while (chunk.size() < VerifiedPermissionsRequestFactory.MAX_BATCH_SIZE && iterator.hasNext()) {
						chunk.add(iterator.next());
					}
					current = filter.apply(chunk).iterator();
				}
				return current.hasNext();
			}

			@Override
			public Object next() {
				if (!hasNext()) {
					throw new NoSuchElementException();
				}
				return current.next();
			}
		};
		return StreamSupport.stream(Spliterators.spliteratorUnknownSize(filtered, Spliterator.ORDERED), false)
				.onClose(source::close);
	}

	public void setSecurityContextHolderStrategy(SecurityContextHolderStrategy securityContextHolderStrategy) {
		Assert.notNull(securityContextHolderStrategy, "securityContextHolderStrategy must not be null");
		this.securityContextHolderStrategy = securityContextHolderStrategy;
	}

	public void setObservationRegistry(ObservationRegistry observationRegistry) {
		Assert.notNull(observationRegistry, "observationRegistry must not be null");
		this.observationRegistry = observationRegistry;
	}

	public void setAuthorizationEventPublisher(AuthorizationEventPublisher authorizationEventPublisher) {
		Assert.notNull(authorizationEventPublisher, "authorizationEventPublisher must not be null");
		this.authorizationEventPublisher = authorizationEventPublisher;
	}

	public void setOrder(int order) {
		this.order = order;
	}

	@Override
	public int getOrder() {
		return order;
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
