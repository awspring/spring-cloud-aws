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
package io.awspring.cloud.verifiedpermissions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.net.InetAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.verifiedpermissions.model.ActionIdentifier;
import software.amazon.awssdk.services.verifiedpermissions.model.AttributeValue;
import software.amazon.awssdk.services.verifiedpermissions.model.BatchIsAuthorizedInputItem;
import software.amazon.awssdk.services.verifiedpermissions.model.BatchIsAuthorizedOutputItem;
import software.amazon.awssdk.services.verifiedpermissions.model.BatchIsAuthorizedRequest;
import software.amazon.awssdk.services.verifiedpermissions.model.BatchIsAuthorizedResponse;
import software.amazon.awssdk.services.verifiedpermissions.model.BatchIsAuthorizedWithTokenRequest;
import software.amazon.awssdk.services.verifiedpermissions.model.Decision;
import software.amazon.awssdk.services.verifiedpermissions.model.DeterminingPolicyItem;
import software.amazon.awssdk.services.verifiedpermissions.model.EntityIdentifier;
import software.amazon.awssdk.services.verifiedpermissions.model.EntityItem;
import software.amazon.awssdk.services.verifiedpermissions.model.EvaluationErrorItem;
import software.amazon.awssdk.services.verifiedpermissions.model.IsAuthorizedRequest;
import software.amazon.awssdk.services.verifiedpermissions.model.IsAuthorizedResponse;
import software.amazon.awssdk.services.verifiedpermissions.model.IsAuthorizedWithTokenRequest;

class VerifiedPermissionsRequestFactoryTests {

	private final VerifiedPermissionsRequestFactory factory = new VerifiedPermissionsRequestFactory();

	private final PolicyStoreTarget target = new PolicyStoreTarget("policy-store-alias/photos", "PhotoFlash");

	private final PrincipalSource alice = new PrincipalSource.EntityPrincipal(
			new Entity(new EntityRef("User", "alice"), Map.of(), Set.of(new EntityRef("Role", "ADMIN"))), List.of());

	@Test
	void buildsIsAuthorizedRequestWithNamespaceAndEntities() {
		Entity photo = new Entity(new EntityRef("Photo", "42"),
				Map.of("owner", new EntityRef("User", "alice"), "private", true), Set.of(new EntityRef("Album", "a1")));
		AuthorizationRequest request = new AuthorizationRequest(alice, "ViewPhoto", photo.ref(), Map.of("mfa", true),
				List.of(photo));

		IsAuthorizedRequest sdkRequest = factory.isAuthorized(target, request);

		assertThat(sdkRequest.policyStoreId()).isEqualTo("policy-store-alias/photos");
		assertThat(sdkRequest.principal()).isEqualTo(id("PhotoFlash::User", "alice"));
		assertThat(sdkRequest.action().actionType()).isEqualTo("PhotoFlash::Action");
		assertThat(sdkRequest.action().actionId()).isEqualTo("ViewPhoto");
		assertThat(sdkRequest.resource()).isEqualTo(id("PhotoFlash::Photo", "42"));
		assertThat(sdkRequest.context().contextMap()).containsEntry("mfa", AttributeValue.fromBooleanValue(true));
		List<EntityItem> entities = sdkRequest.entities().entityList();
		assertThat(entities).extracting(EntityItem::identifier).containsExactly(id("PhotoFlash::User", "alice"),
				id("PhotoFlash::Photo", "42"));
		assertThat(entities.get(0).parents()).containsExactly(id("PhotoFlash::Role", "ADMIN"));
		assertThat(entities.get(1).attributes()).containsEntry("owner",
				AttributeValue.fromEntityIdentifier(id("PhotoFlash::User", "alice")));
		assertThat(entities.get(1).parents()).containsExactly(id("PhotoFlash::Album", "a1"));
	}

	@Test
	void keepsExplicitActionTypesForSingleRequests() {
		AuthorizationRequest rootAction = new AuthorizationRequest(alice, "ViewPhoto", new EntityRef("Photo", "42"),
				Map.of(), List.of(), "Action");
		AuthorizationRequest qualifiedAction = new AuthorizationRequest(alice, "ViewPhoto",
				new EntityRef("Photo", "42"), Map.of(), List.of(), "Other::Action");

		assertThat(factory.isAuthorized(target, rootAction).action().actionType()).isEqualTo("Action");
		assertThat(factory.isAuthorized(target, qualifiedAction).action().actionType()).isEqualTo("Other::Action");
	}

