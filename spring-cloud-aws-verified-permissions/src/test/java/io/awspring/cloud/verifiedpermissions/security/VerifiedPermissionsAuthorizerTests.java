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
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.entry;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.awspring.cloud.verifiedpermissions.AuthorizationOutcome;
import io.awspring.cloud.verifiedpermissions.AuthorizationRequest;
import io.awspring.cloud.verifiedpermissions.BatchAuthorizationRequest;
import io.awspring.cloud.verifiedpermissions.Entity;
import io.awspring.cloud.verifiedpermissions.EntityRef;
import io.awspring.cloud.verifiedpermissions.PolicyStoreTarget;
import io.awspring.cloud.verifiedpermissions.PrincipalSource;
import io.awspring.cloud.verifiedpermissions.VerifiedPermissionsOperations;
import io.awspring.cloud.verifiedpermissions.VerifiedPermissionsRequestFactory;
import io.awspring.cloud.verifiedpermissions.mapping.AvpAttribute;
import io.awspring.cloud.verifiedpermissions.mapping.AvpEntity;
import io.awspring.cloud.verifiedpermissions.mapping.AvpEntityId;
import io.awspring.cloud.verifiedpermissions.mapping.AvpParent;
import io.awspring.cloud.verifiedpermissions.mapping.EntityResolver;
import java.util.AbstractCollection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.AuthenticationTrustResolver;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.core.context.SecurityContextImpl;
import software.amazon.awssdk.services.verifiedpermissions.model.EntityIdentifier;

class VerifiedPermissionsAuthorizerTests {

	private static final PolicyStoreTarget TARGET = new PolicyStoreTarget("store", "PhotoFlash");

	private static final PrincipalSource ALICE_PRINCIPAL = new PrincipalSource.EntityPrincipal(
			new Entity(EntityRef.of("User", "alice"), Map.of(), Set.of(EntityRef.of("Role", "USER"))), List.of());

	private final TestingAuthenticationToken alice = new TestingAuthenticationToken("alice", "pw", "ROLE_USER");

	private final RecordingOperations operations = new RecordingOperations();

	private final VerifiedPermissionsAuthorizer authorizer = new VerifiedPermissionsAuthorizer(operations, TARGET);

	@AfterEach
	void clearSecurityContext() {
		SecurityContextHolder.clearContext();
	}

	@Test
	void sendsOneQueryAsOneRequestWithItsExactContents() {
		Entity photo = new Entity(EntityRef.of("Photo", "1"), Map.of("owner", EntityRef.of("User", "bob")),
				Set.of(EntityRef.of("Album", "a1")));
		Entity album = new Entity(EntityRef.of("Album", "a1"), Map.of("public", false), Set.of());
		Entity account = Entity.of(EntityRef.of("Account", "acc1"));
		Map<String, Object> context = new LinkedHashMap<>();
		context.put("mfa", true);
		context.put("reason", null);

		AvpAuthorizationResult result = authorizer.authorize(alice,
				new AuthorizationQuery("ViewPhoto", photo, context, List.of(album, account), "PhotoFlash::Action"));

		assertThat(operations.batches).isEmpty();
		assertThat(operations.targets).containsExactly(TARGET);
		assertThat(operations.requests).singleElement().satisfies(request -> {
			assertThat(request.principal()).isEqualTo(ALICE_PRINCIPAL);
			assertThat(request.action()).isEqualTo("ViewPhoto");
			assertThat(request.resource()).isEqualTo(EntityRef.of("Photo", "1"));
			assertThat(request.context()).containsExactly(entry("mfa", true), entry("reason", null));
			assertThat(request.entities()).containsExactly(photo, album, account);
			assertThat(request.actionType()).isEqualTo("PhotoFlash::Action");
		});
		assertThat(result.isGranted()).isTrue();
		assertThat(result.getAction()).isEqualTo("ViewPhoto");
		assertThat(result.getResource()).isEqualTo(EntityRef.of("Photo", "1"));
		assertThat(result.getDeterminingPolicies()).containsExactly("allow-policy");
		assertThat(result.isUnauthenticated()).isFalse();
	}

	@Test
	void sendsSeveralQueriesAsOneBatchWithPerItemEntitiesInOrder() {
		Entity photo = new Entity(EntityRef.of("Photo", "1"), Map.of("owner", EntityRef.of("User", "bob")), Set.of());
		Entity firstAlbum = Entity.of(EntityRef.of("Album", "a1"));
		Entity secondAlbum = Entity.of(EntityRef.of("Album", "a2"));
		RecordingOperations operations = new RecordingOperations((action, resource) -> !action.equals("EditPhoto"));
		VerifiedPermissionsAuthorizer authorizer = new VerifiedPermissionsAuthorizer(operations, TARGET);

		List<AvpAuthorizationResult> results = authorizer
				.authorizeAll(alice,
						List.of(new AuthorizationQuery("ViewPhoto", photo, Map.of("mfa", true), List.of(firstAlbum)),
								new AuthorizationQuery("EditPhoto", EntityRef.of("Photo", "2"), Map.of(),
										List.of(secondAlbum), "Action"),
								AuthorizationQuery.of("DeletePhoto", EntityRef.of("Photo", "3"))));

		assertThat(operations.requests).isEmpty();
		assertThat(operations.targets).containsExactly(TARGET);
		assertThat(operations.batches).singleElement().satisfies(batch -> {
			assertThat(batch.principal()).isEqualTo(ALICE_PRINCIPAL);
			assertThat(batch.sharedEntities()).isEmpty();
			assertThat(batch.items()).containsExactly(
					new BatchAuthorizationRequest.Item("ViewPhoto", photo.ref(), Map.of("mfa", true),
							List.of(photo, firstAlbum), null),
					new BatchAuthorizationRequest.Item("EditPhoto", EntityRef.of("Photo", "2"), Map.of(),
							List.of(secondAlbum), "Action"),
					new BatchAuthorizationRequest.Item("DeletePhoto", EntityRef.of("Photo", "3"), Map.of(), List.of(),
							null));
		});
		assertThat(results)
				.extracting(AvpAuthorizationResult::getAction, AvpAuthorizationResult::getResource,
						AvpAuthorizationResult::isGranted)
				.containsExactly(tuple("ViewPhoto", EntityRef.of("Photo", "1"), true),
						tuple("EditPhoto", EntityRef.of("Photo", "2"), false),
						tuple("DeletePhoto", EntityRef.of("Photo", "3"), true));
	}

