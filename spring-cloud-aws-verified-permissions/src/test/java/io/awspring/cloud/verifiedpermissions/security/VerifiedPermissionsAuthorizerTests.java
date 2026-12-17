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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.awspring.cloud.verifiedpermissions.AuthorizationOutcome;
import io.awspring.cloud.verifiedpermissions.AuthorizationRequest;
import io.awspring.cloud.verifiedpermissions.BatchAuthorizationRequest;
import io.awspring.cloud.verifiedpermissions.Entity;
import io.awspring.cloud.verifiedpermissions.EntityRef;
import io.awspring.cloud.verifiedpermissions.PolicyStoreTarget;
import io.awspring.cloud.verifiedpermissions.PrincipalSource;
import io.awspring.cloud.verifiedpermissions.VerifiedPermissionsOperations;
import io.awspring.cloud.verifiedpermissions.cache.DecisionCache;
import io.awspring.cloud.verifiedpermissions.cache.DecisionCacheKey;
import io.awspring.cloud.verifiedpermissions.cache.NoOpDecisionCache;
import io.awspring.cloud.verifiedpermissions.mapping.DefaultEntityGraphResolver;
import io.awspring.cloud.verifiedpermissions.mapping.EntityGraph;
import io.awspring.cloud.verifiedpermissions.mapping.EntityGraphResolver;
import io.awspring.cloud.verifiedpermissions.mapping.EntityLoadContext;
import io.awspring.cloud.verifiedpermissions.mapping.EntityLoader;
import io.awspring.cloud.verifiedpermissions.mapping.EntityResolver;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.AbstractCollection;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

class VerifiedPermissionsAuthorizerTests {

	private final TestingAuthenticationToken alice = new TestingAuthenticationToken("alice", "pw", "ROLE_USER");

	@Test
	void cachesCompleteDecisionAcrossCallsWhenEnabled() {
		AtomicInteger calls = new AtomicInteger();
		VerifiedPermissionsOperations operations = operations(calls);
		VerifiedPermissionsAuthorizer authorizer = authorizer(operations, List.of(), List.of(),
				new TestDecisionCache());

		assertThat(authorizer.authorize(alice, "ViewPhoto", EntityRef.of("Photo", "1"), Map.of()).isGranted()).isTrue();
		assertThat(authorizer.authorize(alice, "ViewPhoto", EntityRef.of("Photo", "1"), Map.of()).isGranted()).isTrue();

		assertThat(calls).hasValue(1);
	}

	@Test
	void passesBlankActionThrough() {
		List<String> actions = new ArrayList<>();
		VerifiedPermissionsOperations operations = new VerifiedPermissionsOperations() {
			@Override
			public AuthorizationOutcome authorize(PolicyStoreTarget target, AuthorizationRequest request) {
				actions.add(request.action());
				return AuthorizationOutcome.allow("policy");
			}

			@Override
			public List<AuthorizationOutcome> authorizeAll(PolicyStoreTarget target,
					BatchAuthorizationRequest request) {
				throw new UnsupportedOperationException();
			}
		};
		VerifiedPermissionsAuthorizer authorizer = authorizer(operations, List.of(), List.of(),
				new TestDecisionCache());

		authorizer.authorize(alice, new AuthorizationQuery("", EntityRef.of("Photo", "1"), Map.of(), null), null,
				TokenModeOverride.DEFAULT);

		assertThat(actions).containsExactly("");
	}

	@Test
	void disabledRequestDeduplicationKeepsDuplicateQueryOutcomesIndependent() {
		AtomicInteger batchItems = new AtomicInteger();
		VerifiedPermissionsOperations operations = new VerifiedPermissionsOperations() {
			@Override
			public AuthorizationOutcome authorize(PolicyStoreTarget target, AuthorizationRequest request) {
				throw new UnsupportedOperationException();
			}

			@Override
			public List<AuthorizationOutcome> authorizeAll(PolicyStoreTarget target,
					BatchAuthorizationRequest request) {
				batchItems.set(request.items().size());
				return List.of(AuthorizationOutcome.allow("first"), AuthorizationOutcome.deny());
			}
		};
		VerifiedPermissionsAuthorizer authorizer = new VerifiedPermissionsAuthorizer(operations,
				new DefaultPrincipalResolver(), List.of(), List.of(), new DefaultEntityGraphResolver(List.of(), 2),
				List.of(), List.of(), call -> new PolicyStoreTarget("store", null), call -> TokenMode.ENTITY,
				new NoOpDecisionCache(), Duration.ofSeconds(10), Duration.ofSeconds(5), false);
		AuthorizationQuery first = new AuthorizationQuery("ViewPhoto", EntityRef.of("Photo", "1"), Map.of(), null);
		AuthorizationQuery second = new AuthorizationQuery("ViewPhoto", EntityRef.of("Photo", "1"), Map.of(), null);

		List<AvpAuthorizationResult> results = authorizer.authorizeAll(alice, List.of(first, second), null,
				TokenModeOverride.DEFAULT);

		assertThat(results).extracting(AvpAuthorizationResult::isGranted).containsExactly(true, false);
		assertThat(batchItems).hasValue(2);
	}

	@Test
	void decisionsLeftToMakeChooseTheOperation() {
		List<String> operationsCalled = new ArrayList<>();
		VerifiedPermissionsOperations operations = new VerifiedPermissionsOperations() {
			@Override
			public AuthorizationOutcome authorize(PolicyStoreTarget target, AuthorizationRequest request) {
				operationsCalled.add("IsAuthorized " + request.resource());
				return AuthorizationOutcome.allow("policy");
			}

			@Override
			public List<AuthorizationOutcome> authorizeAll(PolicyStoreTarget target,
					BatchAuthorizationRequest request) {
				operationsCalled.add("BatchIsAuthorized " + request.items().size());
				return request.items().stream().map(item -> AuthorizationOutcome.allow("policy")).toList();
			}
		};
		VerifiedPermissionsAuthorizer authorizer = authorizer(operations, List.of(), List.of(),
				new TestDecisionCache());

		authorizer.authorize(alice, "ViewPhoto", EntityRef.of("Photo", "1"), Map.of());
		authorizer.filterAllowed(alice, List.of(EntityRef.of("Photo", "2")), "ViewPhoto");
		authorizer.filterAllowed(alice, List.of(EntityRef.of("Photo", "2"), EntityRef.of("Photo", "3")), "ViewPhoto");

		assertThat(operationsCalled).containsExactly("IsAuthorized Photo::\"1\"", "IsAuthorized Photo::\"2\"",
				"IsAuthorized Photo::\"3\"");

		operationsCalled.clear();
		authorizer.filterAllowed(alice, List.of(EntityRef.of("Photo", "4"), EntityRef.of("Photo", "5")), "ViewPhoto");

		assertThat(operationsCalled).containsExactly("BatchIsAuthorized 2");
	}