	@Test
	void passesAwsDomainStringsThrough() {
		PolicyStoreTarget unvalidatedTarget = new PolicyStoreTarget(" ", " ", "");
		AuthorizationRequest request = AuthorizationRequest.of(alice, "", new EntityRef("", "42"));

		IsAuthorizedRequest sdkRequest = factory.isAuthorized(unvalidatedTarget, request);

		assertThat(sdkRequest.policyStoreId()).isEqualTo(" ");
		assertThat(sdkRequest.action())
				.isEqualTo(ActionIdentifier.builder().actionType(" ::Action").actionId("").build());
		assertThat(sdkRequest.resource()).isEqualTo(id(" ::", "42"));
		assertThat(unvalidatedTarget.namespace()).isEqualTo(" ");
	}

	@Test
	void keepsTypesThatAlreadyHaveANamespace() {
		assertThat(target.qualifyType("Other::Photo")).isEqualTo("Other::Photo");
		assertThat(new PolicyStoreTarget("ps", null).qualifyType("Photo")).isEqualTo("Photo");
	}

	@Test
	void unqualifyRemovesOnlyTheTargetNamespace() {
		assertThat(target.unqualify(new EntityRef("PhotoFlash::Photo", "1"))).isEqualTo(new EntityRef("Photo", "1"));
		assertThat(target.unqualify(new EntityRef("Other::Photo", "1"))).isEqualTo(new EntityRef("Other::Photo", "1"));
		assertThat(target.unqualify(new EntityRef("Photo", "1"))).isEqualTo(new EntityRef("Photo", "1"));
		assertThat(new PolicyStoreTarget("ps", null).unqualify(new EntityRef("PhotoFlash::Photo", "1")))
				.isEqualTo(new EntityRef("PhotoFlash::Photo", "1"));
	}

	@Test
	void mergesTwoDefinitionsOfTheSameEntity() {
		Entity first = new Entity(new EntityRef("Photo", "42"), Map.of("owner", "alice", "size", 7),
				Set.of(EntityRef.of("Album", "a1")));
		Entity second = new Entity(new EntityRef("PhotoFlash::Photo", "42"), Map.of("size", 7L, "tag", "cat"),
				Set.of(EntityRef.of("PhotoFlash::Album", "a1"), EntityRef.of("Album", "a2")));

		Entity merged = factory.mergeEntities(target, first, second);

		assertThat(merged.ref()).isEqualTo(first.ref());
		assertThat(merged.attributes()).containsOnly(Map.entry("owner", "alice"), Map.entry("size", 7),
				Map.entry("tag", "cat"));
		assertThat(merged.parents()).containsExactly(EntityRef.of("Album", "a1"), EntityRef.of("Album", "a2"));
		assertThatThrownBy(() -> factory.mergeEntities(target, first, Entity.of(first.ref(), Map.of("owner", "bob"))))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("Conflicting definitions for entity Photo::\"42\": attribute owner has different values");
	}

	@Test
	void nullAttributesDoNotConflictWithCedarValues() {
		EntityRef ref = EntityRef.of("Photo", "42");
		Map<String, Object> absentOwner = new LinkedHashMap<>();
		absentOwner.put("owner", null);
		Entity absent = Entity.of(ref, absentOwner);
		Entity alsoAbsent = Entity.of(ref, new LinkedHashMap<>(absentOwner));
		Entity defined = Entity.of(ref, Map.of("owner", "alice"));

		assertThat(factory.mergeEntities(target, absent, defined).attributes()).containsEntry("owner", "alice");
		assertThat(factory.mergeEntities(target, defined, absent).attributes()).containsEntry("owner", "alice");
		Entity twoAbsent = factory.mergeEntities(target, absent, alsoAbsent);
		assertThat(factory.mergeEntities(target, twoAbsent, defined).attributes()).containsEntry("owner", "alice");
	}

