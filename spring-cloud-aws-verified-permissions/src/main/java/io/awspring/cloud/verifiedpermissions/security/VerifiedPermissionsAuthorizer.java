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
package io.awspring.cloud.verifiedpermissions.security;

import io.awspring.cloud.verifiedpermissions.AuthorizationOutcome;
import io.awspring.cloud.verifiedpermissions.AuthorizationRequest;
import io.awspring.cloud.verifiedpermissions.BatchAuthorizationRequest;
import io.awspring.cloud.verifiedpermissions.Entity;
import io.awspring.cloud.verifiedpermissions.EntityRef;
import io.awspring.cloud.verifiedpermissions.PolicyStoreTarget;
import io.awspring.cloud.verifiedpermissions.PrincipalSource;
import io.awspring.cloud.verifiedpermissions.VerifiedPermissionsOperations;
import io.awspring.cloud.verifiedpermissions.VerifiedPermissionsRequestFactory;
import io.awspring.cloud.verifiedpermissions.mapping.AnnotatedEntityResolver;
import io.awspring.cloud.verifiedpermissions.mapping.EntityResolver;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.security.authentication.AuthenticationTrustResolver;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.util.Assert;
import software.amazon.awssdk.services.verifiedpermissions.model.EntityIdentifier;
import software.amazon.awssdk.services.verifiedpermissions.model.EntityItem;