	@Test
	void conflictingDuplicateEntitiesAreRejected() {
		AtomicInteger calls = new AtomicInteger();
		VerifiedPermissionsOperations operations = new VerifiedPermissionsOperations() {
			@Override
			public AuthorizationOutcome authorize(PolicyStoreTarget target, AuthorizationRequest request) {
				calls.incrementAndGet();
				String owner = request.entities().stream()
						.filter(entity -> entity.ref().equals(EntityRef.of("Album", "a1")))
						.map(entity -> (String) entity.attributes().get("owner")).findFirst().orElseThrow();
				return owner.equals("alice") ? AuthorizationOutcome.allow("policy")
						: AuthorizationOutcome.deny("policy");
			}

			@Override
			public List<AuthorizationOutcome> authorizeAll(PolicyStoreTarget target,
					BatchAuthorizationRequest request) {
				throw new UnsupportedOperationException();
			}
		};
		VerifiedPermissionsAuthorizer authorizer = authorizer(operations, List.of(), List.of(),
				new TestDecisionCache());
		Entity aliceAlbum = new Entity(EntityRef.of("Album", "a1"), Map.of("owner", "alice"), Set.of());
		Entity bobAlbum = new Entity(EntityRef.of("Album", "a1"), Map.of("owner", "bob"), Set.of());
		AuthorizationQuery aliceFirst = new AuthorizationQuery("ViewPhoto", EntityRef.of("Photo", "1"), Map.of(), null,
				List.of(aliceAlbum, bobAlbum), null);
		AuthorizationQuery bobFirst = new AuthorizationQuery("ViewPhoto", EntityRef.of("Photo", "1"), Map.of(), null,
				List.of(bobAlbum, aliceAlbum), null);

		assertThatThrownBy(() -> authorizer.authorize(alice, aliceFirst, null, TokenModeOverride.DEFAULT))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Conflicting definitions");
		assertThatThrownBy(() -> authorizer.authorize(alice, bobFirst, null, TokenModeOverride.DEFAULT))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Conflicting definitions");
		assertThat(calls).hasValue(0);
	}

	@Test
	void deniesMissingLoadedRootWithoutCallingService() {
		AtomicInteger calls = new AtomicInteger();
		EntityLoader loader = new EntityLoader() {
			@Override
			public boolean supports(EntityRef ref) {
				return ref.type().equals("Photo");
			}

			@Override
			public Map<EntityRef, Entity> loadAll(Set<EntityRef> refs, EntityLoadContext context) {
				return Map.of();
			}
		};
		VerifiedPermissionsAuthorizer authorizer = authorizer(operations(calls), List.of(loader), List.of(),
				new TestDecisionCache());

		AvpAuthorizationResult result = authorizer.authorize(alice, "ViewPhoto", EntityRef.of("Photo", "missing"),
				Map.of());

		assertThat(result.isGranted()).isFalse();
		assertThat(result.getReason()).isEqualTo("resource not found");
		assertThat(calls).hasValue(0);
	}

	@Test
	void protectsTrustedContextFromAnnotationOverride() {
		ContextProvider provider = source -> new ContextContribution(Map.of("tenant", "trusted"), Set.of("tenant"));
		VerifiedPermissionsAuthorizer authorizer = authorizer(operations(new AtomicInteger()), List.of(),
				List.of(provider), new TestDecisionCache());

		assertThatThrownBy(
				() -> authorizer.authorize(alice, "ViewPhoto", EntityRef.of("Photo", "1"), Map.of("tenant", "spoofed")))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("protected");
	}

	@Test
	void loadsAllCollectionRootsWithOneLoaderCall() {
		AtomicInteger calls = new AtomicInteger();
		List<Set<EntityRef>> loads = new ArrayList<>();
		EntityLoader loader = new EntityLoader() {
			@Override
			public boolean supports(EntityRef ref) {
				return ref.type().equals("Photo") || ref.type().equals("Role");
			}

			@Override
			public Map<EntityRef, Entity> loadAll(Set<EntityRef> refs, EntityLoadContext context) {
				loads.add(refs);
				Map<EntityRef, Entity> result = new LinkedHashMap<>();
				refs.stream().filter(ref -> !ref.id().equals("missing"))
						.forEach(ref -> result.put(ref, new Entity(ref, Map.of("owner", "alice"), Set.of())));
				return result;
			}
		};
		VerifiedPermissionsAuthorizer authorizer = authorizer(operations(calls), List.of(loader), List.of(),
				new TestDecisionCache());
		List<EntityRef> photos = List.of(EntityRef.of("Photo", "1"), EntityRef.of("Photo", "2"),
				EntityRef.of("Photo", "missing"), EntityRef.of("Photo", "1"));

		List<EntityRef> allowed = authorizer.filterAllowed(alice, photos, "ViewPhoto");

		assertThat(loads).containsExactly(
				Set.of(EntityRef.of("Photo", "1"), EntityRef.of("Photo", "2"), EntityRef.of("Photo", "missing")),
				Set.of(EntityRef.of("Role", "USER")));
		assertThat(allowed).containsExactly(EntityRef.of("Photo", "1"), EntityRef.of("Photo", "2"),
				EntityRef.of("Photo", "1"));
		assertThat(calls).hasValue(2);
	}

	@Test
	void differentEntityScopesAreEvaluatedSeparately() {
		List<AuthorizationRequest> requests = new ArrayList<>();
		VerifiedPermissionsOperations operations = new VerifiedPermissionsOperations() {
			@Override
			public AuthorizationOutcome authorize(PolicyStoreTarget target, AuthorizationRequest request) {
				requests.add(request);
				return AuthorizationOutcome.allow("policy");
			}

			@Override
			public List<AuthorizationOutcome> authorizeAll(PolicyStoreTarget target,
					BatchAuthorizationRequest request) {
				throw new UnsupportedOperationException();
			}
		};
		VerifiedPermissionsAuthorizer authorizer = authorizer(operations, List.of(), List.of(),
				new TestDecisionCache());
		AuthorizationQuery first = new AuthorizationQuery("ViewPhoto", EntityRef.of("Photo", "1"), Map.of(), null,
				List.of(Entity.of(EntityRef.of("Album", "a1"))), null);
		AuthorizationQuery second = new AuthorizationQuery("ViewPhoto", EntityRef.of("Photo", "2"), Map.of(), null,
				List.of(Entity.of(EntityRef.of("Album", "a2"))), null);

		authorizer.authorizeAll(alice, List.of(first, second), null, TokenModeOverride.DEFAULT);

		assertThat(requests).hasSize(2);
		assertThat(requests.get(0).entities()).extracting(Entity::ref).containsExactly(EntityRef.of("Album", "a1"));
		assertThat(requests.get(1).entities()).extracting(Entity::ref).containsExactly(EntityRef.of("Album", "a2"));
	}

