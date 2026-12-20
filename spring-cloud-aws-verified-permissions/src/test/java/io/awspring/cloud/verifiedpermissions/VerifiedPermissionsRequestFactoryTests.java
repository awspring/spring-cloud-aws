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
import java.math.BigInteger;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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
	void sharedActionCustomizationAppliesToSingleAndBatchRequests() {
		VerifiedPermissionsRequestFactory custom = new VerifiedPermissionsRequestFactory() {
			@Override
			protected ActionIdentifier action(PolicyStoreTarget target, String action, String actionType) {
				return super.action(target, "custom-" + action, actionType);
			}
		};
		AuthorizationRequest single = AuthorizationRequest.of(alice, "ViewPhoto", EntityRef.of("Photo", "1"));
		BatchAuthorizationRequest batch = new BatchAuthorizationRequest(alice,
				List.of(BatchAuthorizationRequest.Item.of("ViewPhoto", EntityRef.of("Photo", "1"))), List.of());

		assertThat(custom.isAuthorized(target, single).action().actionId()).isEqualTo("custom-ViewPhoto");
		assertThat(custom.batchIsAuthorized(target, batch).get(0).requests().get(0).action().actionId())
				.isEqualTo("custom-ViewPhoto");
	}

	@Test
	void passesAwsDomainStringsThrough() {
		PolicyStoreTarget unvalidatedTarget = new PolicyStoreTarget(" ps ", " ns ");
		AuthorizationRequest request = AuthorizationRequest.of(alice, "", new EntityRef("", "42"));

		IsAuthorizedRequest sdkRequest = factory.isAuthorized(unvalidatedTarget, request);

		assertThat(sdkRequest.policyStoreId()).isEqualTo(" ps ");
		assertThat(sdkRequest.action())
				.isEqualTo(ActionIdentifier.builder().actionType(" ns ::Action").actionId("").build());
		assertThat(sdkRequest.resource()).isEqualTo(id(" ns ::", "42"));
		assertThat(unvalidatedTarget.namespace()).isEqualTo(" ns ");
	}

	@Test
	void keepsTypesThatAlreadyHaveANamespace() {
		assertThat(target.qualifyType("Other::Photo")).isEqualTo("Other::Photo");
		assertThat(new PolicyStoreTarget("ps", null).qualifyType("Photo")).isEqualTo("Photo");
	}

	@Test
	void qualifiesTypesWithTheTargetNamespace() {
		assertThat(target.qualifyType("Photo")).isEqualTo("PhotoFlash::Photo");
		assertThat(target.qualifyType("Other::Photo")).isEqualTo("Other::Photo");
		assertThat(new PolicyStoreTarget("ps", null).qualifyType("Photo")).isEqualTo("Photo");
		assertThatThrownBy(() -> new PolicyStoreTarget(null, "PhotoFlash")).isInstanceOf(IllegalArgumentException.class)
				.hasMessage("policyStoreId must not be blank");
		assertThatThrownBy(() -> new PolicyStoreTarget(" ", null)).isInstanceOf(IllegalArgumentException.class)
				.hasMessage("policyStoreId must not be blank");
		assertThatThrownBy(() -> new PolicyStoreTarget("ps", "")).isInstanceOf(IllegalArgumentException.class)
				.hasMessage("namespace must be null or not blank");
	}

	@Test
	void bigIntegerOutsideTheLongRangeFailsWithItsPath() {
		assertThat(factory.attributeValue(target, BigInteger.valueOf(Long.MAX_VALUE), "context.size").longValue())
				.isEqualTo(Long.MAX_VALUE);
		assertThatThrownBy(() -> factory.attributeValue(target, BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE),
				"context.size")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("context.size")
				.hasMessageContaining("outside the supported range");
	}

	@Test
	void sendsAScopedIpv6AddressWithoutItsScopeId() throws Exception {
		// Finding: InetAddress.getHostAddress() keeps the scope id, which is not part of a Cedar ipaddr.
		byte[] linkLocal = InetAddress.getByName("fe80::1").getAddress();
		InetAddress scoped = Inet6Address.getByAddress(null, linkLocal, 1);

		assertThat(factory.attributeValue(target, scoped, "context.ip").ipaddr()).isEqualTo("fe80:0:0:0:0:0:0:1");
	}

	@Test
	void rejectsAnEntityAsAnAttributeValueInsteadOfDroppingItsData() {
		Entity owner = Entity.of(new EntityRef("User", "bob"), Map.of("suspended", true));

		assertThatThrownBy(() -> factory.attributeValue(target, Map.of("owner", owner), "entity Photo::\"1\""))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("Cannot send an Entity as the value at entity Photo::\"1\".owner. Use its EntityRef and add"
						+ " the Entity to the entities of the request.");
	}

	@Test
	void durationOutsideTheLongMillisecondRangeFailsWithItsPath() {
		assertThat(factory.attributeValue(target, Duration.ofNanos(1_500_000), "context.ttl"))
				.isEqualTo(AttributeValue.fromDuration("1ms"));
		assertThatThrownBy(() -> factory.attributeValue(target, Duration.ofSeconds(Long.MAX_VALUE), "context.ttl"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("Cedar duration at context.ttl is outside the supported range");
	}

	@Test
	void conversionErrorsNameTheTypeButNotTheValue() {
		BigDecimal salary = new BigDecimal("98765.43219");

		assertThatThrownBy(() -> factory.attributeValue(target, salary, "entity User::\"bob\".salary"))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("java.math.BigDecimal")
				.hasMessageNotContaining("98765");
		assertThatThrownBy(() -> factory.attributeValue(target, Instant.MAX, "context.at"))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("context.at")
				.hasMessageContaining("java.time.Instant").hasMessageNotContaining("1000000000");
	}

	@Test
	void datetimesKeepTheirProlepticYear() {
		assertThat(factory.attributeValue(target, Instant.parse("0000-06-01T12:00:00Z"), "context.at"))
				.isEqualTo(AttributeValue.fromDatetime("0000-06-01T12:00:00.000Z"));
		assertThat(factory.attributeValue(target, Instant.parse("0001-06-01T12:00:00Z"), "context.at"))
				.isEqualTo(AttributeValue.fromDatetime("0001-06-01T12:00:00.000Z"));
		assertThat(factory.attributeValue(target, Instant.parse("9999-12-31T23:59:59.999999Z"), "context.at"))
				.isEqualTo(AttributeValue.fromDatetime("9999-12-31T23:59:59.999Z"));
		assertThat(factory.attributeValue(target, LocalDate.of(0, 6, 1), "context.on"))
				.isEqualTo(AttributeValue.fromDatetime("0000-06-01"));
	}

	@Test
	void datetimesOutsideCedarYearsAreSentForVerifiedPermissionsToReject() {
		assertThat(factory.attributeValue(target, Instant.parse("-0001-12-31T23:59:59.999Z"), "context.at"))
				.isEqualTo(AttributeValue.fromDatetime("-0001-12-31T23:59:59.999Z"));
		assertThat(factory.attributeValue(target, Instant.parse("+10000-01-01T00:00:00Z"), "context.at"))
				.isEqualTo(AttributeValue.fromDatetime("+10000-01-01T00:00:00.000Z"));
		assertThat(factory.attributeValue(target, LocalDate.of(10000, 1, 1), "context.on"))
				.isEqualTo(AttributeValue.fromDatetime("+10000-01-01"));
	}

	@Test
	void formatsDatetimesWithACustomFormatterInUtc() {
		VerifiedPermissionsRequestFactory custom = new VerifiedPermissionsRequestFactory();
		DateTimeFormatter formatter = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ssXXX");
		custom.setDatetimeFormatter(formatter);

		assertThat(custom.getDatetimeFormatter()).isSameAs(formatter);
		assertThat(custom.attributeValue(target, Instant.parse("2026-03-01T01:30:00.123Z"), "context.at"))
				.isEqualTo(AttributeValue.fromDatetime("2026-03-01T01:30:00Z"));
		assertThat(custom.attributeValue(target, OffsetDateTime.of(2026, 3, 1, 1, 30, 0, 0, ZoneOffset.ofHours(2)),
				"context.at")).isEqualTo(AttributeValue.fromDatetime("2026-02-28T23:30:00Z"));
		assertThat(custom.attributeValue(target, LocalDate.of(2026, 3, 1), "context.on"))
				.isEqualTo(AttributeValue.fromDatetime("2026-03-01"));
	}

	@Test
	void datetimeFormatterThatCannotFormatTheValueFailsWithItsPath() {
		VerifiedPermissionsRequestFactory custom = new VerifiedPermissionsRequestFactory();
		custom.setDatetimeFormatter(DateTimeFormatter.ofPattern("uuuu-MM-dd VV"));

		assertThatThrownBy(() -> custom.attributeValue(target, Instant.EPOCH, "context.at"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("Cannot format the java.time.Instant at context.at as a Cedar datetime");
	}

	@Test
	void rejectsInvalidSettings() {
		assertThatThrownBy(() -> factory.setMaxBatchSize(0)).isInstanceOf(IllegalArgumentException.class)
				.hasMessage("maxBatchSize must be greater than zero");
		assertThatThrownBy(() -> factory.setDatetimeFormatter(null)).isInstanceOf(IllegalArgumentException.class)
				.hasMessage("datetimeFormatter must not be null");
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

		assertThatThrownBy(
				() -> new AuthorizationRequest(alice, "ViewPhoto", new EntityRef("Photo", "42"), context, List.of()))
				.isInstanceOf(IllegalArgumentException.class)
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
	void sendsIdenticalDuplicateEntitiesOnce() {
		Entity photo = new Entity(new EntityRef("Photo", "42"), Map.of("private", true),
				Set.of(new EntityRef("Album", "a1")));
		Entity photoCopy = new Entity(new EntityRef("Photo", "42"), Map.of("private", true),
				Set.of(new EntityRef("Album", "a1")));
		Entity album = Entity.of(new EntityRef("Album", "a1"));
		Entity principalCopy = new Entity(new EntityRef("User", "alice"), Map.of(),
				Set.of(new EntityRef("Role", "ADMIN")));
		AuthorizationRequest request = new AuthorizationRequest(alice, "ViewPhoto", photo.ref(), Map.of(),
				List.of(photo, album, photoCopy, principalCopy, album));

		List<EntityItem> entities = factory.isAuthorized(target, request).entities().entityList();

		assertThat(entities).extracting(EntityItem::identifier).containsExactly(id("PhotoFlash::User", "alice"),
				id("PhotoFlash::Photo", "42"), id("PhotoFlash::Album", "a1"));
		assertThat(entities.get(1).parents()).containsExactly(id("PhotoFlash::Album", "a1"));
	}

	@Test
	void sendsAnEntitySharedByBatchItemsOncePerChunk() {
		Entity album = new Entity(new EntityRef("Album", "a1"), Map.of("owner", "alice"), Set.of());
		List<BatchAuthorizationRequest.Item> items = IntStream.range(0, 35)
				.mapToObj(i -> new BatchAuthorizationRequest.Item("ViewPhoto", new EntityRef("Photo", "p" + i),
						Map.of(), List.of(new Entity(album.ref(), Map.of("owner", "alice"), Set.of()))))
				.toList();

		List<BatchIsAuthorizedRequest> requests = factory.batchIsAuthorized(target,
				new BatchAuthorizationRequest(alice, items, List.of(album)));
		List<BatchIsAuthorizedWithTokenRequest> tokenRequests = factory.batchIsAuthorizedWithToken(target,
				new BatchAuthorizationRequest(PrincipalSource.accessToken("jwt"), items, List.of(album)));

		assertThat(requests).extracting(request -> request.requests().size()).containsExactly(30, 5);
		assertThat(requests)
				.allSatisfy(request -> assertThat(request.entities().entityList()).extracting(EntityItem::identifier)
						.containsExactly(id("PhotoFlash::User", "alice"), id("PhotoFlash::Album", "a1")));
		assertThat(tokenRequests).hasSize(2).allSatisfy(request -> assertThat(request.entities().entityList())
				.extracting(EntityItem::identifier).containsExactly(id("PhotoFlash::Album", "a1")));
	}

	@Test
	void rejectsDifferentDefinitionsOfOneEntityInABatchChunk() {
		Entity aliceAlbum = new Entity(new EntityRef("Album", "a1"), Map.of("owner", "alice"), Set.of());
		Entity bobAlbum = new Entity(new EntityRef("Album", "a1"), Map.of("owner", "bob"), Set.of());
		BatchAuthorizationRequest.Item first = new BatchAuthorizationRequest.Item("ViewPhoto",
				new EntityRef("Photo", "1"), Map.of(), List.of(aliceAlbum));
		BatchAuthorizationRequest.Item second = new BatchAuthorizationRequest.Item("ViewPhoto",
				new EntityRef("Photo", "2"), Map.of(), List.of(bobAlbum));

		assertThatThrownBy(() -> factory.batchIsAuthorized(target,
				new BatchAuthorizationRequest(alice, List.of(first, second), List.of())))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("Album::\"a1\" is defined more than once");
		assertThatThrownBy(() -> factory.batchIsAuthorizedWithToken(target,
				new BatchAuthorizationRequest(PrincipalSource.accessToken("jwt"), List.of(first, second), List.of())))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("Album::\"a1\" is defined more than once");
		assertThatThrownBy(() -> factory.batchIsAuthorized(target,
				new BatchAuthorizationRequest(alice, List.of(first), List.of(bobAlbum))))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("Album::\"a1\" is defined more than once");
	}

	@Test
	void comparesEntitiesOnlyWithinOneBatchChunk() {
		// Each SDK request is checked on its own, so items in different chunks may define an entity differently.
		Entity aliceAlbum = new Entity(new EntityRef("Album", "a1"), Map.of("owner", "alice"), Set.of());
		Entity bobAlbum = new Entity(new EntityRef("Album", "a1"), Map.of("owner", "bob"), Set.of());
		List<BatchAuthorizationRequest.Item> items = IntStream.range(0, 31)
				.mapToObj(i -> new BatchAuthorizationRequest.Item("ViewPhoto", new EntityRef("Photo", "p" + i),
						Map.of(), List.of(i < 30 ? aliceAlbum : bobAlbum)))
				.toList();

		List<BatchIsAuthorizedRequest> requests = factory.batchIsAuthorized(target,
				new BatchAuthorizationRequest(alice, items, List.of()));

		assertThat(requests).hasSize(2);
		assertThat(requests).extracting(request -> request.entities().entityList().get(1).attributes().get("owner"))
				.containsExactly(AttributeValue.fromString("alice"), AttributeValue.fromString("bob"));
	}

	@Test
	void rejectsQualifiedAndUnqualifiedRefsOfOneEntityWithDifferentContent() {
		Entity plain = new Entity(new EntityRef("Photo", "42"), Map.of("private", true), Set.of());
		Entity qualified = new Entity(new EntityRef("PhotoFlash::Photo", "42"), Map.of("owner", "alice"),
				Set.of(new EntityRef("Album", "a1")));
		AuthorizationRequest request = new AuthorizationRequest(alice, "ViewPhoto", plain.ref(), Map.of(),
				List.of(plain, qualified));

		assertThatThrownBy(() -> factory.isAuthorized(target, request)).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("PhotoFlash::Photo::\"42\" is defined more than once");
	}

	@Test
	void sendsQualifiedAndUnqualifiedSpellingsOfTheSameDefinitionOnce() {
		Entity plainOwner = Entity.of(new EntityRef("Photo", "42"), Map.of("owner", EntityRef.of("User", "alice")));
		Entity rawSdkOwner = Entity.of(new EntityRef("PhotoFlash::Photo", "42"),
				Map.of("owner", AttributeValue.fromEntityIdentifier(id("PhotoFlash::User", "alice"))));
		AuthorizationRequest request = new AuthorizationRequest(alice, "ViewPhoto", plainOwner.ref(), Map.of(),
				List.of(plainOwner, rawSdkOwner));

		assertThat(factory.isAuthorized(target, request).entities().entityList())
				.filteredOn(item -> item.identifier().equals(id("PhotoFlash::Photo", "42"))).singleElement();
	}

	@Test
	void comparesDuplicatesByTheirWireFormIgnoringSetAndParentOrder() {
		Entity first = new Entity(new EntityRef("Photo", "42"),
				Map.of("tags", new String[] { "a", "b" }, "labels", new LinkedHashSet<>(List.of("x", "y"))),
				new LinkedHashSet<>(List.of(new EntityRef("Album", "a1"), new EntityRef("Album", "a2"))));
		Entity second = new Entity(new EntityRef("Photo", "42"),
				Map.of("tags", new String[] { "b", "a" }, "labels", new LinkedHashSet<>(List.of("y", "x"))),
				new LinkedHashSet<>(List.of(new EntityRef("Album", "a2"), new EntityRef("Album", "a1"))));
		AuthorizationRequest request = new AuthorizationRequest(alice, "ViewPhoto", first.ref(), Map.of(),
				List.of(first, second));

		assertThat(first).isNotEqualTo(second);
		assertThat(factory.isAuthorized(target, request).entities().entityList())
				.filteredOn(item -> item.identifier().equals(id("PhotoFlash::Photo", "42"))).singleElement();
	}

	@Test
	void customAttributeValueConvertsApplicationTypesAlsoInsideContainers() {
		VerifiedPermissionsRequestFactory custom = new VerifiedPermissionsRequestFactory() {
			@Override
			protected AttributeValue customAttributeValue(PolicyStoreTarget target, Object value, String path) {
				return value instanceof Money money ? AttributeValue.fromDecimal(money.amount()) : null;
			}
		};

		assertThat(custom.attributeValue(target, Map.of("prices", List.of(new Money("1.5"))), "context"))
				.isEqualTo(AttributeValue.fromRecord(
						Map.of("prices", AttributeValue.fromSet(List.of(AttributeValue.fromDecimal("1.5"))))));
		assertThat(custom.attributeValue(target, "text", "context.name")).isEqualTo(AttributeValue.fromString("text"));
	}

	record Money(String amount) {
	}

	@Test
	void rejectsARequestEntityThatRedefinesThePrincipal() {
		Entity redefined = new Entity(new EntityRef("PhotoFlash::User", "alice"), Map.of(),
				Set.of(new EntityRef("Role", "ADMIN"), new EntityRef("Role", "OWNER")));
		AuthorizationRequest request = new AuthorizationRequest(alice, "ViewPhoto", new EntityRef("Photo", "42"),
				Map.of(), List.of(redefined));

		assertThatThrownBy(() -> factory.isAuthorized(target, request)).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("PhotoFlash::User::\"alice\" is defined more than once");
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
	void splitsBatchesIntoChunksOfTheConfiguredMaxBatchSize() {
		VerifiedPermissionsRequestFactory custom = new VerifiedPermissionsRequestFactory();
		custom.setMaxBatchSize(50);
		List<BatchAuthorizationRequest.Item> items = IntStream.range(0, 65)
				.mapToObj(i -> BatchAuthorizationRequest.Item.of("ViewPhoto", new EntityRef("Photo", "p" + i)))
				.toList();

		assertThat(custom.getMaxBatchSize()).isEqualTo(50);
		assertThat(custom.batchIsAuthorized(target, new BatchAuthorizationRequest(alice, items, List.of())))
				.extracting(request -> request.requests().size()).containsExactly(50, 15);
		assertThat(custom.batchIsAuthorizedWithToken(target,
				new BatchAuthorizationRequest(PrincipalSource.accessToken("jwt"), items, List.of())))
				.extracting(request -> request.requests().size()).containsExactly(50, 15);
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
		PolicyStoreTarget tokenTarget = new PolicyStoreTarget("policy-store-alias/photos", "PhotoFlash");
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
				.hasMessage("Entity PhotoFlash::Photo::\"42\" is defined more than once with different attributes or"
						+ " parents. Define each entity once.");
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
	void formatsValidCedarDecimalsWithoutScientificNotationOrRounding() {
		assertThat(attributeValue(0.1f)).isEqualTo(AttributeValue.fromDecimal("0.1"));
		assertThat(attributeValue(2.5d)).isEqualTo(AttributeValue.fromDecimal("2.5"));
		assertThat(attributeValue(1.0E7)).isEqualTo(AttributeValue.fromDecimal("10000000.0"));
		assertThat(attributeValue(0.0001)).isEqualTo(AttributeValue.fromDecimal("0.0001"));
		assertThat(attributeValue(new BigDecimal("1.50000"))).isEqualTo(AttributeValue.fromDecimal("1.5"));
		assertThat(attributeValue(new BigDecimal("100"))).isEqualTo(AttributeValue.fromDecimal("100.0"));
		assertThat(attributeValue(new BigDecimal("-0.1234"))).isEqualTo(AttributeValue.fromDecimal("-0.1234"));
		assertThat(attributeValue(new BigDecimal("922337203685477.5807")))
				.isEqualTo(AttributeValue.fromDecimal("922337203685477.5807"));
	}

	@Test
	void rejectsDecimalsThatRequireRoundingAndSendsValuesOutsideCedarRange() {
		assertThatThrownBy(() -> attributeValue(0.1 + 0.2)).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("without rounding").hasMessageContaining("four fractional digits");
		assertThatThrownBy(() -> attributeValue(1.23455d)).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("without rounding");
		assertThatThrownBy(() -> attributeValue(new BigDecimal("1.23456"))).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("without rounding");
		assertThat(attributeValue(new BigDecimal("922337203685477.5808")))
				.isEqualTo(AttributeValue.fromDecimal("922337203685477.5808"));
		assertThat(attributeValue(1e20)).isEqualTo(AttributeValue.fromDecimal("100000000000000000000.0"));
		assertThatThrownBy(() -> attributeValue(Double.NaN)).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("to a Cedar decimal");
		assertThatThrownBy(() -> attributeValue(Double.POSITIVE_INFINITY)).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("to a Cedar decimal");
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

	@Test
	void buildsResourceBatchesWithOnePrincipalPerItem() {
		Entity photo = new Entity(new EntityRef("Photo", "42"), Map.of("owner", new EntityRef("User", "alice")),
				Set.of());
		PrincipalSource.EntityPrincipal aliceAdmin = PrincipalSource
				.entity(new Entity(new EntityRef("User", "alice"), Map.of(), Set.of(new EntityRef("Role", "ADMIN"))));
		PrincipalSource.EntityPrincipal bob = new PrincipalSource.EntityPrincipal(
				new Entity(new EntityRef("User", "bob"), Map.of(), Set.of(new EntityRef("Role", "EDITOR"))),
				List.of(Entity.of(new EntityRef("Role", "EDITOR"))));
		ResourceBatchAuthorizationRequest request = ResourceBatchAuthorizationRequest
				.builder(new EntityRef("Photo", "42")).addItem(aliceAdmin, "EditPhoto")
				.addItem(ResourceBatchAuthorizationRequest.Item.builder(bob, "EditPhoto").context(Map.of("mfa", true))
						.actionType("PhotoFlash::Action").build())
				.sharedEntities(photo).build();

		List<BatchIsAuthorizedRequest> requests = factory.batchIsAuthorized(target, request);

		assertThat(requests).singleElement().satisfies(sdkRequest -> {
			assertThat(sdkRequest.policyStoreId()).isEqualTo("policy-store-alias/photos");
			assertThat(sdkRequest.requests()).extracting(BatchIsAuthorizedInputItem::principal)
					.containsExactly(id("PhotoFlash::User", "alice"), id("PhotoFlash::User", "bob"));
			assertThat(sdkRequest.requests()).extracting(BatchIsAuthorizedInputItem::resource)
					.containsOnly(id("PhotoFlash::Photo", "42"));
			assertThat(sdkRequest.requests()).extracting(item -> item.action().actionId()).containsExactly("EditPhoto",
					"EditPhoto");
			assertThat(sdkRequest.requests().get(1).context().contextMap()).containsEntry("mfa",
					AttributeValue.fromBooleanValue(true));
			assertThat(sdkRequest.entities().entityList()).extracting(EntityItem::identifier).containsExactly(
					id("PhotoFlash::Photo", "42"), id("PhotoFlash::User", "alice"), id("PhotoFlash::User", "bob"),
					id("PhotoFlash::Role", "EDITOR"));
			assertThat(sdkRequest.entities().entityList().get(1).parents())
					.containsExactly(id("PhotoFlash::Role", "ADMIN"));
		});
	}

	@Test
	void splitsResourceBatchesIntoChunksOfTheMaxBatchSize() {
		List<ResourceBatchAuthorizationRequest.Item> items = IntStream.range(0, 65)
				.mapToObj(i -> ResourceBatchAuthorizationRequest.Item
						.of(PrincipalSource.entity(new EntityRef("User", "u" + i)), "EditPhoto"))
				.toList();
		ResourceBatchAuthorizationRequest request = new ResourceBatchAuthorizationRequest(new EntityRef("Photo", "42"),
				items, List.of());

		List<BatchIsAuthorizedRequest> requests = factory.batchIsAuthorized(target, request);

		assertThat(requests).extracting(sdkRequest -> sdkRequest.requests().size()).containsExactly(30, 30, 5);
		assertThat(requests).extracting(sdkRequest -> sdkRequest.entities().entityList().size()).containsExactly(30, 30,
				5);
		assertThat(requests.get(2).requests().get(4).principal()).isEqualTo(id("PhotoFlash::User", "u64"));
	}

	@Test
	void resourceBatchSendsARepeatedPrincipalOnceAndRejectsConflictingDefinitions() {
		Entity aliceAdmin = new Entity(new EntityRef("User", "alice"), Map.of(),
				Set.of(new EntityRef("Role", "ADMIN")));
		Entity aliceGuest = new Entity(new EntityRef("User", "alice"), Map.of(),
				Set.of(new EntityRef("Role", "GUEST")));
		EntityRef photo = new EntityRef("Photo", "42");

		List<BatchIsAuthorizedRequest> requests = factory.batchIsAuthorized(target,
				ResourceBatchAuthorizationRequest.builder(photo)
						.addItem(PrincipalSource.entity(aliceAdmin), "ViewPhoto")
						.addItem(PrincipalSource.entity(aliceAdmin), "EditPhoto").build());

		assertThat(requests.get(0).entities().entityList()).extracting(EntityItem::identifier)
				.containsExactly(id("PhotoFlash::User", "alice"));
		assertThatThrownBy(() -> factory.batchIsAuthorized(target,
				ResourceBatchAuthorizationRequest.builder(photo)
						.addItem(PrincipalSource.entity(aliceAdmin), "ViewPhoto")
						.addItem(PrincipalSource.entity(aliceGuest), "EditPhoto").build()))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("PhotoFlash::User::\"alice\" is defined more than once");
	}

	private static EntityIdentifier id(String type, String id) {
		return EntityIdentifier.builder().entityType(type).entityId(id).build();
	}
}