	@Test
	void convertsJavaValuesToCedarValues() {
		Map<String, Object> nested = new LinkedHashMap<>();
		nested.put("level", 3);
		nested.put("missing", null);

		assertThat(attributeValue("text")).isEqualTo(AttributeValue.fromString("text"));
		assertThat(attributeValue(7)).isEqualTo(AttributeValue.fromLongValue(7L));
		assertThat(attributeValue(new BigDecimal("1.5"))).isEqualTo(AttributeValue.fromDecimal("1.5"));
		assertThat(attributeValue(new BigDecimal("2"))).isEqualTo(AttributeValue.fromDecimal("2.0"));
		assertThat(attributeValue(InetAddress.getLoopbackAddress())).isEqualTo(AttributeValue.fromIpaddr("127.0.0.1"));
		assertThat(attributeValue(Instant.parse("2026-11-04T05:57:00.123456Z")))
				.isEqualTo(AttributeValue.fromDatetime("2026-11-04T05:57:00.123Z"));
		assertThat(attributeValue(Duration.ofMinutes(90))).isEqualTo(AttributeValue.fromDuration("5400000ms"));
		assertThat(attributeValue(ExtensionValue.ipaddr("10.0.0.0/8")))
				.isEqualTo(AttributeValue.fromIpaddr("10.0.0.0/8"));
		assertThat(attributeValue(List.of("a", "b"))).isEqualTo(
				AttributeValue.fromSet(List.of(AttributeValue.fromString("a"), AttributeValue.fromString("b"))));
		assertThat(attributeValue(nested))
				.isEqualTo(AttributeValue.fromRecord(Map.of("level", AttributeValue.fromLongValue(3L))));
		assertThat(attributeValue(null)).isNull();
		assertThatThrownBy(() -> attributeValue(new Object())).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("java.lang.Object");
	}

	@Test
	void rejectsCyclicValueContainersWithPaths() {
		Map<String, Object> cyclicMap = new LinkedHashMap<>();
		cyclicMap.put("self", cyclicMap);
		Map<String, Object> context = new LinkedHashMap<>();
		context.put("details", cyclicMap);
		AuthorizationRequest request = new AuthorizationRequest(alice, "ViewPhoto", new EntityRef("Photo", "42"),
				context, List.of());

		assertThatThrownBy(() -> factory.isAuthorized(target, request)).isInstanceOf(IllegalArgumentException.class)
				.hasMessage("Cyclic Cedar value at context.details.self refers back to context.details");

		List<Object> selfYieldingCollection = new ArrayList<>();
		selfYieldingCollection.add(selfYieldingCollection);
		assertThatThrownBy(() -> attributeValue(selfYieldingCollection)).isInstanceOf(IllegalArgumentException.class)
				.hasMessage("Cyclic Cedar value at attribute[0] refers back to attribute");

		Object[] cyclicArray = new Object[1];
		cyclicArray[0] = cyclicArray;
		assertThatThrownBy(() -> attributeValue(cyclicArray)).isInstanceOf(IllegalArgumentException.class)
				.hasMessage("Cyclic Cedar value at attribute[0] refers back to attribute");
	}

	@Test
	void rejectsIndirectContainerCyclesAndAcceptsSharedAcyclicValues() {
		Map<String, Object> map = new LinkedHashMap<>();
		List<Object> list = new ArrayList<>();
		map.put("items", list);
		list.add(map);

		assertThatThrownBy(() -> attributeValue(map)).isInstanceOf(IllegalArgumentException.class)
				.hasMessage("Cyclic Cedar value at attribute.items[0] refers back to attribute");

		Map<String, Object> shared = Map.of("level", 3);
		Map<String, Object> acyclic = new LinkedHashMap<>();
		acyclic.put("first", shared);
		acyclic.put("second", shared);
		AttributeValue sharedRecord = AttributeValue.fromRecord(Map.of("level", AttributeValue.fromLongValue(3L)));
		assertThat(attributeValue(acyclic))
				.isEqualTo(AttributeValue.fromRecord(Map.of("first", sharedRecord, "second", sharedRecord)));
	}