	@Test
	void sendsOneQueryAsASingleRequestAndSeveralAsOneBatch() {
		authorizer.authorize(alice, "ViewPhoto", EntityRef.of("Photo", "1"), Map.of());
		authorizer.filterAllowed(alice, List.of(EntityRef.of("Photo", "2")), "ViewPhoto");

		assertThat(operations.requests).extracting(AuthorizationRequest::resource)
				.containsExactly(EntityRef.of("Photo", "1"), EntityRef.of("Photo", "2"));
		assertThat(operations.batches).isEmpty();

		authorizer.filterAllowed(alice, List.of(EntityRef.of("Photo", "3"), EntityRef.of("Photo", "4")), "ViewPhoto");

		assertThat(operations.requests).hasSize(2);
		assertThat(operations.batches).singleElement()
				.satisfies(batch -> assertThat(batch.items()).extracting(BatchAuthorizationRequest.Item::resource)
						.containsExactly(EntityRef.of("Photo", "3"), EntityRef.of("Photo", "4")));

		assertThat(authorizer.authorizeAll(alice, List.of())).isEmpty();
		assertThat(authorizer.filterAllowed(alice, List.of(), "ViewPhoto")).isEmpty();
		assertThat(operations.calls()).isEqualTo(3);
	}

	@Test
	void leavesChunkingOfLargeBatchesToTheRequestFactory() {
		List<AuthorizationQuery> queries = IntStream.range(0, 65)
				.mapToObj(i -> AuthorizationQuery.of("ViewPhoto", EntityRef.of("Photo", i))).toList();

		assertThat(authorizer.authorizeAll(alice, queries)).hasSize(65);

		assertThat(operations.requests).isEmpty();
		assertThat(operations.batches).singleElement().satisfies(batch -> assertThat(batch.items()).hasSize(65).last()
				.satisfies(item -> assertThat(item.resource()).isEqualTo(EntityRef.of("Photo", "64"))));
	}

	@Test
	void sendsIdenticalQueriesAndRepeatedCallsAsTheyAre() {
		AuthorizationQuery view = AuthorizationQuery.of("ViewPhoto", EntityRef.of("Photo", "1"));

		assertThat(authorizer.authorizeAll(alice, List.of(view, view))).hasSize(2)
				.allMatch(AvpAuthorizationResult::isGranted);
		authorizer.authorize(alice, view);
		authorizer.authorize(alice, view);

		assertThat(operations.batches).singleElement().satisfies(batch -> assertThat(batch.items()).hasSize(2));
		assertThat(operations.requests).hasSize(2);
	}

	@Test
	void passesBlankActionThrough() {
		authorizer.authorize(alice, AuthorizationQuery.of("", EntityRef.of("Photo", "1")));

		assertThat(operations.requests).extracting(AuthorizationRequest::action).containsExactly("");
	}

