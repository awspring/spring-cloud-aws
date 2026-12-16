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
import io.awspring.cloud.verifiedpermissions.cache.DecisionCache;
import io.awspring.cloud.verifiedpermissions.cache.DecisionCacheKey;
import io.awspring.cloud.verifiedpermissions.cache.NoOpDecisionCache;
import io.awspring.cloud.verifiedpermissions.mapping.DefaultEntityGraphResolver;
import io.awspring.cloud.verifiedpermissions.mapping.EntityGraphResolver;
import io.awspring.cloud.verifiedpermissions.mapping.EntityLoader;
import io.awspring.cloud.verifiedpermissions.mapping.EntityResolver;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Function;
import java.util.function.Supplier;
import org.aopalliance.intercept.MethodInvocation;
import org.jspecify.annotations.Nullable;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.util.Assert;

/**
 * Blocking Spring Security authorization facade for Amazon Verified Permissions.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
public class VerifiedPermissionsAuthorizer {

	private final VerifiedPermissionsOperations operations;
	private final RequestAssembler assembler;
	private final PolicyStoreResolver policyStoreResolver;
	private final TokenModeResolver tokenModeResolver;
	private final DecisionCache decisionCache;
	private final RequestAuthorizationStateStore requestStateStore = new RequestAuthorizationStateStore();
	private final DecisionOwnership decisionOwnership = new DecisionOwnership();
	private final Duration cacheTtl;
	private final Duration tokenExpirySkew;
	private final boolean requestDeduplicationEnabled;
	private SecurityContextHolderStrategy securityContextHolderStrategy = SecurityContextHolder
			.getContextHolderStrategy();
	private VerifiedPermissionsRequestFactory requestFactory = new VerifiedPermissionsRequestFactory();

	public VerifiedPermissionsAuthorizer(VerifiedPermissionsOperations operations, PrincipalResolver principalResolver,
			List<EntityResolver> entityResolvers) {
		this(operations, principalResolver, entityResolvers, List.of(), new DefaultEntityGraphResolver(List.of(), 2),
				List.of(), List.of(), call -> new PolicyStoreTarget("default", null), call -> TokenMode.ENTITY,
				new NoOpDecisionCache(), Duration.ofSeconds(10), Duration.ofSeconds(5), true);
	}

	public VerifiedPermissionsAuthorizer(VerifiedPermissionsOperations operations, PrincipalResolver principalResolver,
			List<EntityResolver> entityResolvers, List<EntityLoader> entityLoaders, EntityGraphResolver graphResolver,
			List<PrincipalEntityContributor> principalContributors, List<ContextProvider> contextProviders,
			PolicyStoreResolver policyStoreResolver, TokenModeResolver tokenModeResolver, DecisionCache decisionCache,
			Duration cacheTtl, Duration tokenExpirySkew, boolean requestDeduplicationEnabled) {
		Assert.notNull(operations, "operations must not be null");
		Assert.notNull(principalResolver, "principalResolver must not be null");
		Assert.notNull(entityResolvers, "entityResolvers must not be null");
		Assert.noNullElements(entityResolvers, "entityResolvers must not contain null elements");
		Assert.notNull(entityLoaders, "entityLoaders must not be null");
		Assert.noNullElements(entityLoaders, "entityLoaders must not contain null elements");
		Assert.notNull(graphResolver, "graphResolver must not be null");
		Assert.notNull(principalContributors, "principalContributors must not be null");
		Assert.noNullElements(principalContributors, "principalContributors must not contain null elements");
		Assert.notNull(contextProviders, "contextProviders must not be null");
		Assert.noNullElements(contextProviders, "contextProviders must not contain null elements");
		Assert.notNull(policyStoreResolver, "policyStoreResolver must not be null");
		Assert.notNull(tokenModeResolver, "tokenModeResolver must not be null");
		Assert.notNull(decisionCache, "decisionCache must not be null");
		Assert.notNull(cacheTtl, "cacheTtl must not be null");
		Assert.isTrue(!cacheTtl.isZero() && !cacheTtl.isNegative(), "cacheTtl must be positive");
		Assert.notNull(tokenExpirySkew, "tokenExpirySkew must not be null");
		Assert.isTrue(!tokenExpirySkew.isNegative(), "tokenExpirySkew must not be negative");
		this.operations = operations;
		this.assembler = new RequestAssembler(principalResolver, principalContributors, entityResolvers, entityLoaders,
				graphResolver, contextProviders);
		this.policyStoreResolver = policyStoreResolver;
		this.tokenModeResolver = tokenModeResolver;
		this.decisionCache = decisionCache;
		this.cacheTtl = cacheTtl;
		this.tokenExpirySkew = tokenExpirySkew;
		this.requestDeduplicationEnabled = requestDeduplicationEnabled;
	}

	public void setSecurityContextHolderStrategy(SecurityContextHolderStrategy strategy) {
		Assert.notNull(strategy, "securityContextHolderStrategy must not be null");
		this.securityContextHolderStrategy = strategy;
	}

	/**
	 * Sets the factory used to build decision cache keys. Keys are digests of the request this factory builds, so it
	 * should be the factory the {@link VerifiedPermissionsOperations} uses to call Verified Permissions.
	 * @param requestFactory the request factory
	 */
	public void setRequestFactory(VerifiedPermissionsRequestFactory requestFactory) {
		Assert.notNull(requestFactory, "requestFactory must not be null");
		this.requestFactory = requestFactory;
	}

	public AvpAuthorizationResult authorize(String action, Object resource) {
		return authorize(currentAuthentication(), action, resource, Map.of());
	}

	public AvpAuthorizationResult authorize(String action, String resourceType, Object resourceId) {
		return authorize(currentAuthentication(), action, EntityRef.of(resourceType, resourceId), Map.of());
	}

	public AvpAuthorizationResult authorize(@Nullable Authentication authentication, String action, Object resource,
			Map<String, ?> context) {
		return authorize(authentication, action, resource, context, null, null, TokenModeOverride.DEFAULT);
	}

	public AvpAuthorizationResult authorize(@Nullable Authentication authentication, String action, Object resource,
			Map<String, ?> context, @Nullable MethodInvocation invocation, @Nullable Object returnObject,
			TokenModeOverride override) {
		return authorize(authentication, new AuthorizationQuery(action, resource, context, returnObject), invocation,
				override);
	}

	/**
	 * Authorizes one advanced query. The principal is always resolved from the supplied authentication.
	 * @param authentication the current authentication, if any
	 * @param query the action, resource, context and additional entities to authorize
	 * @param invocation the method invocation the query belongs to, if any
	 * @param override token mode override for resolving the authenticated principal
	 * @return the authorization result
	 */
	public AvpAuthorizationResult authorize(@Nullable Authentication authentication, AuthorizationQuery query,
			@Nullable MethodInvocation invocation, TokenModeOverride override) {
		return requestStateStore.within(() -> authorizeWithin(authentication, query, invocation, override));
	}

	private AvpAuthorizationResult authorizeWithin(@Nullable Authentication authentication, AuthorizationQuery query,
			@Nullable MethodInvocation invocation, TokenModeOverride override) {
		Pending pending = pending(authentication, query, invocation, override);
		RequestAuthorizationState state = requestDeduplicationEnabled ? requestStateStore.current()
				: new RequestAuthorizationState();
		Prepared prepared = prepare(authentication, pending, state, requestStateStore.currentRequest(), new HashMap<>(),
				invocation, override);
		if (prepared.localResult() != null) {
			return prepared.localResult();
		}
		AuthorizationRequest request = prepared.request();
		AuthorizationOutcome outcome = cached(prepared.key(), authentication, prepared.principal(),
				() -> operations.authorize(prepared.target(), request), state);
		return AvpAuthorizationResult.of(query.action(), prepared.resource().ref(), outcome);
	}

	public boolean isAuthorized(String action, Object resource) {
		return authorize(action, resource).isGranted();
	}

	public boolean isAuthorized(String action, String resourceType, Object resourceId) {
		return authorize(action, resourceType, resourceId).isGranted();
	}

	public Set<String> allowedActions(Object resource, String... actions) {
		return allowedActions(currentAuthentication(), resource, Arrays.asList(actions));
	}

	public Set<String> allowedActions(@Nullable Authentication authentication, Object resource,
			Collection<String> actions) {
		// one snapshot for building the queries and for reading the results, so result i always belongs to action i
		List<String> snapshot = new ArrayList<>(actions);
		List<AuthorizationQuery> queries = snapshot.stream()
				.map(action -> new AuthorizationQuery(action, resource, Map.of(), null)).toList();
		List<AvpAuthorizationResult> results = authorizeBatch(authentication, queries, null, TokenModeOverride.DEFAULT);
		Set<String> allowed = new LinkedHashSet<>();
		for (int i = 0; i < snapshot.size(); i++) {
			if (results.get(i).isGranted()) {
				allowed.add(snapshot.get(i));
			}
		}
		return allowed;
	}

	public <T> List<T> filterAllowed(Collection<? extends T> resources, String action) {
		return filterAllowed(currentAuthentication(), resources, action);
	}

	public <T> List<T> filterAllowed(@Nullable Authentication authentication, Collection<? extends T> resources,
			String action) {
		return filterAllowed(authentication, resources, action, ignored -> Map.of(), null, TokenModeOverride.DEFAULT);
	}

	public <T> List<T> filterAllowed(@Nullable Authentication authentication, Collection<? extends T> resources,
			String action, Function<? super T, Map<String, ?>> context, @Nullable MethodInvocation invocation,
			TokenModeOverride override) {
		// one snapshot for building the queries and for reading the results, so result i always belongs to element i
		List<T> snapshot = new ArrayList<>(resources);
		List<AuthorizationQuery> queries = snapshot.stream()
				.map(resource -> new AuthorizationQuery(action, resource, context.apply(resource), resource)).toList();
		List<AvpAuthorizationResult> results = authorizeBatch(authentication, queries, invocation, override);
		List<T> allowed = new ArrayList<>();
		for (int i = 0; i < snapshot.size(); i++) {
			if (results.get(i).isGranted()) {
				allowed.add(snapshot.get(i));
			}
		}
		return allowed;
	}

	/**
	 * Authorizes several queries for one principal with batched entity loading and batched Verified Permissions calls.
	 * Results are in query order.
	 */
	public List<AvpAuthorizationResult> authorizeAll(@Nullable Authentication authentication,
			List<AuthorizationQuery> queries, @Nullable MethodInvocation invocation, TokenModeOverride override) {
		return authorizeBatch(authentication, queries, invocation, override);
	}

	private List<AvpAuthorizationResult> authorizeBatch(@Nullable Authentication authentication,
			List<AuthorizationQuery> queries, @Nullable MethodInvocation invocation, TokenModeOverride override) {
		return requestStateStore.within(() -> {
			RequestAuthorizationState state = requestDeduplicationEnabled ? requestStateStore.current()
					: new RequestAuthorizationState();
			List<Pending> pending = queries.stream().map(query -> pending(authentication, query, invocation, override))
					.toList();
			if (isUnauthenticated(authentication)) {
				return pending.stream().map(
						item -> AvpAuthorizationResult.unauthenticated(item.query().action(), item.call().resource()))
						.toList();
			}
			assembler.preload(pending.stream()
					.map(item -> new RequestAssembler.Root(item.resource(), item.target(), item.call())).toList(),
					state);
			Object request = requestStateStore.currentRequest();
			Map<PrincipalKey, Optional<PrincipalSource>> principals = new HashMap<>();
			List<Prepared> prepared = pending.stream()
					.map(item -> prepare(authentication, item, state, request, principals, invocation, override))
					.toList();
			Map<GroupKey, List<Prepared>> groups = new LinkedHashMap<>();
			for (Prepared item : prepared) {
				if (item.localResult() == null) {
					groups.computeIfAbsent(
							new GroupKey(item.target(), item.tokenMode(), item.principal(), item.resource().entities()),
							ignored -> new ArrayList<>()).add(item);
				}
			}
			Map<DecisionCacheKey, AuthorizationOutcome> decisions = new LinkedHashMap<>();
			for (Map.Entry<GroupKey, List<Prepared>> entry : groups.entrySet()) {
				Map<DecisionCacheKey, CompletableFuture<AuthorizationOutcome>> pendingDecisions = new LinkedHashMap<>();
				List<OwnedDecision> owned = new ArrayList<>();
				try {
					for (Prepared item : entry.getValue()) {
						if (decisions.containsKey(item.key()) || pendingDecisions.containsKey(item.key())) {
							continue;
						}
						CompletableFuture<AuthorizationOutcome> requestCached = state.decisions().get(item.key());
						if (requestCached != null) {
							pendingDecisions.put(item.key(), requestCached);
							continue;
						}
						AuthorizationOutcome cached = decisionCache.get(item.key());
						if (cached != null) {
							decisions.put(item.key(), cached);
							continue;
						}
						CompletableFuture<AuthorizationOutcome> created = new CompletableFuture<>();
						CompletableFuture<AuthorizationOutcome> existing = state.decisions().putIfAbsent(item.key(),
								created);
						CompletableFuture<AuthorizationOutcome> future = existing == null ? created : existing;
						pendingDecisions.put(item.key(), future);
						if (existing == null) {
							owned.add(new OwnedDecision(item, created));
							decisionOwnership.acquire(created);
						}
					}
					if (!owned.isEmpty()) {
						List<BatchAuthorizationRequest.Item> requestItems = owned.stream()
								.map(decision -> new BatchAuthorizationRequest.Item(decision.item().query().action(),
										decision.item().resource().ref(), decision.item().context(),
										decision.item().resource().entities(), decision.item().query().actionType()))
								.toList();
						List<AuthorizationOutcome> outcomes = operations.authorizeAll(entry.getKey().target(),
								new BatchAuthorizationRequest(entry.getKey().principal(), requestItems, List.of()));
						if (outcomes.size() != owned.size()) {
							throw new IllegalStateException("Verified Permissions returned " + outcomes.size()
									+ " outcomes for " + owned.size() + " authorization items");
						}
						for (int i = 0; i < owned.size(); i++) {
							Prepared item = owned.get(i).item();
							AuthorizationOutcome outcome = outcomes.get(i);
							Duration ttl = ttl(authentication, item.principal());
							if (outcome.errors().isEmpty() && ttl != null) {
								decisionCache.put(item.key(), outcome, ttl);
							}
						}
						for (int i = 0; i < owned.size(); i++) {
							owned.get(i).future().complete(outcomes.get(i));
						}
					}
				}
				catch (Throwable ex) {
					for (OwnedDecision decision : owned) {
						decision.future().completeExceptionally(ex);
						state.decisions().remove(decision.item().key(), decision.future());
					}
					throw ex;
				}
				finally {
					owned.forEach(decision -> decisionOwnership.release(decision.future()));
				}
				pendingDecisions.forEach((key, future) -> decisions.put(key, decisionOwnership.join(key, future)));
			}
			return prepared.stream()
					.map(item -> item.localResult() != null ? item.localResult()
							: AvpAuthorizationResult.of(item.query().action(), item.resource().ref(),
									decisions.get(item.key())))
					.toList();
		});
	}

	private Pending pending(@Nullable Authentication authentication, AuthorizationQuery query,
			@Nullable MethodInvocation invocation, TokenModeOverride override) {
		Object seeded = assembler.seed(query.resource());
		AuthorizationCall unresolved = new AuthorizationCall(authentication, query.action(),
				RequestAssembler.refOf(seeded), invocation, query.returnObject(), override, query.actionType(),
				query.maxDepth());
		PolicyStoreTarget target = policyStoreResolver.resolve(unresolved);
		TokenMode tokenMode = override.apply(tokenModeResolver.resolve(unresolved));
		return new Pending(query, seeded, unresolved, target, tokenMode);
	}

	private Prepared prepare(@Nullable Authentication authentication, Pending pending, RequestAuthorizationState state,
			@Nullable Object request, Map<PrincipalKey, Optional<PrincipalSource>> principals,
			@Nullable MethodInvocation invocation, TokenModeOverride override) {
		AuthorizationQuery query = pending.query();
		PolicyStoreTarget target = pending.target();
		TokenMode tokenMode = pending.tokenMode();
		if (isUnauthenticated(authentication)) {
			EntityRef ref = RequestAssembler.refOf(pending.resource());
			RequestAssembler.Resource resource = new RequestAssembler.Resource(ref, List.of(), true);
			return new Prepared(query, target, tokenMode, PrincipalSource.entity(EntityRef.of("Unknown", "anonymous")),
					resource, Map.of(), null, null, AvpAuthorizationResult.unauthenticated(query.action(), ref));
		}
		RequestAssembler.Resource resource = assembler.resource(pending.resource(), target, pending.call(), state);
		if (!resource.found()) {
			return new Prepared(query, target, tokenMode, PrincipalSource.entity(EntityRef.of("Unknown", "missing")),
					resource, Map.of(), null, null,
					AvpAuthorizationResult.denied(query.action(), resource.ref(), "resource not found"));
		}
		AuthorizationCall call = new AuthorizationCall(authentication, query.action(), resource.ref(), invocation,
				query.returnObject(), override, query.actionType(), query.maxDepth());
		PrincipalSource principal = principals
				.computeIfAbsent(new PrincipalKey(target, tokenMode, query.maxDepth()),
						key -> Optional.ofNullable(assembler.principal(authentication, tokenMode, target, call)))
				.orElse(null);
		if (principal == null) {
			return new Prepared(query, target, tokenMode, PrincipalSource.entity(EntityRef.of("Unknown", "anonymous")),
					resource, Map.of(), null, null,
					AvpAuthorizationResult.unauthenticated(query.action(), resource.ref()));
		}
		checkQueryEntities(target, principal, query.entities());
		Map<String, @Nullable Object> context = assembler.context(call, query.context(), request);
		List<Entity> entities = new ArrayList<>(resource.entities());
		entities.addAll(query.entities());
		RequestAssembler.Resource requestResource = new RequestAssembler.Resource(resource.ref(), entities, true);
		AuthorizationRequest authorizationRequest = assembler.request(principal, query.action(), query.actionType(),
				requestResource, context);
		DecisionCacheKey key = DecisionCacheKey.of(target, authorizationRequest, requestFactory);
		return new Prepared(query, target, tokenMode, principal, requestResource, context, authorizationRequest, key,
				null);
	}

	private AuthorizationOutcome cached(DecisionCacheKey key, @Nullable Authentication authentication,
			PrincipalSource principal, Supplier<AuthorizationOutcome> invocation, RequestAuthorizationState state) {
		AuthorizationOutcome cached = decisionCache.get(key);
		if (cached != null) {
			return cached;
		}
		CompletableFuture<AuthorizationOutcome> created = new CompletableFuture<>();
		CompletableFuture<AuthorizationOutcome> existing = state.decisions().putIfAbsent(key, created);
		if (existing != null) {
			return decisionOwnership.join(key, existing);
		}
		decisionOwnership.acquire(created);
		try {
			AuthorizationOutcome outcome = invocation.get();
			Duration ttl = ttl(authentication, principal);
			if (outcome.errors().isEmpty() && ttl != null) {
				decisionCache.put(key, outcome, ttl);
			}
			created.complete(outcome);
			return outcome;
		}
		catch (Throwable ex) {
			// Throwable, not RuntimeException: an undeclared checked exception (Kotlin, sneaky throws) must not leave
			// a pending future that later callers in the same request would wait on forever
			created.completeExceptionally(ex);
			state.decisions().remove(key, created);
			throw ex;
		}
		finally {
			decisionOwnership.release(created);
		}
	}

	private static final class DecisionOwnership {

		private final ThreadLocal<Set<CompletableFuture<AuthorizationOutcome>>> owned = new ThreadLocal<>();

		void acquire(CompletableFuture<AuthorizationOutcome> future) {
			Set<CompletableFuture<AuthorizationOutcome>> current = owned.get();
			if (current == null) {
				current = new HashSet<>();
				owned.set(current);
			}
			current.add(future);
		}

		void release(CompletableFuture<AuthorizationOutcome> future) {
			Set<CompletableFuture<AuthorizationOutcome>> current = owned.get();
			if (current == null) {
				return;
			}
			current.remove(future);
			if (current.isEmpty()) {
				owned.remove();
			}
		}

		AuthorizationOutcome join(DecisionCacheKey key, CompletableFuture<AuthorizationOutcome> future) {
			Set<CompletableFuture<AuthorizationOutcome>> current = owned.get();
			if (!future.isDone() && current != null && current.contains(future)) {
				throw new IllegalStateException("Authorization re-entered an incomplete decision for " + key);
			}
			try {
				return future.join();
			}
			catch (CompletionException e) {
				throw e.getCause() instanceof RuntimeException runtime ? runtime : e;
			}
		}
	}

	/**
	 * Returns how long a decision may be cached, or {@code null} when it must not be cached. Entity decisions use the
	 * configured TTL. Token decisions are capped at the token's {@code exp} claim minus the skew; that claim is an
	 * absolute instant, so it is the only place the wall clock is read, once, before the decision is stored.
	 */
	@Nullable
	private Duration ttl(@Nullable Authentication authentication, PrincipalSource principal) {
		Duration ttl = cacheTtl;
		if (!(principal instanceof PrincipalSource.EntityPrincipal)) {
			Instant tokenExpiresAt = DefaultPrincipalResolver.tokenExpiry(authentication, tokenValue(principal));
			if (tokenExpiresAt == null) {
				return null;
			}
			Duration untilTokenExpiry = Duration.between(Instant.now(), tokenExpiresAt.minus(tokenExpirySkew));
			if (untilTokenExpiry.compareTo(ttl) < 0) {
				ttl = untilTokenExpiry;
			}
		}
		return ttl.isZero() || ttl.isNegative() ? null : ttl;
	}

	/**
	 * Rejects query entities that would redefine the authenticated principal, one of its related entities, or a group
	 * they belong to. Entities with the same reference are merged into one, so such an entity could otherwise add
	 * groups or attributes to the principal for this call, for example by placing {@code Role::"USER"} inside
	 * {@code Role::"ADMIN"}.
	 */
	private static void checkQueryEntities(PolicyStoreTarget target, PrincipalSource principal, List<Entity> entities) {
		if (entities.isEmpty() || !(principal instanceof PrincipalSource.EntityPrincipal entityPrincipal)) {
			return;
		}
		Set<EntityRef> principalRefs = new HashSet<>();
		List<Entity> principalEntities = new ArrayList<>(entityPrincipal.relatedEntities());
		principalEntities.add(entityPrincipal.principal());
		for (Entity entity : principalEntities) {
			principalRefs.add(target.qualify(entity.ref()));
			entity.parents().forEach(parent -> principalRefs.add(target.qualify(parent)));
		}
		for (Entity entity : entities) {
			if (principalRefs.contains(target.qualify(entity.ref()))) {
				throw new IllegalArgumentException("AuthorizationQuery entity " + entity.ref()
						+ " is the authenticated principal, one of its related entities, or one of their groups."
						+ " Principal entities come from the PrincipalResolver and PrincipalEntityContributor beans"
						+ " and cannot be set by a query.");
			}
		}
	}

	private static String tokenValue(PrincipalSource principal) {
		if (principal instanceof PrincipalSource.IdentityToken token) {
			return token.token();
		}
		return ((PrincipalSource.AccessToken) principal).token();
	}

	private record Pending(AuthorizationQuery query, Object resource, AuthorizationCall call, PolicyStoreTarget target,
			TokenMode tokenMode) {
	}

	private record PrincipalKey(PolicyStoreTarget target, TokenMode tokenMode, int maxDepth) {
	}

	private record GroupKey(PolicyStoreTarget target, TokenMode tokenMode, PrincipalSource principal,
			List<Entity> entityScope) {
		GroupKey {
			entityScope = List.copyOf(entityScope);
		}
	}

	private record OwnedDecision(Prepared item, CompletableFuture<AuthorizationOutcome> future) {
	}

	private record Prepared(AuthorizationQuery query, PolicyStoreTarget target, TokenMode tokenMode,
			PrincipalSource principal, RequestAssembler.Resource resource, Map<String, @Nullable Object> context,
			@Nullable AuthorizationRequest request, @Nullable DecisionCacheKey key,
			@Nullable AvpAuthorizationResult localResult) {
	}

	@Nullable
	private Authentication currentAuthentication() {
		return securityContextHolderStrategy.getContext().getAuthentication();
	}

	private static boolean isUnauthenticated(@Nullable Authentication authentication) {
		return authentication == null || !authentication.isAuthenticated()
				|| authentication instanceof AnonymousAuthenticationToken;
	}
}