	@Test
	void cacheKeysIncludeTheEntityScope() {
		List<AuthorizationRequest> requests = new ArrayList<>();
		VerifiedPermissionsOperations operations = new VerifiedPermissionsOperations() {
			@Override
			public AuthorizationOutcome authorize(PolicyStoreTarget target, AuthorizationRequest request) {
				requests.add(request);
				return AuthorizationOutcome.allow("policy");
			}

			@Override
			public List<AuthorizationOutcome> authorizeAll(PolicyStoreTarget target,
					BatchAuthorizationRequest request) {
				throw new UnsupportedOperationException();
			}
		};
		VerifiedPermissionsAuthorizer authorizer = authorizer(operations, List.of(), List.of(),
				new TestDecisionCache());
		AuthorizationQuery aliceAlbum = new AuthorizationQuery("ViewPhoto", EntityRef.of("Photo", "1"), Map.of(), null,
				List.of(new Entity(EntityRef.of("Album", "a1"), Map.of("owner", "alice"), Set.of())), null);
		AuthorizationQuery bobAlbum = new AuthorizationQuery("ViewPhoto", EntityRef.of("Photo", "1"), Map.of(), null,
				List.of(new Entity(EntityRef.of("Album", "a1"), Map.of("owner", "bob"), Set.of())), null);

		authorizer.authorizeAll(alice, List.of(aliceAlbum), null, TokenModeOverride.DEFAULT);
		authorizer.authorizeAll(alice, List.of(aliceAlbum), null, TokenModeOverride.DEFAULT);
		authorizer.authorizeAll(alice, List.of(bobAlbum), null, TokenModeOverride.DEFAULT);

		assertThat(requests).hasSize(2);
		assertThat(requests.get(0).entities().get(0).attributes()).containsEntry("owner", "alice");
		assertThat(requests.get(1).entities().get(0).attributes()).containsEntry("owner", "bob");
	}

	@Test
	void batchesItemsWithTheSameEntityGraph() {
		List<BatchAuthorizationRequest> batches = new ArrayList<>();
		VerifiedPermissionsOperations operations = new VerifiedPermissionsOperations() {
			@Override
			public AuthorizationOutcome authorize(PolicyStoreTarget target, AuthorizationRequest request) {
				throw new UnsupportedOperationException();
			}

			@Override
			public List<AuthorizationOutcome> authorizeAll(PolicyStoreTarget target,
					BatchAuthorizationRequest request) {
				batches.add(request);
				return request.items().stream().map(item -> AuthorizationOutcome.allow("policy")).toList();
			}
		};
		VerifiedPermissionsAuthorizer authorizer = authorizer(operations, List.of(), List.of(),
				new TestDecisionCache());
		Entity album = Entity.of(EntityRef.of("Album", "a1"));
		AuthorizationQuery first = new AuthorizationQuery("ViewPhoto", EntityRef.of("Photo", "1"), Map.of(), null,
				List.of(album), null);
		AuthorizationQuery second = new AuthorizationQuery("EditPhoto", EntityRef.of("Photo", "1"), Map.of(), null,
				List.of(album), null);

		List<AvpAuthorizationResult> results = authorizer.authorizeAll(alice, List.of(first, second), null,
				TokenModeOverride.DEFAULT);

		assertThat(results).extracting(AvpAuthorizationResult::isGranted).containsExactly(true, true);
		assertThat(batches).hasSize(1);
		assertThat(batches.get(0).items()).extracting(BatchAuthorizationRequest.Item::action)
				.containsExactly("ViewPhoto", "EditPhoto");
		assertThat(batches.get(0).items().get(0).entities()).containsExactly(album);
	}

	@Test
	void passesCurrentServletRequestToContextProviders() {
		List<Object> requests = new ArrayList<>();
		ContextProvider provider = source -> {
			requests.add(source.request());
			return new ContextContribution(Map.of(), Set.of());
		};
		VerifiedPermissionsAuthorizer authorizer = authorizer(operations(new AtomicInteger()), List.of(),
				List.of(provider), new TestDecisionCache());
		MockHttpServletRequest request = new MockHttpServletRequest();
		RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
		try {
			authorizer.authorize(alice, "ViewPhoto", EntityRef.of("Photo", "1"), Map.of());
			authorizer.filterAllowed(alice, List.of(EntityRef.of("Photo", "2")), "ViewPhoto");
		}
		finally {
			RequestContextHolder.resetRequestAttributes();
		}
		authorizer.authorize(alice, "ViewPhoto", EntityRef.of("Photo", "3"), Map.of());

		assertThat(requests).hasSize(3);
		assertThat(requests.get(0)).isSameAs(request);
		assertThat(requests.get(1)).isSameAs(request);
		assertThat(requests.get(2)).isNull();
	}

	@Test
	void resolversSeeTheMappedEntityOfADomainObject() {
		List<EntityRef> seen = new ArrayList<>();
		PolicyStoreResolver storeResolver = call -> {
			seen.add(call.resource());
			return new PolicyStoreTarget("store", null);
		};
		List<EntityRef> modeSeen = new ArrayList<>();
		TokenModeResolver modeResolver = call -> {
			modeSeen.add(call.resource());
			return TokenMode.ENTITY;
		};
		EntityResolver photos = resource -> resource instanceof PhotoDto dto
				? new Entity(EntityRef.of("Photo", dto.id()), Map.of(), Set.of())
				: null;
		VerifiedPermissionsAuthorizer authorizer = new VerifiedPermissionsAuthorizer(operations(new AtomicInteger()),
				new DefaultPrincipalResolver(), List.of(photos), List.of(),
				new DefaultEntityGraphResolver(List.of(), 2), List.of(), List.of(), storeResolver, modeResolver,
				new TestDecisionCache(), Duration.ofSeconds(10), Duration.ofSeconds(5), true);

		authorizer.authorize(alice, "ViewPhoto", new PhotoDto("tenant-a-1"), Map.of());
		authorizer.filterAllowed(alice, List.of(new PhotoDto("tenant-b-2")), "ViewPhoto");

		assertThat(seen).containsExactly(EntityRef.of("Photo", "tenant-a-1"), EntityRef.of("Photo", "tenant-b-2"));
		assertThat(modeSeen).isEqualTo(seen);
	}

	@Test
	void tokenPrincipalFromAPlainAuthenticationIsAuthorizedButNotCached() {
		AtomicInteger calls = new AtomicInteger();
		PrincipalResolver tokens = (authentication, mode) -> PrincipalSource.identityToken("header.payload.sig");
		VerifiedPermissionsAuthorizer authorizer = new VerifiedPermissionsAuthorizer(operations(calls), tokens,
				List.of(), List.of(), new DefaultEntityGraphResolver(List.of(), 2), List.of(), List.of(),
				call -> new PolicyStoreTarget("store", null), call -> TokenMode.IDENTITY_TOKEN, new TestDecisionCache(),
				Duration.ofSeconds(10), Duration.ofSeconds(5), true);

		assertThat(authorizer.authorize(alice, "ViewPhoto", EntityRef.of("Photo", "1"), Map.of()).isGranted()).isTrue();
		assertThat(authorizer.authorize(alice, "ViewPhoto", EntityRef.of("Photo", "1"), Map.of()).isGranted()).isTrue();

		assertThat(calls).as("no trusted expiry, so the decision is not cached").hasValue(2);
	}