	@Test
	void buildsTokenRequest() {
		AuthorizationRequest request = AuthorizationRequest.of(PrincipalSource.accessToken("jwt"), "ViewPhoto",
				new EntityRef("Photo", "42"));

		IsAuthorizedWithTokenRequest sdkRequest = factory.isAuthorizedWithToken(target, request);

		assertThat(sdkRequest.accessToken()).isEqualTo("jwt");
		assertThat(sdkRequest.identityToken()).isNull();
		assertThat(sdkRequest.action().actionType()).isEqualTo("PhotoFlash::Action");
		assertThat(sdkRequest.resource()).isEqualTo(id("PhotoFlash::Photo", "42"));

		AuthorizationRequest explicitRootAction = new AuthorizationRequest(PrincipalSource.accessToken("jwt"),
				"ViewPhoto", new EntityRef("Photo", "42"), Map.of(), List.of(), "Action");
		assertThat(factory.isAuthorizedWithToken(target, explicitRootAction).action().actionType()).isEqualTo("Action");
	}

	@Test
	void passesBlankTokensAndExtensionValuesThrough() {
		AuthorizationRequest request = AuthorizationRequest.of(PrincipalSource.identityToken(""), "ViewPhoto",
				new EntityRef("Photo", "42"));

		assertThat(factory.isAuthorizedWithToken(target, request).identityToken()).isEmpty();
		assertThat(attributeValue(ExtensionValue.ipaddr(""))).isEqualTo(AttributeValue.fromIpaddr(""));
	}

	@Test
	void sendsEntitiesOfIdentitySourceTypesInTokenRequestsAsGiven() {
		AuthorizationRequest request = new AuthorizationRequest(PrincipalSource.identityToken("jwt"), "ViewPhoto",
				new EntityRef("Photo", "42"), Map.of(), List.of(Entity.of(new EntityRef("User", "bob"))));

		assertThat(factory.isAuthorizedWithToken(target, request).entities().entityList())
				.extracting(EntityItem::identifier).containsExactly(id("PhotoFlash::User", "bob"));
	}

	@Test
	void acceptsMoreThanOneHundredEntities() {
		List<Entity> albums = IntStream.range(0, 150).mapToObj(i -> Entity.of(new EntityRef("Album", "a" + i)))
				.toList();
		AuthorizationRequest request = new AuthorizationRequest(alice, "ViewPhoto", new EntityRef("Photo", "42"),
				Map.of(), albums);

		assertThat(factory.isAuthorized(target, request).entities().entityList()).hasSize(151);
	}

	@Test
	void mergesEntitiesThatDifferOnlyByNamespacePrefix() {
		Entity plain = new Entity(new EntityRef("Photo", "42"), Map.of("private", true), Set.of());
		Entity qualified = new Entity(new EntityRef("PhotoFlash::Photo", "42"), Map.of("owner", "alice"),
				Set.of(new EntityRef("Album", "a1")));
		AuthorizationRequest request = new AuthorizationRequest(alice, "ViewPhoto", plain.ref(), Map.of(),
				List.of(plain, qualified));

		List<EntityItem> entities = factory.isAuthorized(target, request).entities().entityList();

		assertThat(entities).extracting(EntityItem::identifier).containsExactly(id("PhotoFlash::User", "alice"),
				id("PhotoFlash::Photo", "42"));
		assertThat(entities.get(1).attributes()).containsKeys("private", "owner");
		assertThat(entities.get(1).parents()).containsExactly(id("PhotoFlash::Album", "a1"));
	}

	@Test
	void mergesCanonicalCedarSetsAndDeduplicatesParentAliases() {
		Entity plain = new Entity(new EntityRef("Photo", "42"), Map.of("tags", List.of("a", "b", "a")),
				Set.of(new EntityRef("Album", "a1")));
		Entity qualified = new Entity(new EntityRef("PhotoFlash::Photo", "42"),
				Map.of("tags",
						AttributeValue
								.fromSet(List.of(AttributeValue.fromString("b"), AttributeValue.fromString("a")))),
				Set.of(new EntityRef("PhotoFlash::Album", "a1")));
		AuthorizationRequest request = new AuthorizationRequest(alice, "ViewPhoto", plain.ref(), Map.of(),
				List.of(plain, qualified));

		EntityItem photo = factory.isAuthorized(target, request).entities().entityList().stream()
				.filter(item -> item.identifier().equals(id("PhotoFlash::Photo", "42"))).findFirst().orElseThrow();

		assertThat(photo.parents()).containsExactly(id("PhotoFlash::Album", "a1"));
	}

