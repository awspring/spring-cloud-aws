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
import java.util.Iterator;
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
import software.amazon.awssdk.services.verifiedpermissions.model.AttributeValue;
import software.amazon.awssdk.services.verifiedpermissions.model.EntityIdentifier;
import software.amazon.awssdk.services.verifiedpermissions.model.EntityItem;

/**
 * Blocking Spring Security authorization facade for Amazon Verified Permissions.
 * <p>
 * The principal always comes from the Spring Security {@link Authentication}, through the {@link PrincipalResolver}; a
 * query cannot override it. Each {@link AuthorizationQuery} becomes one Verified Permissions request, and several
 * queries become one batch call, which the request factory splits into chunks of its
 * {@link VerifiedPermissionsRequestFactory#getMaxBatchSize() maximum batch size}. Resources and additional entities are
 * sent as given.
 * <p>
 * In {@link TokenMode#ENTITY entity mode}, a resource or additional entity must not have the wire identifier of the
 * authenticated principal, one of its related entities, or one of their direct parents (groups), and an additional
 * entity must not have the identifier of an entity their attributes refer to, so request data cannot redefine the
 * caller or what the policies read about it. Such a request fails with an {@link IllegalArgumentException}; pass the
 * resource as an {@link EntityRef} instead. Callers that are not authenticated are denied without calling Verified
 * Permissions, and before resources are mapped, so entity resolvers do not run for them.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
public class VerifiedPermissionsAuthorizer {

	private static final String PRINCIPAL_RESOURCE_REASON = "resource has the identifier of the authenticated principal, one of"
			+ " its related entities, or one of their groups";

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
			Map<String, ? extends @Nullable Object> context) {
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
	 * @throws IllegalArgumentException when a resource or entity of a query has the identifier of the principal, as
	 *     described in the class documentation
	 */
	public List<AvpAuthorizationResult> authorizeAll(@Nullable Authentication authentication,
			List<AuthorizationQuery> queries) {
		return authorizeQueries(authentication, queries, false);
	}

	/**
	 * Authorizes several queries for one principal, as {@link #authorizeAll} does, for filtering a list of resources. A
	 * query whose resource has the identifier of the authenticated principal, one of its related entities, or one of
	 * their groups is denied, with a reason, instead of failing the whole call, so that, for example, a list of users
	 * can contain the caller. Such a query is not sent. {@link #filterAllowed}, {@link #allowedActions} and
	 * {@code @AvpPostFilter} use this method.
	 * @param authentication the authentication, if any
	 * @param queries the queries to authorize
	 * @return one result per query, in query order
	 * @throws IllegalArgumentException when an additional entity of a query has the identifier of the principal
	 */
	public List<AvpAuthorizationResult> authorizeEach(@Nullable Authentication authentication,
			List<AuthorizationQuery> queries) {
		return authorizeQueries(authentication, queries, true);
	}

	private List<AvpAuthorizationResult> authorizeQueries(@Nullable Authentication authentication,
			List<AuthorizationQuery> queries, boolean denyPrincipalResources) {
		Assert.notNull(queries, "queries must not be null");
		Assert.noNullElements(queries, "queries must not contain null elements");
		List<AuthorizationQuery> items = List.copyOf(queries);
		if (items.isEmpty()) {
			return List.of();
		}
		PrincipalSource principal = authentication != null && isAuthenticated(authentication)
				? principalResolver.resolve(authentication, tokenMode)
				: null;
		if (principal == null) {
			List<AvpAuthorizationResult> results = new ArrayList<>(items.size());
			for (AuthorizationQuery item : items) {
				results.add(AvpAuthorizationResult.unauthenticated(item.action(), knownRef(item.resource())));
			}
			return results;
		}
		List<MappedResource> resources = items.stream().map(query -> resource(query.resource())).toList();
		boolean[] principalResources = principal instanceof PrincipalSource.EntityPrincipal entityPrincipal
				? rejectPrincipalEntities(entityPrincipal, resources, items, denyPrincipalResources)
				: new boolean[items.size()];
		List<AuthorizationQuery> sentItems = new ArrayList<>(items.size());
		List<MappedResource> sentResources = new ArrayList<>(items.size());
		for (int i = 0; i < items.size(); i++) {
			if (!principalResources[i]) {
				sentItems.add(items.get(i));
				sentResources.add(resources.get(i));
			}
		}
		Iterator<AuthorizationOutcome> outcomes = send(principal, sentItems, sentResources).iterator();
		List<AvpAuthorizationResult> results = new ArrayList<>(items.size());
		for (int i = 0; i < items.size(); i++) {
			results.add(principalResources[i]
					? AvpAuthorizationResult.denied(items.get(i).action(), resources.get(i).ref(),
							PRINCIPAL_RESOURCE_REASON)
					: AvpAuthorizationResult.of(items.get(i).action(), resources.get(i).ref(), outcomes.next()));
		}
		return results;
	}

	/**
	 * Sends the queries as one request, or as one batch call when there are several.
	 */
	private List<AuthorizationOutcome> send(PrincipalSource principal, List<AuthorizationQuery> items,
			List<MappedResource> resources) {
		if (items.isEmpty()) {
			return List.of();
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
		return outcomes;
	}

	public boolean isAuthorized(String action, Object resource) {
		return authorize(action, resource).isGranted();
	}

	public boolean isAuthorized(String action, String resourceType, Object resourceId) {
		return authorize(action, resourceType, resourceId).isGranted();
	}

	/**
	 * Returns the actions the current authentication may perform on the resource, asked in one batch call. A resource
	 * with the identifier of the caller or one of its groups is denied instead of failing the call, as in
	 * {@link #authorizeEach}.
	 * @param resource an {@link EntityRef}, an {@link Entity}, or an object an {@link EntityResolver} maps
	 * @param actions the action ids to check
	 * @return the allowed actions, in input order
	 */
	public Set<String> allowedActions(Object resource, String... actions) {
		Assert.notNull(actions, "actions must not be null");
		return allowedActions(currentAuthentication(), resource, Arrays.asList(actions));
	}

	/**
	 * Returns the actions the authentication may perform on the resource, asked in one batch call. A resource with the
	 * identifier of the caller or one of its groups is denied instead of failing the call, as in
	 * {@link #authorizeEach}.
	 * @param authentication the authentication, if any
	 * @param resource an {@link EntityRef}, an {@link Entity}, or an object an {@link EntityResolver} maps
	 * @param actions the action ids to check
	 * @return the allowed actions, in input order
	 */
	public Set<String> allowedActions(@Nullable Authentication authentication, Object resource,
			Collection<String> actions) {
		Assert.notNull(actions, "actions must not be null");
		List<String> candidates = new ArrayList<>(actions);
		List<AvpAuthorizationResult> results = authorizeEach(authentication,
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
	 * Returns the resources the current authentication may perform the action on, asked in one batch call. A resource
	 * with the identifier of the caller or one of its groups is denied instead of failing the call, as in
	 * {@link #authorizeEach}.
	 * @param resources the resources to check
	 * @param action the action id
	 * @return the allowed resources, in input order
	 */
	public <T> List<T> filterAllowed(Collection<? extends T> resources, String action) {
		return filterAllowed(currentAuthentication(), resources, action);
	}

	/**
	 * Returns the resources the authentication may perform the action on, asked in one batch call. A resource with the
	 * identifier of the caller or one of its groups is denied instead of failing the call, as in
	 * {@link #authorizeEach}.
	 * @param authentication the authentication, if any
	 * @param resources the resources to check
	 * @param action the action id
	 * @return the allowed resources, in input order
	 */
	public <T> List<T> filterAllowed(@Nullable Authentication authentication, Collection<? extends T> resources,
			String action) {
		Assert.notNull(resources, "resources must not be null");
		List<T> candidates = new ArrayList<>(resources);
		List<AvpAuthorizationResult> results = authorizeEach(authentication,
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
	 * Returns the identifier of an {@link EntityRef} or {@link Entity} resource without running entity resolvers.
	 */
	@Nullable
	private static EntityRef knownRef(Object resource) {
		return resource instanceof EntityRef ref ? ref : resource instanceof Entity entity ? entity.ref() : null;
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
	 * Rejects request entities that could change what the policies see about the caller. Identifiers come from the
	 * request factory, so they match the request that is sent.
	 * <ul>
	 * <li>No resource or query entity may have the identifier of the principal, one of its related entities, or one of
	 * their direct parents.</li>
	 * <li>No query entity may have the identifier of an entity that their attributes refer to, at any depth: the
	 * {@code PrincipalResolver} returns such entities as related entities. The resource may, because it is the object
	 * being authorized and cannot be sent with its attributes any other way.</li>
	 * </ul>
	 * @param denyPrincipalResources whether a resource with the identifier of the principal, a related entity, or one
	 *     of their groups is reported instead of rejected
	 * @return for each query, whether its resource is such a resource and the query must be denied
	 */
	private boolean[] rejectPrincipalEntities(PrincipalSource.EntityPrincipal principal, List<MappedResource> resources,
			List<AuthorizationQuery> queries, boolean denyPrincipalResources) {
		boolean[] principalResources = new boolean[queries.size()];
		if (resources.stream().allMatch(resource -> resource.entity() == null)
				&& queries.stream().allMatch(query -> query.entities().isEmpty())) {
			return principalResources;
		}
		Set<EntityIdentifier> principalIdentifiers = new HashSet<>();
		Set<EntityIdentifier> referencedIdentifiers = new HashSet<>();
		List<Entity> principalEntities = new ArrayList<>();
		principalEntities.add(principal.principal());
		principalEntities.addAll(principal.relatedEntities());
		for (Entity entity : principalEntities) {
			EntityItem item = requestFactory.entityItem(target, entity);
			principalIdentifiers.add(item.identifier());
			principalIdentifiers.addAll(item.parents());
			item.attributes().values().forEach(value -> addReferences(value, referencedIdentifiers));
		}
		for (int i = 0; i < queries.size(); i++) {
			Entity resource = resources.get(i).entity();
			if (resource != null && hasPrincipalIdentifier(resource, principalIdentifiers)) {
				if (!denyPrincipalResources) {
					throw principalIdentifierUsed(resource);
				}
				principalResources[i] = true;
			}
			for (Entity entity : queries.get(i).entities()) {
				if (hasPrincipalIdentifier(entity, principalIdentifiers)) {
					throw principalIdentifierUsed(entity);
				}
				if (referencedIdentifiers.contains(requestFactory.entityItem(target, entity).identifier())) {
					throw new IllegalArgumentException("Authorization query entity " + entity.ref()
							+ " is an entity that the attributes of the authenticated principal or of one of its"
							+ " related entities refer to. Such entities come only from the PrincipalResolver; return"
							+ " it as a related entity instead.");
				}
			}
		}
		return principalResources;
	}

	private boolean hasPrincipalIdentifier(Entity entity, Set<EntityIdentifier> principalIdentifiers) {
		return principalIdentifiers.contains(requestFactory.entityItem(target, entity).identifier());
	}

	private static IllegalArgumentException principalIdentifierUsed(Entity entity) {
		return new IllegalArgumentException("Authorization request entity " + entity.ref()
				+ " has the identifier of the authenticated principal, one of its related entities, or one"
				+ " of their groups. Principal entities come only from the PrincipalResolver; pass such a"
				+ " resource as an EntityRef instead.");
	}

	/**
	 * Adds the entity identifiers inside a Cedar value, including those nested in sets and records.
	 */
	private static void addReferences(AttributeValue value, Set<EntityIdentifier> identifiers) {
		switch (value.type()) {
		case ENTITY_IDENTIFIER -> identifiers.add(value.entityIdentifier());
		case SET -> value.set().forEach(element -> addReferences(element, identifiers));
		case RECORD -> value.record().values().forEach(element -> addReferences(element, identifiers));
		default -> {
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