	@Test
	void unauthenticatedCallerIsDeniedBeforeLoadingResources() {
		AtomicInteger loads = new AtomicInteger();
		AtomicInteger calls = new AtomicInteger();
		EntityLoader loader = new EntityLoader() {
			@Override
			public boolean supports(EntityRef ref) {
				return ref.type().equals("Photo");
			}

			@Override
			public Map<EntityRef, Entity> loadAll(Set<EntityRef> refs, EntityLoadContext context) {
				loads.incrementAndGet();
				return Map.of();
			}
		};
		VerifiedPermissionsAuthorizer authorizer = authorizer(operations(calls), List.of(loader), List.of(),
				new TestDecisionCache());
		Authentication unauthenticated = new TestingAuthenticationToken("alice", "pw", List.of()) {
			@Override
			public boolean isAuthenticated() {
				return false;
			}
		};

		AvpAuthorizationResult result = authorizer.authorize(unauthenticated, "ViewPhoto", EntityRef.of("Photo", "1"),
				Map.of());
		List<EntityRef> filtered = authorizer.filterAllowed(unauthenticated, List.of(EntityRef.of("Photo", "1")),
				"ViewPhoto");

		assertThat(result.isGranted()).isFalse();
		assertThat(filtered).isEmpty();
		assertThat(loads).hasValue(0);
		assertThat(calls).hasValue(0);
	}

	@Test
	void queryEntitiesCannotRedefineThePrincipalOrItsGroups() {
		AtomicInteger calls = new AtomicInteger();
		VerifiedPermissionsAuthorizer authorizer = authorizer(operations(calls), List.of(), List.of(),
				new TestDecisionCache());
		AuthorizationQuery addsGroup = new AuthorizationQuery("ViewPhoto", EntityRef.of("Photo", "1"), Map.of(), null,
				List.of(new Entity(EntityRef.of("User", "alice"), Map.of(), Set.of(EntityRef.of("Role", "ADMIN")))),
				null);
		AuthorizationQuery changesRole = new AuthorizationQuery("ViewPhoto", EntityRef.of("Photo", "1"), Map.of(), null,
				List.of(new Entity(EntityRef.of("PhotoFlash::Role", "USER"), Map.of(),
						Set.of(EntityRef.of("Role", "ADMIN")))),
				null);

		assertThatThrownBy(() -> authorizer.authorize(alice, addsGroup, null, TokenModeOverride.DEFAULT))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("authenticated principal");
		assertThatThrownBy(() -> authorizer.authorize(alice, changesRole, null, TokenModeOverride.DEFAULT))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("authenticated principal");
		assertThatThrownBy(() -> authorizer.authorizeAll(alice, List.of(addsGroup), null, TokenModeOverride.DEFAULT))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("authenticated principal");
		assertThat(calls).hasValue(0);
	}

	@Test
	void resourceEntitiesCannotRedefineThePrincipalOrItsGroups() {
		AtomicInteger calls = new AtomicInteger();
		VerifiedPermissionsAuthorizer authorizer = authorizer(operations(calls), List.of(), List.of(),
				new TestDecisionCache());
		AuthorizationQuery principalResource = new AuthorizationQuery("ViewPhoto",
				new Entity(EntityRef.of("User", "alice"), Map.of(), Set.of(EntityRef.of("Role", "ADMIN"))), Map.of(),
				null);
		AuthorizationQuery groupResource = new AuthorizationQuery("ViewPhoto",
				new Entity(EntityRef.of("Role", "USER"), Map.of("level", "admin"), Set.of()), Map.of(), null);

		assertThatThrownBy(() -> authorizer.authorize(alice, principalResource, null, TokenModeOverride.DEFAULT))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("authenticated principal")
				.hasMessageContaining("resource graph or query");
		assertThatThrownBy(() -> authorizer.authorize(alice, groupResource, null, TokenModeOverride.DEFAULT))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("authenticated principal");
		assertThat(calls).hasValue(0);
	}

	@Test
	void identifierOnlyResourceMayReferToThePrincipal() {
		AtomicInteger calls = new AtomicInteger();
		VerifiedPermissionsAuthorizer authorizer = authorizer(operations(calls), List.of(), List.of(),
				new TestDecisionCache());

		AvpAuthorizationResult result = authorizer.authorize(alice, "ViewUser", EntityRef.of("User", "alice"),
				Map.of());

		assertThat(result.isGranted()).isTrue();
		assertThat(calls).hasValue(1);
	}

	@Test
	void filterAllowedReadsTheInputOnlyOnce() {
		VerifiedPermissionsAuthorizer authorizer = authorizer(allowOnly(EntityRef.of("Photo", "1")), List.of(),
				List.of(), new TestDecisionCache());
		Collection<EntityRef> photos = new FlippingCollection<>(
				List.of(EntityRef.of("Photo", "1"), EntityRef.of("Photo", "2")));

		assertThat(authorizer.filterAllowed(alice, photos, "ViewPhoto")).containsExactly(EntityRef.of("Photo", "1"));
	}

	@Test
	void allowedActionsReadsTheInputOnlyOnce() {
		VerifiedPermissionsOperations viewOnly = new VerifiedPermissionsOperations() {
			@Override
			public AuthorizationOutcome authorize(PolicyStoreTarget target, AuthorizationRequest request) {
				throw new UnsupportedOperationException();
			}

			@Override
			public List<AuthorizationOutcome> authorizeAll(PolicyStoreTarget target,
					BatchAuthorizationRequest request) {
				return request.items().stream()
						.map(item -> item.action().equals("ViewPhoto") ? AuthorizationOutcome.allow("policy")
								: AuthorizationOutcome.deny())
						.toList();
			}
		};
		VerifiedPermissionsAuthorizer authorizer = authorizer(viewOnly, List.of(), List.of(), new TestDecisionCache());

		assertThat(authorizer.allowedActions(alice, EntityRef.of("Photo", "1"),
				new FlippingCollection<>(List.of("ViewPhoto", "DeletePhoto")))).containsExactly("ViewPhoto");
	}