	@Test
	void keepsExplicitSdkEntityNamespacesWhenComparingDuplicates() {
		Entity plain = Entity.of(new EntityRef("Photo", "42"), Map.of("owner", EntityRef.of("User", "alice")));
		Entity rawSdk = Entity.of(new EntityRef("PhotoFlash::Photo", "42"),
				Map.of("owner", AttributeValue.fromEntityIdentifier(id("User", "alice"))));
		AuthorizationRequest request = new AuthorizationRequest(alice, "ViewPhoto", plain.ref(), Map.of(),
				List.of(plain, rawSdk));

		assertThatThrownBy(() -> factory.isAuthorized(target, request)).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("Conflicting definitions");
	}

	@Test
	void splitsBatchesIntoChunksOfThirty() {
		List<BatchAuthorizationRequest.Item> items = IntStream.range(0, 65)
				.mapToObj(i -> BatchAuthorizationRequest.Item.of("ViewPhoto", new EntityRef("Photo", "p" + i)))
				.toList();

		List<BatchIsAuthorizedRequest> requests = factory.batchIsAuthorized(target,
				new BatchAuthorizationRequest(alice, items, List.of()));

		assertThat(requests).extracting(request -> request.requests().size()).containsExactly(30, 30, 5);
		assertThat(requests.get(2).requests().get(4).resource()).isEqualTo(id("PhotoFlash::Photo", "p64"));
		assertThat(requests.get(0).requests().get(0).principal()).isEqualTo(id("PhotoFlash::User", "alice"));
	}

	@Test
	void batchKeepsExplicitActionTypesAndDefaultsNull() {
		List<BatchAuthorizationRequest.Item> items = List.of(
				BatchAuthorizationRequest.Item.of("ViewPhoto", new EntityRef("Photo", "1")),
				new BatchAuthorizationRequest.Item("ViewPhoto", new EntityRef("Photo", "2"), Map.of(), List.of(),
						"Action"),
				new BatchAuthorizationRequest.Item("ViewPhoto", new EntityRef("Photo", "3"), Map.of(), List.of(),
						"Other::Action"));

		List<BatchIsAuthorizedRequest> requests = factory.batchIsAuthorized(target,
				new BatchAuthorizationRequest(alice, items, List.of()));

		assertThat(requests.get(0).requests()).extracting(item -> item.action().actionType())
				.containsExactly("PhotoFlash::Action", "Action", "Other::Action");
	}

	@Test
	void batchCombinesItemAndSharedEntitiesForChunk() {
		Entity shared = Entity.of(new EntityRef("Album", "shared"));
		Entity firstAlbum = Entity.of(new EntityRef("Album", "a1"));
		Entity secondAlbum = Entity.of(new EntityRef("Album", "a2"));
		List<BatchAuthorizationRequest.Item> items = List.of(
				new BatchAuthorizationRequest.Item("ViewPhoto", new EntityRef("Photo", "1"), Map.of(),
						List.of(firstAlbum)),
				new BatchAuthorizationRequest.Item("ViewPhoto", new EntityRef("Photo", "2"), Map.of(),
						List.of(firstAlbum)),
				new BatchAuthorizationRequest.Item("ViewPhoto", new EntityRef("Photo", "3"), Map.of(),
						List.of(secondAlbum)));

		List<BatchIsAuthorizedRequest> requests = factory.batchIsAuthorized(target,
				new BatchAuthorizationRequest(alice, items, List.of(shared)));

		assertThat(requests).hasSize(1);
		assertThat(requests.get(0).requests()).hasSize(3);
		assertThat(requests.get(0).entities().entityList()).extracting(EntityItem::identifier).containsExactly(
				id("PhotoFlash::User", "alice"), id("PhotoFlash::Album", "shared"), id("PhotoFlash::Album", "a1"),
				id("PhotoFlash::Album", "a2"));
	}