	@Test
	void deniesCallersThatAreNotAuthenticatedWithoutCallingVerifiedPermissions() {
		Authentication unauthenticated = new TestingAuthenticationToken("alice", "pw", List.of()) {
			@Override
			public boolean isAuthenticated() {
				return false;
			}
		};
		Authentication anonymous = new AnonymousAuthenticationToken("key", "anonymous",
				AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS"));
		List<AuthorizationQuery> queries = List.of(AuthorizationQuery.of("ViewPhoto", new PhotoDto("1", "bob", "a1")),
				AuthorizationQuery.of("EditPhoto", Entity.of(EntityRef.of("Photo", "2"))));

		for (Authentication authentication : Arrays.asList(null, unauthenticated, anonymous)) {
			assertThat(authorizer.authorizeAll(authentication, queries))
					.extracting(AvpAuthorizationResult::getAction, AvpAuthorizationResult::getResource,
							AvpAuthorizationResult::isGranted, AvpAuthorizationResult::isUnauthenticated,
							AvpAuthorizationResult::getReason)
					.containsExactly(tuple("ViewPhoto", null, false, true, "no authenticated principal"),
							tuple("EditPhoto", EntityRef.of("Photo", "2"), false, true, "no authenticated principal"));
			assertThat(authorizer.authorize(authentication, "ViewPhoto", EntityRef.of("Photo", "3"), Map.of())
					.isUnauthenticated()).isTrue();
			assertThat(authorizer.filterAllowed(authentication, List.of(EntityRef.of("Photo", "1")), "ViewPhoto"))
					.isEmpty();
			assertThat(authorizer.allowedActions(authentication, EntityRef.of("Photo", "1"), List.of("ViewPhoto")))
					.isEmpty();
		}
		assertThat(operations.calls()).isZero();
	}

	@Test
	void usesTheConfiguredTrustResolverAndCallsThePrincipalResolverOnlyForAuthenticatedCallers() {
		List<Authentication> resolved = new ArrayList<>();
		PrincipalResolver recording = (authentication, tokenMode) -> {
			resolved.add(authentication);
			return ALICE_PRINCIPAL;
		};
		VerifiedPermissionsAuthorizer authorizer = new VerifiedPermissionsAuthorizer(operations, TARGET,
				TokenMode.ENTITY, recording, List.of());
		AuthenticationTrustResolver rejectingAlice = mock(AuthenticationTrustResolver.class);
		when(rejectingAlice.isAuthenticated(alice)).thenReturn(false);
		authorizer.setAuthenticationTrustResolver(rejectingAlice);

		assertThat(authorizer.isAuthenticated(alice)).isFalse();
		assertThat(authorizer.authorize(alice, AuthorizationQuery.of("ViewPhoto", EntityRef.of("Photo", "1")))
				.isUnauthenticated()).isTrue();
		assertThat(resolved).isEmpty();
		assertThat(operations.calls()).isZero();
		verify(rejectingAlice, times(2)).isAuthenticated(alice);
		assertThatIllegalArgumentException().isThrownBy(() -> authorizer.setAuthenticationTrustResolver(null));
	}

	// Finding: only the principal, its related entities and their parents are protected, not the entities that their
	// attributes refer to.

	@Test
	void rejectsARequestEntityThatDefinesAnEntityThePrincipalAttributesReferTo() {
		PrincipalResolver withManager = (authentication, tokenMode) -> new PrincipalSource.EntityPrincipal(
				new Entity(EntityRef.of("User", "alice"), Map.of("manager", EntityRef.of("User", "bob")), Set.of()),
				List.of());
		VerifiedPermissionsAuthorizer authorizer = new VerifiedPermissionsAuthorizer(operations, TARGET,
				TokenMode.ENTITY, withManager, List.of());
		Entity forgedManager = Entity.of(EntityRef.of("User", "bob"), Map.of("department", "payroll"));

		assertThatIllegalArgumentException()
				.isThrownBy(
						() -> authorizer
								.authorize(alice,
										new AuthorizationQuery("ViewPayslip", EntityRef.of("Payslip", "2026-12"),
												Map.of(), List.of(forgedManager))))
				.withMessageContaining("User::\"bob\"");
		assertThat(operations.requests).isEmpty();
	}

	@Test
	void rejectsARequestEntityThatDefinesAnEntityReferencedDeepInsideARelatedEntity() {
		Entity team = new Entity(EntityRef.of("Team", "t1"),
				Map.of("settings", Map.of("approvers", List.of(EntityRef.of("User", "carol")))), Set.of());
		PrincipalResolver withTeam = (authentication, tokenMode) -> new PrincipalSource.EntityPrincipal(
				new Entity(EntityRef.of("User", "alice"), Map.of(), Set.of(team.ref())), List.of(team));
		VerifiedPermissionsAuthorizer authorizer = new VerifiedPermissionsAuthorizer(operations, TARGET,
				TokenMode.ENTITY, withTeam, List.of());
		Entity forgedApprover = Entity.of(EntityRef.of("User", "carol"), Map.of("level", 99));

		assertThatIllegalArgumentException()
				.isThrownBy(
						() -> authorizer
								.authorize(alice,
										new AuthorizationQuery("ApproveExpense", EntityRef.of("Expense", "e1"),
												Map.of(), List.of(forgedApprover))))
				.withMessageContaining("User::\"carol\"");
		assertThat(operations.requests).isEmpty();
	}

	@Test
	void allowsTheResourceToBeAnEntityThePrincipalAttributesReferTo() {
		Entity team = Entity.of(EntityRef.of("Team", "t1"), Map.of("region", "eu"));
		PrincipalResolver withTeam = (authentication, tokenMode) -> new PrincipalSource.EntityPrincipal(
				new Entity(EntityRef.of("User", "alice"), Map.of("team", team.ref()), Set.of()), List.of());
		VerifiedPermissionsAuthorizer authorizer = new VerifiedPermissionsAuthorizer(operations, TARGET,
				TokenMode.ENTITY, withTeam, List.of());

		assertThat(authorizer.authorize(alice, AuthorizationQuery.of("ViewTeam", team)).isGranted()).isTrue();
		assertThat(operations.requests).singleElement()
				.satisfies(request -> assertThat(request.entities()).containsExactly(team));
		assertThatIllegalArgumentException()
				.isThrownBy(() -> authorizer.authorize(alice,
						new AuthorizationQuery("ViewTeam", EntityRef.of("Report", "r1"), Map.of(), List.of(team))))
				.withMessageContaining("return it as a related entity");
	}

	@Test
	void deniesWithoutCallingVerifiedPermissionsWhenThePrincipalResolverReturnsNull() {
		List<TokenMode> modes = new ArrayList<>();
		PrincipalResolver none = (authentication, tokenMode) -> {
			modes.add(tokenMode);
			return null;
		};
		VerifiedPermissionsAuthorizer authorizer = new VerifiedPermissionsAuthorizer(operations, TARGET,
				TokenMode.ENTITY, none, List.of());

		AvpAuthorizationResult result = authorizer.authorize(alice,
				AuthorizationQuery.of("ViewPhoto", EntityRef.of("Photo", "1")));

		assertThat(result.isGranted()).isFalse();
		assertThat(result.isUnauthenticated()).isTrue();
		assertThat(result.getResource()).isEqualTo(EntityRef.of("Photo", "1"));
		assertThat(modes).containsExactly(TokenMode.ENTITY);
		assertThat(operations.calls()).isZero();
	}

	@Test
	void sendsAnEntityRefResourceAsItsIdentifierOnly() {
		authorizer.authorize(alice, AuthorizationQuery.of("ViewPhoto", EntityRef.of("Photo", "1")));

		assertThat(operations.requests).singleElement().satisfies(request -> {
			assertThat(request.resource()).isEqualTo(EntityRef.of("Photo", "1"));
			assertThat(request.entities()).isEmpty();
		});
	}

	@Test
	void sendsAnEntityResourceBeforeTheQueryEntities() {
		Entity photo = new Entity(EntityRef.of("Photo", "1"), Map.of("private", true),
				Set.of(EntityRef.of("Album", "a1")));
		Entity album = Entity.of(EntityRef.of("Album", "a1"));

		authorizer.authorize(alice, new AuthorizationQuery("ViewPhoto", photo, Map.of(), List.of(album)));

		assertThat(operations.requests).singleElement().satisfies(request -> {
			assertThat(request.resource()).isEqualTo(photo.ref());
			assertThat(request.entities()).containsExactly(photo, album);
		});
	}

	@Test
	void mapsAnAvpEntityRecordWithTheAnnotatedEntityResolver() {
		authorizer.authorize(alice, AuthorizationQuery.of("ViewPhoto", new PhotoDto("1", "bob", "a1")));

		assertThat(operations.requests).singleElement().satisfies(request -> {
			assertThat(request.resource()).isEqualTo(EntityRef.of("Photo", "1"));
			assertThat(request.entities()).containsExactly(new Entity(EntityRef.of("Photo", "1"),
					Map.of("owner", EntityRef.of("User", "bob")), Set.of(EntityRef.of("Album", "a1"))));
		});
	}

	@Test
	void triesCustomEntityResolversInOrderInsteadOfTheAnnotatedOne() {
		List<String> asked = new ArrayList<>();
		EntityResolver skips = resource -> {
			asked.add("skips");
			return null;
		};
		EntityResolver maps = resource -> {
			asked.add("maps");
			return resource instanceof PhotoRow row ? Entity.of(EntityRef.of("Photo", row.id())) : null;
		};
		EntityResolver unused = resource -> {
			asked.add("unused");
			return Entity.of(EntityRef.of("Other", "x"));
		};
		VerifiedPermissionsAuthorizer authorizer = new VerifiedPermissionsAuthorizer(operations, TARGET,
				TokenMode.ENTITY, new DefaultPrincipalResolver(), List.of(skips, maps, unused));

		authorizer.authorize(alice, AuthorizationQuery.of("ViewPhoto", new PhotoRow("42")));

		assertThat(asked).containsExactly("skips", "maps");
		assertThat(operations.requests).singleElement().satisfies(request -> {
			assertThat(request.resource()).isEqualTo(EntityRef.of("Photo", "42"));
			assertThat(request.entities()).containsExactly(Entity.of(EntityRef.of("Photo", "42")));
		});

		VerifiedPermissionsAuthorizer withoutResolvers = new VerifiedPermissionsAuthorizer(operations, TARGET,
				TokenMode.ENTITY, new DefaultPrincipalResolver(), List.of());
		assertThatIllegalArgumentException()
				.isThrownBy(() -> withoutResolvers.authorize(alice,
						AuthorizationQuery.of("ViewPhoto", new PhotoDto("1", "bob", "a1"))))
				.withMessageStartingWith("Cannot map " + PhotoDto.class.getName());
	}

	@Test
	void rejectsAResourceNoResolverCanMap() {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> authorizer.authorize(alice, AuthorizationQuery.of("ViewPhoto", new PhotoRow("1"))))
				.withMessage("Cannot map " + PhotoRow.class.getName()
						+ " to a Verified Permissions entity. Annotate it with @AvpEntity, register an EntityResolver"
						+ " bean, or pass an EntityRef.");
		assertThatIllegalArgumentException()
				.isThrownBy(() -> authorizer.filterAllowed(alice,
						List.of(EntityRef.of("Photo", "1"), new PhotoRow("2")), "ViewPhoto"))
				.withMessageStartingWith("Cannot map");
		assertThat(authorizer.authorize((Authentication) null, AuthorizationQuery.of("ViewPhoto", new PhotoRow("1"))))
				.as("unauthenticated callers are denied before resources are mapped").satisfies(result -> {
					assertThat(result.isUnauthenticated()).isTrue();
					assertThat(result.getResource()).isNull();
				});
		assertThat(operations.calls()).isZero();
	}