	@Test
	void singleDecisionReentryFailsFastAndAllowsRetry() throws Exception {
		AtomicInteger calls = new AtomicInteger();
		AtomicBoolean reenter = new AtomicBoolean(true);
		VerifiedPermissionsAuthorizer[] holder = new VerifiedPermissionsAuthorizer[1];
		VerifiedPermissionsOperations operations = new VerifiedPermissionsOperations() {
			@Override
			public AuthorizationOutcome authorize(PolicyStoreTarget target, AuthorizationRequest request) {
				calls.incrementAndGet();
				if (reenter.getAndSet(false)) {
					holder[0].authorize(alice, "ViewPhoto", EntityRef.of("Photo", "1"), Map.of());
				}
				return AuthorizationOutcome.allow("policy");
			}

			@Override
			public List<AuthorizationOutcome> authorizeAll(PolicyStoreTarget target,
					BatchAuthorizationRequest request) {
				throw new UnsupportedOperationException();
			}
		};
		holder[0] = authorizer(operations, List.of(), List.of(), new TestDecisionCache());
		ServletRequestAttributes request = new ServletRequestAttributes(new MockHttpServletRequest());
		Supplier<AvpAuthorizationResult> call = () -> holder[0].authorize(alice, "ViewPhoto",
				EntityRef.of("Photo", "1"), Map.of());

		CompletableFuture<AvpAuthorizationResult> first = CompletableFuture.supplyAsync(() -> inRequest(request, call));

		assertThatThrownBy(() -> first.get(10, TimeUnit.SECONDS)).hasRootCauseInstanceOf(IllegalStateException.class)
				.rootCause().hasMessageContaining("Authorization re-entered an incomplete decision")
				.hasMessageContaining("DecisionCacheKey[partition=store]");
		assertThat(inRequest(request, call).isGranted()).isTrue();
		assertThat(calls).hasValue(2);
	}

	@Test
	void batchDecisionReentryFailsFastAndAllowsRetry() throws Exception {
		AtomicInteger calls = new AtomicInteger();
		AtomicBoolean reenter = new AtomicBoolean(true);
		VerifiedPermissionsAuthorizer[] holder = new VerifiedPermissionsAuthorizer[1];
		List<AuthorizationQuery> queries = List.of(
				new AuthorizationQuery("ViewPhoto", EntityRef.of("Photo", "1"), Map.of(), null),
				new AuthorizationQuery("ViewPhoto", EntityRef.of("Photo", "2"), Map.of(), null));
		VerifiedPermissionsOperations operations = new VerifiedPermissionsOperations() {
			@Override
			public AuthorizationOutcome authorize(PolicyStoreTarget target, AuthorizationRequest request) {
				throw new UnsupportedOperationException();
			}

			@Override
			public List<AuthorizationOutcome> authorizeAll(PolicyStoreTarget target,
					BatchAuthorizationRequest request) {
				calls.incrementAndGet();
				if (reenter.getAndSet(false)) {
					holder[0].authorizeAll(alice, queries, null, TokenModeOverride.DEFAULT);
				}
				return request.items().stream().map(item -> AuthorizationOutcome.allow("policy")).toList();
			}
		};
		holder[0] = authorizer(operations, List.of(), List.of(), new TestDecisionCache());
		ServletRequestAttributes request = new ServletRequestAttributes(new MockHttpServletRequest());
		Supplier<List<AvpAuthorizationResult>> call = () -> holder[0].authorizeAll(alice, queries, null,
				TokenModeOverride.DEFAULT);

		CompletableFuture<List<AvpAuthorizationResult>> first = CompletableFuture
				.supplyAsync(() -> inRequest(request, call));

		assertThatThrownBy(() -> first.get(10, TimeUnit.SECONDS)).hasRootCauseInstanceOf(IllegalStateException.class)
				.rootCause().hasMessageContaining("Authorization re-entered an incomplete decision")
				.hasMessageContaining("DecisionCacheKey[partition=store]");
		assertThat(inRequest(request, call)).extracting(AvpAuthorizationResult::isGranted).containsExactly(true, true);
		assertThat(calls).hasValue(2);
	}

	@Test
	void concurrentBatchesInOneRequestShareOwnedDecisionsAndPreserveOrder() throws Exception {
		AtomicInteger calls = new AtomicInteger();
		CountDownLatch callingService = new CountDownLatch(1);
		CountDownLatch releaseService = new CountDownLatch(1);
		List<BatchAuthorizationRequest> batches = Collections.synchronizedList(new ArrayList<>());
		VerifiedPermissionsOperations operations = new VerifiedPermissionsOperations() {
			@Override
			public AuthorizationOutcome authorize(PolicyStoreTarget target, AuthorizationRequest request) {
				throw new UnsupportedOperationException();
			}

			@Override
			public List<AuthorizationOutcome> authorizeAll(PolicyStoreTarget target,
					BatchAuthorizationRequest request) {
				calls.incrementAndGet();
				batches.add(request);
				callingService.countDown();
				await(releaseService);
				return request.items().stream()
						.map(item -> item.action().equals("ViewPhoto") ? AuthorizationOutcome.allow("view-policy")
								: AuthorizationOutcome.deny("edit-policy"))
						.toList();
			}
		};
		VerifiedPermissionsAuthorizer authorizer = authorizer(operations, List.of(), List.of(),
				new TestDecisionCache());
		List<AuthorizationQuery> queries = List.of(
				new AuthorizationQuery("ViewPhoto", EntityRef.of("Photo", "1"), Map.of(), null),
				new AuthorizationQuery("EditPhoto", EntityRef.of("Photo", "2"), Map.of(), null));
		ServletRequestAttributes request = new ServletRequestAttributes(new MockHttpServletRequest());
		Supplier<List<AvpAuthorizationResult>> call = () -> authorizer.authorizeAll(alice, queries, null,
				TokenModeOverride.DEFAULT);

		ThreadCall<List<AvpAuthorizationResult>> leader = asynchronouslyInRequest(request, call, "avp-batch-leader");
		assertThat(callingService.await(10, TimeUnit.SECONDS)).isTrue();
		ThreadCall<List<AvpAuthorizationResult>> follower = asynchronouslyInRequest(request, call,
				"avp-batch-follower");
		awaitBlockedOrComplete(follower);
		releaseService.countDown();

		List<AvpAuthorizationResult> leaderResults = leader.result().get(10, TimeUnit.SECONDS);
		List<AvpAuthorizationResult> followerResults = follower.result().get(10, TimeUnit.SECONDS);
		assertThat(leaderResults).extracting(AvpAuthorizationResult::getAction).containsExactly("ViewPhoto",
				"EditPhoto");
		assertThat(leaderResults).extracting(AvpAuthorizationResult::isGranted).containsExactly(true, false);
		assertThat(followerResults).extracting(AvpAuthorizationResult::getAction).containsExactly("ViewPhoto",
				"EditPhoto");
		assertThat(followerResults).extracting(AvpAuthorizationResult::isGranted).containsExactly(true, false);
		assertThat(calls).hasValue(1);
		assertThat(batches).singleElement().satisfies(batch -> assertThat(batch.items())
				.extracting(BatchAuthorizationRequest.Item::action).containsExactly("ViewPhoto", "EditPhoto"));
	}