	@Test
	void tokenBatchesIncludeItemEntitiesForChunk() {
		PolicyStoreTarget tokenTarget = new PolicyStoreTarget("policy-store-alias/photos", "PhotoFlash", "photos");
		List<BatchAuthorizationRequest.Item> items = List.of(
				new BatchAuthorizationRequest.Item("ViewPhoto", new EntityRef("Photo", "1"), Map.of(),
						List.of(Entity.of(new EntityRef("Album", "a1")))),
				new BatchAuthorizationRequest.Item("ViewPhoto", new EntityRef("Photo", "2"), Map.of(),
						List.of(Entity.of(new EntityRef("Album", "a2")))));

		List<BatchIsAuthorizedWithTokenRequest> requests = factory.batchIsAuthorizedWithToken(tokenTarget,
				new BatchAuthorizationRequest(PrincipalSource.accessToken("jwt"), items, List.of()));

		assertThat(requests).hasSize(1);
		assertThat(requests.get(0).requests()).hasSize(2);
		assertThat(requests.get(0).entities().entityList()).extracting(EntityItem::identifier)
				.containsExactly(id("PhotoFlash::Album", "a1"), id("PhotoFlash::Album", "a2"));
	}

	@Test
	void tokenBatchKeepsExplicitActionTypesAndDefaultsNull() {
		List<BatchAuthorizationRequest.Item> items = List.of(
				BatchAuthorizationRequest.Item.of("ViewPhoto", new EntityRef("Photo", "1")),
				new BatchAuthorizationRequest.Item("ViewPhoto", new EntityRef("Photo", "2"), Map.of(), List.of(),
						"Action"),
				new BatchAuthorizationRequest.Item("ViewPhoto", new EntityRef("Photo", "3"), Map.of(), List.of(),
						"Other::Action"));

		List<BatchIsAuthorizedWithTokenRequest> requests = factory.batchIsAuthorizedWithToken(target,
				new BatchAuthorizationRequest(PrincipalSource.accessToken("jwt"), items, List.of()));

		assertThat(requests.get(0).requests()).extracting(item -> item.action().actionType())
				.containsExactly("PhotoFlash::Action", "Action", "Other::Action");
	}

	@Test
	void rejectsConflictingEntityDefinitions() {
		Entity alicePhoto = new Entity(new EntityRef("Photo", "42"), Map.of("owner", "alice"), Set.of());
		Entity bobPhoto = new Entity(new EntityRef("Photo", "42"), Map.of("owner", "bob"), Set.of());
		AuthorizationRequest request = new AuthorizationRequest(alice, "ViewPhoto", alicePhoto.ref(), Map.of(),
				List.of(alicePhoto, bobPhoto));

		assertThatThrownBy(() -> factory.isAuthorized(target, request)).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("Conflicting definitions");
	}

	@Test
	void mapsBatchResultsByPositionAndValidatesResultCount() {
		BatchIsAuthorizedRequest request = factory.batchIsAuthorized(target, new BatchAuthorizationRequest(alice,
				List.of(BatchAuthorizationRequest.Item.of("ViewPhoto", new EntityRef("Photo", "1")),
						BatchAuthorizationRequest.Item.of("ViewPhoto", new EntityRef("Photo", "2"))),
				List.of())).get(0);
		BatchIsAuthorizedInputItem normalizedFirst = request.requests().get(0).toBuilder()
				.principal(id("PhotoFlash::User", "ALICE")).build();
		BatchIsAuthorizedOutputItem first = BatchIsAuthorizedOutputItem.builder().request(normalizedFirst)
				.decision(Decision.ALLOW).determiningPolicies(DeterminingPolicyItem.builder().policyId("p-1").build())
				.build();
		BatchIsAuthorizedOutputItem second = BatchIsAuthorizedOutputItem.builder().request(request.requests().get(1))
				.decision(Decision.DENY).build();
		List<AuthorizationOutcome> outcomes = factory.outcomes(request,
				BatchIsAuthorizedResponse.builder().results(first, second).build());
		assertThat(outcomes).extracting(AuthorizationOutcome::allowed).containsExactly(true, false);
		assertThat(outcomes.get(0).determiningPolicies()).containsExactly("p-1");

		assertThatThrownBy(() -> factory.outcomes(request, BatchIsAuthorizedResponse.builder().results(first).build()))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("1 results for 2 requests");
	}

	@Test
	void mapsDecisionPoliciesAndErrors() {
		AuthorizationOutcome outcome = factory.outcome(IsAuthorizedResponse.builder().decision(Decision.DENY)
				.errors(EvaluationErrorItem.builder().errorDescription("type error").build()).build());

		assertThat(outcome.allowed()).isFalse();
		assertThat(outcome.errors()).containsExactly("type error");
	}