	@Test
	void rejectsAnEntityResourceWithTheIdentifierOfTheCaller() {
		Entity caller = new Entity(EntityRef.of("User", "alice"), Map.of(), Set.of(EntityRef.of("Role", "ADMIN")));
		Entity qualifiedCaller = Entity.of(EntityRef.of("PhotoFlash::User", "alice"));

		assertThatIllegalArgumentException()
				.isThrownBy(() -> authorizer.authorize(alice, AuthorizationQuery.of("ViewUser", caller)))
				.withMessageContaining("User::\"alice\" has the identifier of the authenticated principal");
		assertThatIllegalArgumentException()
				.isThrownBy(() -> authorizer.authorize(alice, AuthorizationQuery.of("ViewUser", qualifiedCaller)))
				.withMessageContaining("PhotoFlash::User::\"alice\" has the identifier of the authenticated principal");
		assertThatIllegalArgumentException()
				.isThrownBy(() -> authorizer.authorizeAll(alice, List.of(AuthorizationQuery.of("ViewUser", caller))))
				.withMessageContaining("has the identifier of the authenticated principal");
		assertThat(operations.calls()).isZero();
	}

	@Test
	void filteringDeniesAResourceEqualToTheCallerOrAGroupInsteadOfFailingTheWholeCall() {
		Entity caller = Entity.of(EntityRef.of("User", "alice"));
		Entity callerGroup = Entity.of(EntityRef.of("Role", "USER"));
		Entity bob = Entity.of(EntityRef.of("User", "bob"));

		assertThat(authorizer.filterAllowed(alice, List.of(caller, bob, callerGroup), "ViewUser")).containsExactly(bob);
		assertThat(operations.requests).singleElement()
				.satisfies(request -> assertThat(request.resource()).isEqualTo(bob.ref()));
		assertThat(authorizer.allowedActions(alice, caller, List.of("ViewUser", "EditUser"))).isEmpty();
		assertThat(authorizer.authorizeEach(alice, List.of(AuthorizationQuery.of("ViewUser", caller)))).singleElement()
				.satisfies(result -> {
					assertThat(result.isGranted()).isFalse();
					assertThat(result.isUnauthenticated()).isFalse();
					assertThat(result.getResource()).isEqualTo(caller.ref());
					assertThat(result.getReason()).isEqualTo("resource has the identifier of the authenticated"
							+ " principal, one of its related entities, or one of their groups");
				});
		assertThat(operations.calls()).isEqualTo(1);
	}