	@Test
	void concurrentBatchFailureCompletesWaitersAndAllowsRetryInTheSameRequest() throws Exception {
		AtomicInteger calls = new AtomicInteger();
		AtomicBoolean failing = new AtomicBoolean(true);
		CountDownLatch callingService = new CountDownLatch(1);
		CountDownLatch releaseService = new CountDownLatch(1);
		VerifiedPermissionsOperations operations = new VerifiedPermissionsOperations() {
			@Override
			public AuthorizationOutcome authorize(PolicyStoreTarget target, AuthorizationRequest request) {
				throw new UnsupportedOperationException();
			}

			@Override
			public List<AuthorizationOutcome> authorizeAll(PolicyStoreTarget target,
					BatchAuthorizationRequest request) {
				calls.incrementAndGet();
				callingService.countDown();
				await(releaseService);
				if (failing.get()) {
					throw new AssertionError("service failed");
				}
				return request.items().stream().map(item -> AuthorizationOutcome.allow("policy")).toList();
			}
		};
		VerifiedPermissionsAuthorizer authorizer = authorizer(operations, List.of(), List.of(),
				new TestDecisionCache());
		List<AuthorizationQuery> queries = List.of(
				new AuthorizationQuery("ViewPhoto", EntityRef.of("Photo", "1"), Map.of(), null),
				new AuthorizationQuery("ViewPhoto", EntityRef.of("Photo", "2"), Map.of(), null));
		ServletRequestAttributes request = new ServletRequestAttributes(new MockHttpServletRequest());
		Supplier<List<AvpAuthorizationResult>> call = () -> authorizer.authorizeAll(alice, queries, null,
				TokenModeOverride.DEFAULT);

		ThreadCall<List<AvpAuthorizationResult>> leader = asynchronouslyInRequest(request, call,
				"avp-failing-batch-leader");
		assertThat(callingService.await(10, TimeUnit.SECONDS)).isTrue();
		ThreadCall<List<AvpAuthorizationResult>> follower = asynchronouslyInRequest(request, call,
				"avp-failing-batch-follower");
		awaitBlockedOrComplete(follower);
		releaseService.countDown();

		assertThatThrownBy(() -> leader.result().get(10, TimeUnit.SECONDS)).hasRootCauseInstanceOf(AssertionError.class)
				.hasRootCauseMessage("service failed");
		assertThatThrownBy(() -> follower.result().get(10, TimeUnit.SECONDS))
				.hasRootCauseInstanceOf(AssertionError.class).hasRootCauseMessage("service failed");
		assertThat(calls).hasValue(1);

		failing.set(false);
		List<AvpAuthorizationResult> retried = inRequest(request, call);

		assertThat(retried).extracting(AvpAuthorizationResult::isGranted).containsExactly(true, true);
		assertThat(calls).hasValue(2);
	}

	@Test
	void undeclaredCheckedExceptionDoesNotLeaveRequestCallersWaiting() throws Exception {
		AtomicInteger calls = new AtomicInteger();
		VerifiedPermissionsOperations failsOnce = new VerifiedPermissionsOperations() {
			@Override
			public AuthorizationOutcome authorize(PolicyStoreTarget target, AuthorizationRequest request) {
				if (calls.incrementAndGet() == 1) {
					throw VerifiedPermissionsAuthorizerTests.<RuntimeException> sneaky(new IOException("network"));
				}
				return AuthorizationOutcome.allow("policy");
			}

			@Override
			public List<AuthorizationOutcome> authorizeAll(PolicyStoreTarget target,
					BatchAuthorizationRequest request) {
				throw new UnsupportedOperationException();
			}
		};
		VerifiedPermissionsAuthorizer authorizer = authorizer(failsOnce, List.of(), List.of(), new TestDecisionCache());

		assertThat(retryInSameRequest(
				() -> authorizer.authorize(alice, "ViewPhoto", EntityRef.of("Photo", "1"), Map.of()).isGranted()))
				.isTrue();
		assertThat(calls).hasValue(2);
	}

	@Test
	void undeclaredCheckedExceptionFromLoaderDoesNotLeaveRequestCallersWaiting() throws Exception {
		AtomicInteger loads = new AtomicInteger();
		EntityLoader failsOnce = new EntityLoader() {
			@Override
			public boolean supports(EntityRef ref) {
				return ref.type().equals("Photo");
			}

			@Override
			public Map<EntityRef, Entity> loadAll(Set<EntityRef> refs, EntityLoadContext context) {
				if (loads.incrementAndGet() == 1) {
					throw VerifiedPermissionsAuthorizerTests.<RuntimeException> sneaky(new IOException("database"));
				}
				Map<EntityRef, Entity> result = new LinkedHashMap<>();
				refs.forEach(ref -> result.put(ref, Entity.of(ref)));
				return result;
			}
		};
		VerifiedPermissionsAuthorizer authorizer = authorizer(operations(new AtomicInteger()), List.of(failsOnce),
				List.of(), new TestDecisionCache());

		assertThat(retryInSameRequest(
				() -> authorizer.authorize(alice, "ViewPhoto", EntityRef.of("Photo", "1"), Map.of()).isGranted()))
				.isTrue();
		assertThat(loads).hasValue(2);
	}

	private static <T> ThreadCall<T> asynchronouslyInRequest(ServletRequestAttributes request, Supplier<T> call,
			String threadName) {
		CompletableFuture<T> result = new CompletableFuture<>();
		Thread thread = new Thread(() -> {
			try {
				result.complete(inRequest(request, call));
			}
			catch (Throwable ex) {
				result.completeExceptionally(ex);
			}
		}, threadName);
		thread.start();
		return new ThreadCall<>(thread, result);
	}

	private static void awaitBlockedOrComplete(ThreadCall<?> call) {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (!call.result().isDone() && call.thread().getState() != Thread.State.WAITING
				&& call.thread().getState() != Thread.State.TIMED_WAITING) {
			assertThat(System.nanoTime()).as("concurrent caller blocked or complete").isLessThan(deadline);
			Thread.onSpinWait();
		}
	}

	private static <T> T inRequest(ServletRequestAttributes request, Supplier<T> call) {
		RequestContextHolder.setRequestAttributes(request);
		try {
			return call.get();
		}
		finally {
			RequestContextHolder.resetRequestAttributes();
		}
	}

	private static void await(CountDownLatch latch) {
		try {
			if (!latch.await(10, TimeUnit.SECONDS)) {
				throw new IllegalStateException("latch not released");
			}
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(ex);
		}
	}

	/**
	 * Runs the call twice in one servlet request: the first run must fail with the sneaky {@link IOException}, the
	 * second runs on another thread so that a leftover pending future would time out instead of blocking the test.
	 */
	private static boolean retryInSameRequest(Supplier<Boolean> call) throws Exception {
		ServletRequestAttributes request = new ServletRequestAttributes(new MockHttpServletRequest());
		RequestContextHolder.setRequestAttributes(request);
		try {
			assertThatThrownBy(call::get).isInstanceOf(IOException.class);
		}
		finally {
			RequestContextHolder.resetRequestAttributes();
		}
		return CompletableFuture.supplyAsync(() -> {
			RequestContextHolder.setRequestAttributes(request);
			try {
				return call.get();
			}
			finally {
				RequestContextHolder.resetRequestAttributes();
			}
		}).get(10, TimeUnit.SECONDS);
	}

