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

import io.awspring.cloud.verifiedpermissions.VerifiedPermissionsRequestFactory;
import io.awspring.cloud.verifiedpermissions.security.AuthorizationQuery;
import io.awspring.cloud.verifiedpermissions.security.AvpAuthorizationResult;
import io.awspring.cloud.verifiedpermissions.security.VerifiedPermissionsAuthorizer;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.lang.reflect.TypeVariable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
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
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.authorization.method.AuthorizationAdvisor;
import org.springframework.security.authorization.method.AuthorizationInterceptorsOrder;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.util.Assert;
import org.springframework.util.function.SingletonSupplier;

/**
 * Applies {@link AvpPostFilter} to blocking methods. Runs right after Spring Security's own {@code @PostFilter}. Like
 * {@code @PostFilter}, it filters without publishing authorization events or observations.
 * <p>
 * The declared return type must be {@code Collection}, {@code List}, {@code Set}, {@code SortedSet},
 * {@code NavigableSet}, {@code Map}, {@code SortedMap}, {@code NavigableMap}, {@code Optional}, {@code Stream} or an
 * array; other return types are rejected before the method runs. The allowed elements are returned in a new list, or in
 * a new set or map of the same kind as the returned one.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
public final class AvpPostFilterMethodInterceptor implements AuthorizationAdvisor {

	private static final Set<Class<?>> SUPPORTED_RETURN_TYPES = Set.of(Collection.class, List.class, Set.class,
			SortedSet.class, NavigableSet.class, Map.class, SortedMap.class, NavigableMap.class, Optional.class,
			Stream.class);

	private final Supplier<VerifiedPermissionsAuthorizer> authorizer;

	private final AvpExpressionEvaluator evaluator;

	private final Pointcut pointcut = AvpMethodSecurityAdvisors.pointcut(AvpPostFilter.class);

	private int order = AuthorizationInterceptorsOrder.POST_FILTER.getOrder() - 1;

	private SecurityContextHolderStrategy securityContextHolderStrategy = SecurityContextHolder
			.getContextHolderStrategy();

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
		AvpExpressionEvaluator.Attributes attributes = evaluator.filterAttributes(invocation);
		if (attributes == null) {
			return invocation.proceed();
		}
		Method method = invocation.getMethod();
		if (!isSupported(method)) {
			throw new IllegalStateException("@AvpPostFilter supports the declared return types Collection, List, Set,"
					+ " SortedSet, NavigableSet, Map, SortedMap, NavigableMap, Optional, Stream and arrays, got "
					+ method.getGenericReturnType().getTypeName() + " on " + method);
		}
		Authentication authentication = authentication();
		VerifiedPermissionsAuthorizer authorizer = this.authorizer.get();
		if (!authorizer.isAuthenticated(authentication)) {
			String action = attributes instanceof AvpExpressionEvaluator.Filter filter ? filter.action() : null;
			throw new AuthorizationDeniedException("no authenticated principal",
					AvpAuthorizationResult.unauthenticated(action, null));
		}
		Object result = invocation.proceed();
		if (result == null) {
			return null;
		}
		Function<Object, AuthorizationQuery> query = queries(result, attributes, authentication, invocation);
		return filter(result, elements -> allowed(elements, query, authorizer, authentication));
	}

	private static boolean isSupported(Method method) {
		Class<?> type = method.getReturnType();
		return !(method.getGenericReturnType() instanceof TypeVariable<?>)
				&& (type.isArray() || SUPPORTED_RETURN_TYPES.contains(type));
	}

	/**
	 * Returns the function that turns one element into its authorization query. For a map, the element is the
	 * {@code Map.Entry} and its value is the resource of the {@code action} form.
	 */
	private Function<Object, AuthorizationQuery> queries(Object result, AvpExpressionEvaluator.Attributes attributes,
			Authentication authentication, MethodInvocation invocation) {
		Supplier<EvaluationContext> context = SingletonSupplier
				.of(() -> evaluator.filterContext(() -> authentication, invocation));
		if (attributes instanceof AvpExpressionEvaluator.Query query) {
			return element -> AvpExpressionEvaluator.evaluateFilterQuery(query, context.get(), element);
		}
		if (attributes instanceof AvpExpressionEvaluator.Filter filter) {
			Function<Object, Object> resource = result instanceof Map
					? element -> ((Map.Entry<?, ?>) element).getValue()
					: Function.identity();
			if (filter.context() == null) {
				return element -> new AuthorizationQuery(filter.action(), resource.apply(element), Map.of());
			}
			return element -> new AuthorizationQuery(filter.action(), resource.apply(element),
					AvpExpressionEvaluator.evaluateFilterContext(filter, context.get(), element));
		}
		throw new IllegalStateException("Cannot filter with " + attributes);
	}

	private static Object filter(Object result, Function<List<Object>, List<Object>> filter) {
		if (result instanceof Collection<?> collection) {
			List<Object> allowed = filter.apply(new ArrayList<>(collection));
			Collection<Object> filtered = collection instanceof Set
					? CollectionFactory.createApproximateCollection(collection, allowed.size())
					: new ArrayList<>(allowed.size());
			filtered.addAll(allowed);
			return filtered;
		}
		if (result instanceof Map<?, ?> map) {
			List<Object> allowed = filter.apply(new ArrayList<>(map.entrySet()));
			Map<Object, Object> filtered = CollectionFactory.createApproximateMap(map, allowed.size());
			for (Object element : allowed) {
				Map.Entry<?, ?> entry = (Map.Entry<?, ?>) element;
				filtered.put(entry.getKey(), entry.getValue());
			}
			return filtered;
		}
		if (result instanceof Optional<?> optional) {
			return optional.isPresent() && !filter.apply(List.of(optional.get())).isEmpty() ? optional
					: Optional.empty();
		}
		if (result instanceof Stream<?> stream) {
			return lazilyFiltered(stream, filter);
		}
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

	private Authentication authentication() {
		Authentication authentication = this.securityContextHolderStrategy.getContext().getAuthentication();
		if (authentication == null) {
			throw new AuthenticationCredentialsNotFoundException(
					"An Authentication object was not found in the SecurityContext");
		}
		return authentication;
	}

	private static List<Object> allowed(List<Object> elements, Function<Object, AuthorizationQuery> query,
			VerifiedPermissionsAuthorizer authorizer, Authentication authentication) {
		List<AuthorizationQuery> queries = elements.stream().map(query).toList();
		List<AvpAuthorizationResult> results = authorizer.authorizeAll(authentication, queries);
		List<Object> allowed = new ArrayList<>();
		for (int i = 0; i < elements.size(); i++) {
			AvpAuthorizationResult result = results.get(i);
			if (result.isUnauthenticated()) {
				throw new AuthorizationDeniedException(String.valueOf(result.getReason()), result);
			}
			if (result.isGranted()) {
				allowed.add(elements.get(i));
			}
		}
		return allowed;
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