	@Test
	void filteringStillRejectsAQueryEntityThatRedefinesTheCaller() {
		AuthorizationQuery redefinesRole = new AuthorizationQuery("ViewPhoto", EntityRef.of("Photo", "1"), Map.of(),
				List.of(Entity.of(EntityRef.of("Role", "USER"))));

		assertThatIllegalArgumentException().isThrownBy(() -> authorizer.authorizeEach(alice, List.of(redefinesRole)))
				.withMessageContaining("Role::\"USER\" has the identifier of the authenticated principal");
		assertThat(operations.calls()).isZero();
	}

	@Test
	void rejectsAQueryEntityOfACallerGroup() {
		AuthorizationQuery redefinesRole = new AuthorizationQuery("ViewPhoto", EntityRef.of("Photo", "1"), Map.of(),
				List.of(new Entity(EntityRef.of("Role", "USER"), Map.of(), Set.of(EntityRef.of("Role", "ADMIN")))));
		AuthorizationQuery view = AuthorizationQuery.of("ViewPhoto", EntityRef.of("Photo", "2"));

		assertThatIllegalArgumentException().isThrownBy(() -> authorizer.authorize(alice, redefinesRole))
				.withMessageContaining("Role::\"USER\" has the identifier of the authenticated principal");
		assertThatIllegalArgumentException()
				.isThrownBy(() -> authorizer.authorizeAll(alice, List.of(view, redefinesRole)))
				.withMessageContaining("Role::\"USER\" has the identifier of the authenticated principal");
		assertThat(operations.calls()).isZero();
	}

	@Test
	void rejectsRelatedEntitiesOfACustomPrincipalAndTheirParents() {
		Entity team = new Entity(EntityRef.of("Team", "t1"), Map.of(), Set.of(EntityRef.of("Org", "o1")));
		PrincipalResolver withTeam = (authentication, tokenMode) -> new PrincipalSource.EntityPrincipal(
				new Entity(EntityRef.of("User", authentication.getName()), Map.of(), Set.of(team.ref())),
				List.of(team));
		VerifiedPermissionsAuthorizer authorizer = new VerifiedPermissionsAuthorizer(operations, TARGET,
				TokenMode.ENTITY, withTeam, List.of());

		assertThatIllegalArgumentException()
				.isThrownBy(() -> authorizer.authorize(alice, query(Entity.of(EntityRef.of("Team", "t1")))))
				.withMessageContaining("Team::\"t1\" has the identifier of the authenticated principal");
		assertThatIllegalArgumentException()
				.isThrownBy(() -> authorizer.authorize(alice, query(Entity.of(EntityRef.of("Org", "o1")))))
				.withMessageContaining("Org::\"o1\" has the identifier of the authenticated principal");
		assertThat(operations.calls()).isZero();

		Entity otherOrg = Entity.of(EntityRef.of("Org", "o2"));
		assertThat(authorizer.authorize(alice, query(otherOrg)).isGranted()).isTrue();
		assertThat(operations.requests).singleElement().satisfies(request -> {
			assertThat(request.principal()).isEqualTo(new PrincipalSource.EntityPrincipal(
					new Entity(EntityRef.of("User", "alice"), Map.of(), Set.of(team.ref())), List.of(team)));
			assertThat(request.entities()).containsExactly(otherOrg);
		});
	}

	@Test
	void allowsAnEntityRefResourceOfTheCaller() {
		AvpAuthorizationResult result = authorizer.authorize(alice,
				AuthorizationQuery.of("ViewUser", EntityRef.of("User", "alice")));

		assertThat(result.isGranted()).isTrue();
		assertThat(operations.requests).singleElement().satisfies(request -> {
			assertThat(request.resource()).isEqualTo(EntityRef.of("User", "alice"));
			assertThat(request.entities()).isEmpty();
		});
	}