	@SuppressWarnings("unchecked")
	private static <E extends Throwable> E sneaky(Throwable throwable) throws E {
		throw (E) throwable;
	}

	private static VerifiedPermissionsOperations allowOnly(EntityRef allowed) {
		return new VerifiedPermissionsOperations() {
			@Override
			public AuthorizationOutcome authorize(PolicyStoreTarget target, AuthorizationRequest request) {
				return request.resource().equals(allowed) ? AuthorizationOutcome.allow("policy")
						: AuthorizationOutcome.deny();
			}

			@Override
			public List<AuthorizationOutcome> authorizeAll(PolicyStoreTarget target,
					BatchAuthorizationRequest request) {
				return request.items().stream()
						.map(item -> item.resource().equals(allowed) ? AuthorizationOutcome.allow("policy")
								: AuthorizationOutcome.deny())
						.toList();
			}
		};
	}

	/**
	 * A collection whose iteration order reverses every time it is iterated, like a live view another thread changes.
	 */
	private static final class FlippingCollection<T> extends AbstractCollection<T> {
		private final List<T> items;
		private int iterations;

		private FlippingCollection(List<T> items) {
			this.items = items;
		}

		@Override
		public Iterator<T> iterator() {
			List<T> order = new ArrayList<>(items);
			if (iterations++ % 2 == 1) {
				Collections.reverse(order);
			}
			return order.iterator();
		}

		@Override
		public int size() {
			return items.size();
		}
	}

	private record ThreadCall<T>(Thread thread, CompletableFuture<T>result)
	{
	}

	private record PhotoDto(String id) {
	}

	@Test
	void queryDepthOverridesTheConfiguredDepth() {
		List<AuthorizationRequest> requests = new ArrayList<>();
		VerifiedPermissionsOperations operations = new VerifiedPermissionsOperations() {
			@Override
			public AuthorizationOutcome authorize(PolicyStoreTarget target, AuthorizationRequest request) {
				requests.add(request);
				return AuthorizationOutcome.allow("policy");
			}

			@Override
			public List<AuthorizationOutcome> authorizeAll(PolicyStoreTarget target,
					BatchAuthorizationRequest request) {
				throw new UnsupportedOperationException();
			}
		};
		VerifiedPermissionsAuthorizer authorizer = authorizer(operations, List.of(hierarchy()), List.of(),
				new TestDecisionCache());
		AuthorizationQuery query = new AuthorizationQuery("ViewPhoto", EntityRef.of("Photo", "1"), Map.of(), null);

		authorizer.authorize(alice, query, null, TokenModeOverride.DEFAULT);
		authorizer.authorize(alice, query.withMaxDepth(3), null, TokenModeOverride.DEFAULT);
		authorizer.authorize(alice, query.withMaxDepth(0), null, TokenModeOverride.DEFAULT);

		assertThat(requests).hasSize(3);
		assertThat(requests.get(0).entities()).extracting(Entity::ref).containsExactlyInAnyOrder(
				EntityRef.of("Photo", "1"), EntityRef.of("Album", "a1"), EntityRef.of("Account", "acc1"));
		assertThat(requests.get(1).entities()).extracting(Entity::ref).containsExactlyInAnyOrder(
				EntityRef.of("Photo", "1"), EntityRef.of("Album", "a1"), EntityRef.of("Account", "acc1"),
				EntityRef.of("Org", "banned"));
		assertThat(requests.get(2).entities()).extracting(Entity::ref).containsExactly(EntityRef.of("Photo", "1"));
	}

	@Test
	void principalGraphIsSharedAcrossCallsWithTheSameTargetModeAndDepth() {
		AtomicInteger resolutions = new AtomicInteger();
		List<String> resolverActions = new ArrayList<>();
		EntityGraphResolver resolver = (roots, context) -> {
			resolutions.incrementAndGet();
			resolverActions.add(context.call().action());
			Map<EntityRef, Entity> entities = new LinkedHashMap<>();
			roots.forEach(entity -> entities.put(entity.ref(), entity));
			return new EntityGraph(entities, Set.of());
		};
		VerifiedPermissionsAuthorizer authorizer = new VerifiedPermissionsAuthorizer(operations(new AtomicInteger()),
				new DefaultPrincipalResolver(), List.of(), List.of(), resolver, List.of(), List.of(),
				call -> new PolicyStoreTarget("store", null), call -> TokenMode.ENTITY, new NoOpDecisionCache(),
				Duration.ofSeconds(10), Duration.ofSeconds(5), true);
		List<AuthorizationQuery> queries = List.of(
				new AuthorizationQuery("ViewPhoto", EntityRef.of("Photo", "1"), Map.of(), null),
				new AuthorizationQuery("EditPhoto", EntityRef.of("Photo", "2"), Map.of(), null));

		authorizer.authorizeAll(alice, queries, null, TokenModeOverride.DEFAULT);

		assertThat(resolutions).hasValue(1);
		assertThat(resolverActions).containsExactly("ViewPhoto");
	}

	@Test
	void principalGraphIsResolvedPerDepthWithinABatch() {
		List<AuthorizationRequest> requests = new ArrayList<>();
		VerifiedPermissionsOperations operations = new VerifiedPermissionsOperations() {
			@Override
			public AuthorizationOutcome authorize(PolicyStoreTarget target, AuthorizationRequest request) {
				requests.add(request);
				return AuthorizationOutcome.allow("policy");
			}

			@Override
			public List<AuthorizationOutcome> authorizeAll(PolicyStoreTarget target,
					BatchAuthorizationRequest request) {
				throw new UnsupportedOperationException();
			}
		};
		VerifiedPermissionsAuthorizer authorizer = authorizer(operations, List.of(hierarchy()), List.of(),
				new TestDecisionCache());
		AuthorizationQuery shallow = new AuthorizationQuery("ViewPhoto", EntityRef.of("Note", "1"), Map.of(), null)
				.withMaxDepth(0);
		AuthorizationQuery deep = shallow.withMaxDepth(2);

		authorizer.authorizeAll(alice, List.of(shallow, deep), null, TokenModeOverride.DEFAULT);

		assertThat(requests).hasSize(2);
		assertThat(((PrincipalSource.EntityPrincipal) requests.get(0).principal()).relatedEntities()).isEmpty();
		assertThat(((PrincipalSource.EntityPrincipal) requests.get(1).principal()).relatedEntities())
				.extracting(Entity::ref)
				.containsExactlyInAnyOrder(EntityRef.of("Role", "USER"), EntityRef.of("Group", "staff"));
	}