/**
 * Blocking Spring Security authorization facade for Amazon Verified Permissions.
 * <p>
 * The principal always comes from the Spring Security {@link Authentication}, through the {@link PrincipalResolver}; a
 * query cannot override it. Each {@link AuthorizationQuery} becomes one Verified Permissions request, and several
 * queries become one batch call, which the request factory splits into chunks of
 * {@value VerifiedPermissionsRequestFactory#MAX_BATCH_SIZE} items. Resources and additional entities are sent as given.
 * <p>
 * In {@link TokenMode#ENTITY entity mode}, a resource or additional entity must not have the wire identifier of the
 * authenticated principal, one of its related entities, or one of their direct parents (groups), so request data cannot
 * redefine the caller. Such a request fails with an {@link IllegalArgumentException}; pass the resource as an
 * {@link EntityRef} instead. Callers that are not authenticated are denied without calling Verified Permissions.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
public class VerifiedPermissionsAuthorizer {

	private final VerifiedPermissionsOperations operations;

	private final VerifiedPermissionsRequestFactory requestFactory;

	private final PolicyStoreTarget target;

	private final TokenMode tokenMode;

	private final PrincipalResolver principalResolver;

	private final List<EntityResolver> entityResolvers;

	private AuthenticationTrustResolver trustResolver = new AuthenticationTrustResolverImpl();

	private SecurityContextHolderStrategy securityContextHolderStrategy = SecurityContextHolder
			.getContextHolderStrategy();

	/**
	 * Creates an authorizer in {@link TokenMode#ENTITY entity mode} with the {@link DefaultPrincipalResolver} and the
	 * {@link AnnotatedEntityResolver}.
	 * @param operations the operations that send the requests
	 * @param target the policy store and namespace of every request
	 */
	public VerifiedPermissionsAuthorizer(VerifiedPermissionsOperations operations, PolicyStoreTarget target) {
		this(operations, target, TokenMode.ENTITY, new DefaultPrincipalResolver(),
				List.of(new AnnotatedEntityResolver()));
	}

	/**
	 * @param operations the operations that send the requests; their
	 *     {@link VerifiedPermissionsOperations#requestFactory() request factory} is used to compare entity identifiers
	 * @param target the policy store and namespace of every request
	 * @param tokenMode how the principal is sent
	 * @param principalResolver turns the authentication into the principal
	 * @param entityResolvers map resources that are neither an {@link EntityRef} nor an {@link Entity}, tried in order
	 */
	public VerifiedPermissionsAuthorizer(VerifiedPermissionsOperations operations, PolicyStoreTarget target,
			TokenMode tokenMode, PrincipalResolver principalResolver, List<EntityResolver> entityResolvers) {
		Assert.notNull(operations, "operations must not be null");
		Assert.notNull(target, "target must not be null");
		Assert.notNull(tokenMode, "tokenMode must not be null");
		Assert.notNull(principalResolver, "principalResolver must not be null");
		Assert.notNull(entityResolvers, "entityResolvers must not be null");
		Assert.noNullElements(entityResolvers, "entityResolvers must not contain null elements");
		VerifiedPermissionsRequestFactory requestFactory = operations.requestFactory();
		Assert.notNull(requestFactory, "operations requestFactory must not be null");
		this.operations = operations;
		this.requestFactory = requestFactory;
		this.target = target;
		this.tokenMode = tokenMode;
		this.principalResolver = principalResolver;
		this.entityResolvers = List.copyOf(entityResolvers);
	}

	public void setSecurityContextHolderStrategy(SecurityContextHolderStrategy strategy) {
		Assert.notNull(strategy, "securityContextHolderStrategy must not be null");
		this.securityContextHolderStrategy = strategy;
	}

	/**
	 * Sets the resolver that decides whether an authentication is authenticated and not anonymous. The default is
	 * {@link AuthenticationTrustResolverImpl}.
	 * @param trustResolver the trust resolver
	 */
	public void setAuthenticationTrustResolver(AuthenticationTrustResolver trustResolver) {
		Assert.notNull(trustResolver, "trustResolver must not be null");
		this.trustResolver = trustResolver;
	}

	/**
	 * Returns whether the authentication may be authorized at all: it must be authenticated and not anonymous. Every
	 * other caller is denied without calling Verified Permissions.
	 * @param authentication the authentication, if any
	 * @return {@code true} when the authentication is authenticated and not anonymous
	 */
	public boolean isAuthenticated(@Nullable Authentication authentication) {
		return trustResolver.isAuthenticated(authentication);
	}

	/**
	 * Authorizes the current authentication to perform the action on the resource.
	 * @param action the action id
	 * @param resource an {@link EntityRef}, an {@link Entity}, or an object an {@link EntityResolver} maps
	 * @return the authorization result
	 */
	public AvpAuthorizationResult authorize(String action, Object resource) {
		return authorize(currentAuthentication(), action, resource, Map.of());
	}

	/**
	 * Authorizes the current authentication to perform the action on the resource with the given type and id.
	 * @param action the action id
	 * @param resourceType the resource entity type
	 * @param resourceId the resource entity id
	 * @return the authorization result
	 */
	public AvpAuthorizationResult authorize(String action, String resourceType, Object resourceId) {
		return authorize(currentAuthentication(), action, EntityRef.of(resourceType, resourceId), Map.of());
	}

	/**
	 * Authorizes the authentication to perform the action on the resource.
	 * @param authentication the authentication, if any
	 * @param action the action id
	 * @param resource an {@link EntityRef}, an {@link Entity}, or an object an {@link EntityResolver} maps
	 * @param context the Cedar context
	 * @return the authorization result
	 */
	public AvpAuthorizationResult authorize(@Nullable Authentication authentication, String action, Object resource,
			Map<String, ?> context) {
		return authorize(authentication, new AuthorizationQuery(action, resource, context));
	}

	/**
	 * Authorizes one query with one Verified Permissions request.
	 * @param authentication the authentication, if any
	 * @param query the action, resource, context and additional entities to authorize
	 * @return the authorization result
	 */
	public AvpAuthorizationResult authorize(@Nullable Authentication authentication, AuthorizationQuery query) {
		Assert.notNull(query, "query must not be null");
		return authorizeAll(authentication, List.of(query)).get(0);
	}

	/**
	 * Authorizes several queries for one principal. One query is sent as a single request, several as one batch call.
	 * @param authentication the authentication, if any
	 * @param queries the queries to authorize
	 * @return one result per query, in query order
	 */
	public List<AvpAuthorizationResult> authorizeAll(@Nullable Authentication authentication,
			List<AuthorizationQuery> queries) {
		Assert.notNull(queries, "queries must not be null");
		Assert.noNullElements(queries, "queries must not contain null elements");
		List<AuthorizationQuery> items = List.copyOf(queries);
		if (items.isEmpty()) {
			return List.of();
		}
		List<MappedResource> resources = items.stream().map(query -> resource(query.resource())).toList();
		PrincipalSource principal = authentication != null && isAuthenticated(authentication)
				? principalResolver.resolve(authentication, tokenMode)
				: null;
		if (principal == null) {
			List<AvpAuthorizationResult> results = new ArrayList<>(items.size());
			for (int i = 0; i < items.size(); i++) {
				results.add(AvpAuthorizationResult.unauthenticated(items.get(i).action(), resources.get(i).ref()));
			}
			return results;
		}
		List<List<Entity>> entities = new ArrayList<>(items.size());
		for (int i = 0; i < items.size(); i++) {
			List<Entity> itemEntities = new ArrayList<>();
			Entity resourceEntity = resources.get(i).entity();
			if (resourceEntity != null) {
				itemEntities.add(resourceEntity);
			}
			itemEntities.addAll(items.get(i).entities());
			entities.add(itemEntities);
		}
		if (principal instanceof PrincipalSource.EntityPrincipal entityPrincipal) {
			rejectPrincipalEntities(entityPrincipal, entities);
		}
		List<AuthorizationOutcome> outcomes;
		if (items.size() == 1) {
			outcomes = List.of(operations.authorize(target,
					request(principal, items.get(0), resources.get(0).ref(), entities.get(0))));
		}
		else {
			outcomes = authorizeBatch(principal, items, resources, entities);
		}
		if (outcomes.size() != items.size()) {
			throw new IllegalStateException("Verified Permissions returned " + outcomes.size() + " outcomes for "
					+ items.size() + " authorization items");
		}
		List<AvpAuthorizationResult> results = new ArrayList<>(items.size());
		for (int i = 0; i < items.size(); i++) {
			results.add(AvpAuthorizationResult.of(items.get(i).action(), resources.get(i).ref(), outcomes.get(i)));
		}
		return results;
	}

	public boolean isAuthorized(String action, Object resource) {
		return authorize(action, resource).isGranted();
	}

	public boolean isAuthorized(String action, String resourceType, Object resourceId) {
		return authorize(action, resourceType, resourceId).isGranted();
	}

	/**
	 * Returns the actions the current authentication may perform on the resource, asked in one batch call.
	 * @param resource an {@link EntityRef}, an {@link Entity}, or an object an {@link EntityResolver} maps
	 * @param actions the action ids to check
	 * @return the allowed actions, in input order
	 */
	public Set<String> allowedActions(Object resource, String... actions) {
		Assert.notNull(actions, "actions must not be null");
		return allowedActions(currentAuthentication(), resource, Arrays.asList(actions));
	}

	/**
	 * Returns the actions the authentication may perform on the resource, asked in one batch call.
	 * @param authentication the authentication, if any
	 * @param resource an {@link EntityRef}, an {@link Entity}, or an object an {@link EntityResolver} maps
	 * @param actions the action ids to check
	 * @return the allowed actions, in input order
	 */
	public Set<String> allowedActions(@Nullable Authentication authentication, Object resource,
			Collection<String> actions) {
		Assert.notNull(actions, "actions must not be null");
		List<String> candidates = new ArrayList<>(actions);
		List<AvpAuthorizationResult> results = authorizeAll(authentication,
				candidates.stream().map(action -> new AuthorizationQuery(action, resource, Map.of())).toList());
		Set<String> allowed = new LinkedHashSet<>();
		for (int i = 0; i < candidates.size(); i++) {
			if (results.get(i).isGranted()) {
				allowed.add(candidates.get(i));
			}
		}
		return allowed;
	}

	/**
	 * Returns the resources the current authentication may perform the action on, asked in one batch call.
	 * @param resources the resources to check
	 * @param action the action id
	 * @return the allowed resources, in input order
	 */
	public <T> List<T> filterAllowed(Collection<? extends T> resources, String action) {
		return filterAllowed(currentAuthentication(), resources, action);
	}

	/**
	 * Returns the resources the authentication may perform the action on, asked in one batch call.
	 * @param authentication the authentication, if any
	 * @param resources the resources to check
	 * @param action the action id
	 * @return the allowed resources, in input order
	 */
	public <T> List<T> filterAllowed(@Nullable Authentication authentication, Collection<? extends T> resources,
			String action) {
		Assert.notNull(resources, "resources must not be null");
		List<T> candidates = new ArrayList<>(resources);
		List<AvpAuthorizationResult> results = authorizeAll(authentication,
				candidates.stream().map(resource -> new AuthorizationQuery(action, resource, Map.of())).toList());
		List<T> allowed = new ArrayList<>();
		for (int i = 0; i < candidates.size(); i++) {
			if (results.get(i).isGranted()) {
				allowed.add(candidates.get(i));
			}
		}
		return allowed;
	}

	private List<AuthorizationOutcome> authorizeBatch(PrincipalSource principal, List<AuthorizationQuery> queries,
			List<MappedResource> resources, List<List<Entity>> entities) {
		List<BatchAuthorizationRequest.Item> items = new ArrayList<>(queries.size());
		for (int i = 0; i < queries.size(); i++) {
			AuthorizationQuery query = queries.get(i);
			items.add(new BatchAuthorizationRequest.Item(query.action(), resources.get(i).ref(),
					new LinkedHashMap<>(query.context()), entities.get(i), query.actionType()));
		}
		return operations.authorizeAll(target, new BatchAuthorizationRequest(principal, items, List.of()));
	}

	private static AuthorizationRequest request(PrincipalSource principal, AuthorizationQuery query, EntityRef resource,
			List<Entity> entities) {
		return new AuthorizationRequest(principal, query.action(), resource, new LinkedHashMap<>(query.context()),
				entities, query.actionType());
	}

	/**
	 * Maps a query resource to its entity reference and, unless it is an {@link EntityRef}, its entity.
	 */
	private MappedResource resource(Object resource) {
		if (resource instanceof EntityRef ref) {
			return new MappedResource(ref, null);
		}
		if (resource instanceof Entity entity) {
			return new MappedResource(entity.ref(), entity);
		}
		for (EntityResolver resolver : entityResolvers) {
			Entity entity = resolver.resolve(resource);
			if (entity != null) {
				return new MappedResource(entity.ref(), entity);
			}
		}
		throw new IllegalArgumentException("Cannot map " + resource.getClass().getName()
				+ " to a Verified Permissions entity. Annotate it with @AvpEntity, register an EntityResolver bean,"
				+ " or pass an EntityRef.");
	}

	/**
	 * Rejects request entities with the wire identifier of the principal, one of its related entities, or one of their
	 * direct parents. Identifiers come from the request factory, so they match the request that is sent.
	 */
	private void rejectPrincipalEntities(PrincipalSource.EntityPrincipal principal, List<List<Entity>> entities) {
		if (entities.stream().allMatch(List::isEmpty)) {
			return;
		}
		Set<EntityIdentifier> principalIdentifiers = new HashSet<>();
		List<Entity> principalEntities = new ArrayList<>();
		principalEntities.add(principal.principal());
		principalEntities.addAll(principal.relatedEntities());
		for (Entity entity : principalEntities) {
			EntityItem item = requestFactory.entityItem(target, entity);
			principalIdentifiers.add(item.identifier());
			principalIdentifiers.addAll(item.parents());
		}
		for (List<Entity> itemEntities : entities) {
			for (Entity entity : itemEntities) {
				if (principalIdentifiers.contains(requestFactory.entityItem(target, entity).identifier())) {
					throw new IllegalArgumentException("Authorization request entity " + entity.ref()
							+ " has the identifier of the authenticated principal, one of its related entities, or one"
							+ " of their groups. Principal entities come only from the PrincipalResolver; pass such a"
							+ " resource as an EntityRef instead.");
				}
			}
		}
	}

	@Nullable
	private Authentication currentAuthentication() {
		return securityContextHolderStrategy.getContext().getAuthentication();
	}

	private record MappedResource(EntityRef ref, @Nullable Entity entity) {
	}
}