	@Test
	void doesNotApplyThePrincipalRuleInTokenModes() {
		List<TokenMode> modes = new ArrayList<>();
		PrincipalResolver tokens = (authentication, tokenMode) -> {
			modes.add(tokenMode);
			return PrincipalSource.accessToken("header.payload.signature");
		};
		VerifiedPermissionsAuthorizer authorizer = new VerifiedPermissionsAuthorizer(operations, TARGET,
				TokenMode.ACCESS_TOKEN, tokens, List.of());
		Entity user = Entity.of(EntityRef.of("User", "alice"));
		Entity role = Entity.of(EntityRef.of("Role", "USER"));
		AuthorizationQuery viewUser = new AuthorizationQuery("ViewUser", user, Map.of(), List.of(role));

		authorizer.authorize(alice, viewUser);
		authorizer.authorizeAll(alice,
				List.of(viewUser, AuthorizationQuery.of("ViewPhoto", EntityRef.of("Photo", "1"))));

		assertThat(modes).containsExactly(TokenMode.ACCESS_TOKEN, TokenMode.ACCESS_TOKEN);
		assertThat(operations.requests).singleElement().satisfies(request -> {
			assertThat(request.principal()).isEqualTo(PrincipalSource.accessToken("header.payload.signature"));
			assertThat(request.entities()).containsExactly(user, role);
		});
		assertThat(operations.batches).singleElement().satisfies(batch -> {
			assertThat(batch.principal()).isEqualTo(PrincipalSource.accessToken("header.payload.signature"));
			assertThat(batch.items().get(0).entities()).containsExactly(user, role);
		});
	}

	@Test
	void customRequestFactoryIdentifiersCannotBypassThePrincipalRule() {
		VerifiedPermissionsRequestFactory factory = new VerifiedPermissionsRequestFactory() {
			@Override
			protected EntityIdentifier identifier(PolicyStoreTarget target, EntityRef ref) {
				return super.identifier(target, ref.type().equals("Role") ? new EntityRef("UserGroup", ref.id()) : ref);
			}
		};
		RecordingOperations operations = new RecordingOperations(factory, (action, resource) -> true);
		VerifiedPermissionsAuthorizer authorizer = new VerifiedPermissionsAuthorizer(operations, TARGET);
		AuthorizationQuery query = query(
				new Entity(EntityRef.of("UserGroup", "USER"), Map.of(), Set.of(EntityRef.of("UserGroup", "ADMIN"))));

		assertThatIllegalArgumentException().isThrownBy(() -> authorizer.authorize(alice, query))
				.withMessageContaining("has the identifier of the authenticated principal");
		assertThat(operations.calls()).isZero();
	}

	@Test
	void rejectsAnOutcomeCountThatDoesNotMatchTheQueries() {
		VerifiedPermissionsOperations missingOutcome = new VerifiedPermissionsOperations() {
			@Override
			public VerifiedPermissionsRequestFactory requestFactory() {
				return new VerifiedPermissionsRequestFactory();
			}

			@Override
			public AuthorizationOutcome authorize(PolicyStoreTarget target, AuthorizationRequest request) {
				return AuthorizationOutcome.allow("policy");
			}

			@Override
			public List<AuthorizationOutcome> authorizeAll(PolicyStoreTarget target,
					BatchAuthorizationRequest request) {
				return List.of(AuthorizationOutcome.allow("policy"));
			}
		};
		VerifiedPermissionsAuthorizer authorizer = new VerifiedPermissionsAuthorizer(missingOutcome, TARGET);

		assertThatIllegalStateException()
				.isThrownBy(() -> authorizer.filterAllowed(alice,
						List.of(EntityRef.of("Photo", "1"), EntityRef.of("Photo", "2")), "ViewPhoto"))
				.withMessage("Verified Permissions returned 1 outcomes for 2 authorization items");
	}

	@Test
	void allowedActionsAsksOneBatchCallAndKeepsInputOrder() {
		RecordingOperations operations = new RecordingOperations((action, resource) -> !action.equals("EditPhoto"));
		VerifiedPermissionsAuthorizer authorizer = new VerifiedPermissionsAuthorizer(operations, TARGET);
		Entity photo = Entity.of(EntityRef.of("Photo", "1"));

		Set<String> allowed = authorizer.allowedActions(alice, photo,
				List.of("SharePhoto", "EditPhoto", "ViewPhoto", "DeletePhoto"));

		assertThat(allowed).containsExactly("SharePhoto", "ViewPhoto", "DeletePhoto");
		assertThat(operations.requests).isEmpty();
		assertThat(operations.batches).singleElement().satisfies(batch -> {
			assertThat(batch.items()).extracting(BatchAuthorizationRequest.Item::action).containsExactly("SharePhoto",
					"EditPhoto", "ViewPhoto", "DeletePhoto");
			assertThat(batch.items()).allSatisfy(item -> {
				assertThat(item.resource()).isEqualTo(photo.ref());
				assertThat(item.entities()).containsExactly(photo);
			});
		});

		assertThat(authorizer.allowedActions(alice, photo, List.of("EditPhoto"))).isEmpty();
		assertThat(authorizer.allowedActions(alice, photo, List.of())).isEmpty();

		assertThat(operations.requests).extracting(AuthorizationRequest::action).containsExactly("EditPhoto");
		assertThat(operations.batches).hasSize(1);
	}