	@Test
	void entityDecisionsAreCachedForTheConfiguredTtl() {
		RecordingCache cache = new RecordingCache();
		VerifiedPermissionsAuthorizer authorizer = authorizer(operations(new AtomicInteger()), List.of(), List.of(),
				cache);

		authorizer.authorize(alice, "ViewPhoto", EntityRef.of("Photo", "1"), Map.of());

		assertThat(cache.ttls).containsExactly(Duration.ofSeconds(10));
	}

	@Test
	void fullConstructorRejectsInvalidCacheDurations() {
		assertThatThrownBy(() -> authorizer(Duration.ZERO, Duration.ofSeconds(5)))
				.isInstanceOf(IllegalArgumentException.class).hasMessage("cacheTtl must be positive");
		assertThatThrownBy(() -> authorizer(Duration.ofSeconds(-1), Duration.ofSeconds(5)))
				.isInstanceOf(IllegalArgumentException.class).hasMessage("cacheTtl must be positive");
		assertThatThrownBy(() -> authorizer(Duration.ofSeconds(10), Duration.ofSeconds(-1)))
				.isInstanceOf(IllegalArgumentException.class).hasMessage("tokenExpirySkew must not be negative");
	}

	@Test
	void tokenDecisionTtlIsCappedAtTokenExpiryMinusSkew() {
		RecordingCache cache = new RecordingCache();
		VerifiedPermissionsAuthorizer authorizer = tokenAuthorizer(cache);
		Instant now = Instant.now();

		authorizer.authorize(jwt("long-lived", now.plusSeconds(60)), "ViewPhoto", EntityRef.of("Photo", "1"), Map.of());
		authorizer.authorize(jwt("short-lived", now.plusSeconds(8)), "ViewPhoto", EntityRef.of("Photo", "1"), Map.of());
		authorizer.authorize(jwt("within-skew", now.plusSeconds(4)), "ViewPhoto", EntityRef.of("Photo", "1"), Map.of());

		assertThat(cache.ttls).hasSize(2);
		assertThat(cache.ttls.get(0)).isEqualTo(Duration.ofSeconds(10));
		assertThat(cache.ttls.get(1)).isPositive().isLessThanOrEqualTo(Duration.ofSeconds(3));
	}

	private static VerifiedPermissionsAuthorizer authorizer(Duration cacheTtl, Duration tokenExpirySkew) {
		return new VerifiedPermissionsAuthorizer(operations(new AtomicInteger()), new DefaultPrincipalResolver(),
				List.of(), List.of(), new DefaultEntityGraphResolver(List.of(), 2), List.of(), List.of(),
				call -> new PolicyStoreTarget("store", null), call -> TokenMode.ENTITY, new TestDecisionCache(),
				cacheTtl, tokenExpirySkew, true);
	}

	private static VerifiedPermissionsAuthorizer tokenAuthorizer(DecisionCache cache) {
		return new VerifiedPermissionsAuthorizer(operations(new AtomicInteger()), new DefaultPrincipalResolver(),
				List.of(), List.of(), new DefaultEntityGraphResolver(List.of(), 2), List.of(), List.of(),
				call -> new PolicyStoreTarget("store", null), call -> TokenMode.ACCESS_TOKEN, cache,
				Duration.ofSeconds(10), Duration.ofSeconds(5), true);
	}

	private static JwtAuthenticationToken jwt(String tokenValue, Instant expiresAt) {
		return new JwtAuthenticationToken(Jwt.withTokenValue(tokenValue).header("alg", "none").subject("alice")
				.issuedAt(expiresAt.minusSeconds(120)).expiresAt(expiresAt).build(), List.of());
	}

	/**
	 * Loads {@code Photo -> Album -> Account -> Org} and {@code Role -> Group}.
	 */
	private static EntityLoader hierarchy() {
		Map<EntityRef, Set<EntityRef>> parents = Map.of(EntityRef.of("Photo", "1"), Set.of(EntityRef.of("Album", "a1")),
				EntityRef.of("Album", "a1"), Set.of(EntityRef.of("Account", "acc1")), EntityRef.of("Account", "acc1"),
				Set.of(EntityRef.of("Org", "banned")), EntityRef.of("Org", "banned"), Set.of(),
				EntityRef.of("Role", "USER"), Set.of(EntityRef.of("Group", "staff")), EntityRef.of("Group", "staff"),
				Set.of());
		return new EntityLoader() {
			@Override
			public boolean supports(EntityRef ref) {
				return parents.containsKey(ref);
			}

			@Override
			public Map<EntityRef, Entity> loadAll(Set<EntityRef> refs, EntityLoadContext context) {
				Map<EntityRef, Entity> result = new LinkedHashMap<>();
				refs.forEach(ref -> result.put(ref, new Entity(ref, Map.of(), parents.get(ref))));
				return result;
			}
		};
	}

	private static final class TestDecisionCache implements DecisionCache {
		private final Map<DecisionCacheKey, AuthorizationOutcome> decisions = new ConcurrentHashMap<>();

		@Override
		public AuthorizationOutcome get(DecisionCacheKey key) {
			return decisions.get(key);
		}

		@Override
		public void put(DecisionCacheKey key, AuthorizationOutcome outcome, Duration ttl) {
			decisions.put(key, outcome);
		}

		@Override
		public void evictPartition(String cachePartition) {
			decisions.keySet().removeIf(key -> key.cachePartition().equals(cachePartition));
		}
	}

	private static final class RecordingCache implements DecisionCache {
		private final List<Duration> ttls = new ArrayList<>();

		@Override
		public AuthorizationOutcome get(DecisionCacheKey key) {
			return null;
		}

		@Override
		public void put(DecisionCacheKey key, AuthorizationOutcome outcome, Duration ttl) {
			ttls.add(ttl);
		}

		@Override
		public void evictPartition(String cachePartition) {
		}
	}

	private static VerifiedPermissionsAuthorizer authorizer(VerifiedPermissionsOperations operations,
			List<EntityLoader> loaders, List<ContextProvider> providers, DecisionCache cache) {
		return new VerifiedPermissionsAuthorizer(operations, new DefaultPrincipalResolver(), List.of(), loaders,
				new DefaultEntityGraphResolver(loaders, 2), List.of(), providers,
				call -> new PolicyStoreTarget("store", "PhotoFlash"), call -> TokenMode.ENTITY, cache,
				Duration.ofSeconds(10), Duration.ofSeconds(5), true);
	}

	private static VerifiedPermissionsOperations operations(AtomicInteger calls) {
		return new VerifiedPermissionsOperations() {
			@Override
			public AuthorizationOutcome authorize(PolicyStoreTarget target, AuthorizationRequest request) {
				calls.incrementAndGet();
				return AuthorizationOutcome.allow("policy");
			}

			@Override
			public List<AuthorizationOutcome> authorizeAll(PolicyStoreTarget target,
					BatchAuthorizationRequest request) {
				calls.incrementAndGet();
				return request.items().stream().map(item -> AuthorizationOutcome.allow("policy")).toList();
			}
		};
	}
}