	@Test
	void includesOnlyCurrentChunkEntitySlices() {
		List<BatchAuthorizationRequest.Item> items = IntStream.range(0, 65).mapToObj(i -> {
			Entity photo = Entity.of(new EntityRef("Photo", "p" + i));
			return new BatchAuthorizationRequest.Item("ViewPhoto", photo.ref(), Map.of(), List.of(photo));
		}).toList();

		List<BatchIsAuthorizedRequest> requests = factory.batchIsAuthorized(target,
				new BatchAuthorizationRequest(alice, items, List.of()));

		assertThat(requests).extracting(request -> request.requests().size()).containsExactly(30, 30, 5);
		assertThat(requests).extracting(request -> request.entities().entityList().size()).containsExactly(31, 31, 6);
		assertThat(requests.get(2).entities().entityList()).extracting(EntityItem::identifier)
				.contains(id("PhotoFlash::Photo", "p64")).doesNotContain(id("PhotoFlash::Photo", "p0"));
	}

	@Test
	void rejectsValuesThatCannotBeConverted() {
		assertThatThrownBy(() -> attributeValue(Map.of(1, "number"))).isInstanceOf(IllegalArgumentException.class)
				.hasMessage("attribute keys must be Strings, got 1");
	}

	@Test
	void sendsBlankRecordKeysAsGiven() {
		assertThat(attributeValue(Map.of(" ", "blank")))
				.isEqualTo(AttributeValue.fromRecord(Map.of(" ", AttributeValue.fromString("blank"))));
	}

	@Test
	void formatsDecimalsWithoutChangingTheirValues() {
		assertThat(attributeValue(0.1f)).isEqualTo(AttributeValue.fromDecimal("0.1"));
		assertThat(attributeValue(2.5d)).isEqualTo(AttributeValue.fromDecimal("2.5"));
		assertThat(attributeValue(0.1 + 0.2)).isEqualTo(AttributeValue.fromDecimal("0.30000000000000004"));
		assertThat(attributeValue(1.23455d)).isEqualTo(AttributeValue.fromDecimal("1.23455"));
		assertThat(attributeValue(new BigDecimal("1.50000"))).isEqualTo(AttributeValue.fromDecimal("1.50000"));
		assertThat(attributeValue(new BigDecimal("100"))).isEqualTo(AttributeValue.fromDecimal("100.0"));
		assertThat(attributeValue(new BigDecimal("-0.1234"))).isEqualTo(AttributeValue.fromDecimal("-0.1234"));
		assertThat(attributeValue(new BigDecimal("922337203685477.5807")))
				.isEqualTo(AttributeValue.fromDecimal("922337203685477.5807"));
	}

	@Test
	void leavesDecimalValidationToVerifiedPermissions() {
		assertThat(attributeValue(new BigDecimal("1.23456"))).isEqualTo(AttributeValue.fromDecimal("1.23456"));
		assertThat(attributeValue(new BigDecimal("922337203685477.5808")))
				.isEqualTo(AttributeValue.fromDecimal("922337203685477.5808"));
		assertThat(attributeValue(1e20)).isEqualTo(AttributeValue.fromDecimal("1.0E20"));
		assertThat(attributeValue(Double.NaN)).isEqualTo(AttributeValue.fromDecimal("NaN"));
		assertThat(attributeValue(Double.POSITIVE_INFINITY)).isEqualTo(AttributeValue.fromDecimal("Infinity"));
	}

	@Test
	void sendsTokenContextKeyAsGiven() {
		AuthorizationRequest request = new AuthorizationRequest(PrincipalSource.accessToken("header.payload.sig"),
				"ViewPhoto", new EntityRef("Photo", "1"), Map.of("token", "own value"), List.of());

		assertThat(factory.isAuthorizedWithToken(target, request).context().contextMap()).containsEntry("token",
				AttributeValue.fromString("own value"));
	}

	private AttributeValue attributeValue(Object value) {
		return factory.attributeValue(new PolicyStoreTarget("unused", null), value, "attribute");
	}

	private static EntityIdentifier id(String type, String id) {
		return EntityIdentifier.builder().entityType(type).entityId(id).build();
	}
}