	@Test
	void filterAllowedAsksOneBatchCallAndKeepsInputOrder() {
		RecordingOperations operations = new RecordingOperations((action, resource) -> !resource.id().equals("2"));
		VerifiedPermissionsAuthorizer authorizer = new VerifiedPermissionsAuthorizer(operations, TARGET);
		List<EntityRef> photos = List.of(EntityRef.of("Photo", "3"), EntityRef.of("Photo", "2"),
				EntityRef.of("Photo", "1"), EntityRef.of("Photo", "3"));

		assertThat(authorizer.filterAllowed(alice, photos, "ViewPhoto")).containsExactly(EntityRef.of("Photo", "3"),
				EntityRef.of("Photo", "1"), EntityRef.of("Photo", "3"));
		assertThat(operations.requests).isEmpty();
		assertThat(operations.batches).singleElement().satisfies(batch -> assertThat(batch.items())
				.extracting(BatchAuthorizationRequest.Item::resource).containsExactlyElementsOf(photos));

		assertThat(authorizer.filterAllowed(alice, List.of(EntityRef.of("Photo", "2")), "ViewPhoto")).isEmpty();

		assertThat(operations.requests).extracting(AuthorizationRequest::resource)
				.containsExactly(EntityRef.of("Photo", "2"));
		assertThat(operations.batches).hasSize(1);
	}

	@Test
	void filterAllowedReadsTheInputOnlyOnce() {
		RecordingOperations operations = new RecordingOperations((action, resource) -> resource.id().equals("1"));
		VerifiedPermissionsAuthorizer authorizer = new VerifiedPermissionsAuthorizer(operations, TARGET);
		Collection<EntityRef> photos = new FlippingCollection<>(
				List.of(EntityRef.of("Photo", "1"), EntityRef.of("Photo", "2")));

		assertThat(authorizer.filterAllowed(alice, photos, "ViewPhoto")).containsExactly(EntityRef.of("Photo", "1"));
	}

	@Test
	void allowedActionsReadsTheInputOnlyOnce() {
		RecordingOperations operations = new RecordingOperations((action, resource) -> action.equals("ViewPhoto"));
		VerifiedPermissionsAuthorizer authorizer = new VerifiedPermissionsAuthorizer(operations, TARGET);

		assertThat(authorizer.allowedActions(alice, EntityRef.of("Photo", "1"),
				new FlippingCollection<>(List.of("ViewPhoto", "DeletePhoto")))).containsExactly("ViewPhoto");
	}

	@Test
	void overloadsWithoutAnAuthenticationUseTheSecurityContextHolderStrategy() {
		SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("bob", "pw", "ROLE_USER"));
		SecurityContextHolderStrategy strategy = mock(SecurityContextHolderStrategy.class);
		when(strategy.getContext()).thenReturn(new SecurityContextImpl(alice));
		authorizer.setSecurityContextHolderStrategy(strategy);

		authorizer.authorize("ViewPhoto", EntityRef.of("Photo", "1"));
		authorizer.authorize("ViewPhoto", "Photo", 2);
		authorizer.isAuthorized("ViewPhoto", EntityRef.of("Photo", "3"));
		authorizer.isAuthorized("ViewPhoto", "Photo", "4");
		authorizer.allowedActions(EntityRef.of("Photo", "5"), "ViewPhoto", "EditPhoto");
		authorizer.filterAllowed(List.of(EntityRef.of("Photo", "6"), EntityRef.of("Photo", "7")), "ViewPhoto");

		verify(strategy, times(6)).getContext();
		assertThat(operations.requests).extracting(AuthorizationRequest::resource).containsExactly(
				EntityRef.of("Photo", "1"), EntityRef.of("Photo", "2"), EntityRef.of("Photo", "3"),
				EntityRef.of("Photo", "4"));
		assertThat(operations.requests).extracting(AuthorizationRequest::principal).containsOnly(ALICE_PRINCIPAL);
		assertThat(operations.batches).hasSize(2).extracting(BatchAuthorizationRequest::principal)
				.containsOnly(ALICE_PRINCIPAL);
		assertThatIllegalArgumentException().isThrownBy(() -> authorizer.setSecurityContextHolderStrategy(null))
				.withMessage("securityContextHolderStrategy must not be null");
	}

	@Test
	void authorizationQueryValidatesAndCopiesItsValues() {
		EntityRef photo = EntityRef.of("Photo", "1");

		assertThatIllegalArgumentException().isThrownBy(() -> new AuthorizationQuery(null, photo, Map.of()))
				.withMessage("action must not be null");
		assertThatIllegalArgumentException().isThrownBy(() -> new AuthorizationQuery("ViewPhoto", null, Map.of()))
				.withMessage("resource must not be null");
		assertThatIllegalArgumentException().isThrownBy(() -> new AuthorizationQuery("ViewPhoto", photo, null))
				.withMessage("context must not be null");
		assertThatIllegalArgumentException()
				.isThrownBy(() -> new AuthorizationQuery("ViewPhoto", photo, Map.of(), null))
				.withMessage("entities must not be null");

		Map<String, Object> context = new LinkedHashMap<>();
		context.put("mfa", true);
		context.put("reason", null);
		List<Entity> entities = new ArrayList<>(List.of(Entity.of(EntityRef.of("Album", "a1"))));
		AuthorizationQuery query = new AuthorizationQuery("ViewPhoto", photo, context, entities);
		context.put("mfa", false);
		entities.clear();

		assertThat(query.context().keySet()).containsExactly("mfa", "reason");
		assertThat(query.context().get("mfa")).isEqualTo(true);
		assertThat(query.context().get("reason")).isNull();
		assertThat(query.entities()).containsExactly(Entity.of(EntityRef.of("Album", "a1")));
		assertThat(query.actionType()).isNull();
		assertThat(AuthorizationQuery.of("ViewPhoto", photo))
				.isEqualTo(new AuthorizationQuery("ViewPhoto", photo, Map.of(), List.of(), null))
				.isEqualTo(new AuthorizationQuery("ViewPhoto", photo, Map.of()));
	}

	@Test
	void rejectsMissingQueries() {
		assertThatIllegalArgumentException().isThrownBy(() -> authorizer.authorize(alice, (AuthorizationQuery) null))
				.withMessage("query must not be null");
		assertThatIllegalArgumentException().isThrownBy(() -> authorizer.authorizeAll(alice, null))
				.withMessage("queries must not be null");
		assertThatIllegalArgumentException()
				.isThrownBy(() -> authorizer.authorizeAll(alice,
						Arrays.asList(AuthorizationQuery.of("ViewPhoto", EntityRef.of("Photo", "1")), null)))
				.withMessage("queries must not contain null elements");
		assertThat(operations.calls()).isZero();
	}

	@Test
	void rejectsInvalidConstructorArguments() {
		PrincipalResolver resolver = new DefaultPrincipalResolver();
		VerifiedPermissionsOperations withoutFactory = new RecordingOperations() {
			@Override
			public VerifiedPermissionsRequestFactory requestFactory() {
				return null;
			}
		};

		assertThatIllegalArgumentException().isThrownBy(() -> new VerifiedPermissionsAuthorizer(null, TARGET))
				.withMessage("operations must not be null");
		assertThatIllegalArgumentException().isThrownBy(() -> new VerifiedPermissionsAuthorizer(operations, null))
				.withMessage("target must not be null");
		assertThatIllegalArgumentException()
				.isThrownBy(() -> new VerifiedPermissionsAuthorizer(operations, TARGET, null, resolver, List.of()))
				.withMessage("tokenMode must not be null");
		assertThatIllegalArgumentException()
				.isThrownBy(
						() -> new VerifiedPermissionsAuthorizer(operations, TARGET, TokenMode.ENTITY, null, List.of()))
				.withMessage("principalResolver must not be null");
		assertThatIllegalArgumentException()
				.isThrownBy(
						() -> new VerifiedPermissionsAuthorizer(operations, TARGET, TokenMode.ENTITY, resolver, null))
				.withMessage("entityResolvers must not be null");
		assertThatIllegalArgumentException()
				.isThrownBy(() -> new VerifiedPermissionsAuthorizer(operations, TARGET, TokenMode.ENTITY, resolver,
						Arrays.asList((EntityResolver) null)))
				.withMessage("entityResolvers must not contain null elements");
		assertThatIllegalArgumentException().isThrownBy(() -> new VerifiedPermissionsAuthorizer(withoutFactory, TARGET))
				.withMessage("operations requestFactory must not be null");
	}

	private static AuthorizationQuery query(Entity entity) {
		return new AuthorizationQuery("ViewPhoto", EntityRef.of("Photo", "1"), Map.of(), List.of(entity));
	}

	/**
	 * Records every call and allows the {@code (action, resource)} pairs the predicate accepts.
	 */
	private static class RecordingOperations implements VerifiedPermissionsOperations {

		final List<PolicyStoreTarget> targets = new ArrayList<>();

		final List<AuthorizationRequest> requests = new ArrayList<>();

		final List<BatchAuthorizationRequest> batches = new ArrayList<>();

		private final VerifiedPermissionsRequestFactory requestFactory;

		private final BiPredicate<String, EntityRef> allowed;

		RecordingOperations() {
			this((action, resource) -> true);
		}

		RecordingOperations(BiPredicate<String, EntityRef> allowed) {
			this(new VerifiedPermissionsRequestFactory(), allowed);
		}

		RecordingOperations(VerifiedPermissionsRequestFactory requestFactory, BiPredicate<String, EntityRef> allowed) {
			this.requestFactory = requestFactory;
			this.allowed = allowed;
		}

		@Override
		public VerifiedPermissionsRequestFactory requestFactory() {
			return requestFactory;
		}

		@Override
		public AuthorizationOutcome authorize(PolicyStoreTarget target, AuthorizationRequest request) {
			targets.add(target);
			requests.add(request);
			return outcome(request.action(), request.resource());
		}

		@Override
		public List<AuthorizationOutcome> authorizeAll(PolicyStoreTarget target, BatchAuthorizationRequest request) {
			targets.add(target);
			batches.add(request);
			return request.items().stream().map(item -> outcome(item.action(), item.resource())).toList();
		}

		int calls() {
			return requests.size() + batches.size();
		}

		private AuthorizationOutcome outcome(String action, EntityRef resource) {
			return allowed.test(action, resource) ? AuthorizationOutcome.allow("allow-policy")
					: AuthorizationOutcome.deny("deny-policy");
		}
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

	@AvpEntity("Photo")
	private record PhotoDto(@AvpEntityId String id, @AvpAttribute(entityType = "User") String owner,
			@AvpParent("Album") String album) {
	}

	private record PhotoRow(String id) {
	}
}
