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
import java.net.InetAddress;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.verifiedpermissions.model.AttributeValue;
import software.amazon.awssdk.services.verifiedpermissions.model.BatchIsAuthorizedRequest;
import software.amazon.awssdk.services.verifiedpermissions.model.EntityIdentifier;
import software.amazon.awssdk.services.verifiedpermissions.model.EntityItem;
import software.amazon.awssdk.services.verifiedpermissions.model.IsAuthorizedRequest;

/**
 * Conversion of complex, nested Java values to Cedar values by {@link VerifiedPermissionsRequestFactory}.
 */
class VerifiedPermissionsRequestFactoryCedarValueTests {

	private final VerifiedPermissionsRequestFactory factory = new VerifiedPermissionsRequestFactory();

	private final PolicyStoreTarget target = new PolicyStoreTarget("policy-store-alias/photos", "PhotoFlash");

	private final PrincipalSource alice = new PrincipalSource.EntityPrincipal(
			new Entity(new EntityRef("User", "alice"), Map.of(), Set.of(new EntityRef("Role", "ADMIN"))), List.of());

	@Test
	void convertsDeeplyNestedContextToACedarRecordTree() throws Exception {
		Map<String, Object> secondStep = new LinkedHashMap<>();
		secondStep.put("step", 2);
		secondStep.put("note", null);
		secondStep.put("approvedBy", Optional.empty());

		Map<String, Object> requestDetails = new LinkedHashMap<>();
		requestDetails.put("sourceIp", InetAddress.getByAddress(new byte[] { 10, 1, 2, 3 }));
		requestDetails.put("allowedNetwork", ExtensionValue.ipaddr("10.0.0.0/8"));
		requestDetails.put("at", OffsetDateTime.of(2026, 3, 1, 1, 30, 0, 0, ZoneOffset.ofHours(2)));
		requestDetails.put("zoned", ZonedDateTime.of(2026, 7, 1, 12, 0, 0, 5_000_000, ZoneId.of("America/New_York")));
		requestDetails.put("local", LocalDateTime.of(2026, 1, 2, 3, 4, 5));
		requestDetails.put("day", LocalDate.of(2026, 2, 28));
		requestDetails.put("ttl", Duration.ofMillis(-1500));
		requestDetails.put("window", ExtensionValue.duration("1h30m"));
		requestDetails.put("owner", new EntityRef("User", "bob"));
		requestDetails.put("foreignOwner", new EntityRef("Other::User", "carol"));
		requestDetails.put("price", new BigDecimal("12.3400"));
		requestDetails.put("ratio", 0.25d);
		requestDetails.put("factor", 1.5f);
		requestDetails.put("smallest", BigInteger.valueOf(Long.MIN_VALUE));
		requestDetails.put("level", Level.HIGH);
		requestDetails.put("initial", 'x');
		requestDetails.put("maybe", Optional.of(7));
		requestDetails.put("absent", Optional.empty());
		requestDetails.put("nothing", null);
		requestDetails.put("history", List.of(Map.of("step", 1, "by", new EntityRef("User", "alice")), secondStep));
		requestDetails.put("matrix", List.of(List.of(1, 2), List.of()));
		requestDetails.put("scores", new int[] { 3, 4 });
		requestDetails.put("sdk", AttributeValue.fromBooleanValue(true));

		Map<String, Object> context = new LinkedHashMap<>();
		context.put("request", requestDetails);
		context.put("mfa", true);

		AuthorizationRequest request = AuthorizationRequest.builder(alice, "ViewPhoto", new EntityRef("Photo", "42"))
				.context(context).build();

		IsAuthorizedRequest sdkRequest = factory.isAuthorized(target, request);

		Map<String, AttributeValue> expectedDetails = new LinkedHashMap<>();
		expectedDetails.put("sourceIp", AttributeValue.fromIpaddr("10.1.2.3"));
		expectedDetails.put("allowedNetwork", AttributeValue.fromIpaddr("10.0.0.0/8"));
		expectedDetails.put("at", AttributeValue.fromDatetime("2026-02-28T23:30:00.000Z"));
		expectedDetails.put("zoned", AttributeValue.fromDatetime("2026-07-01T16:00:00.005Z"));
		expectedDetails.put("local", AttributeValue.fromDatetime("2026-01-02T03:04:05.000Z"));
		expectedDetails.put("day", AttributeValue.fromDatetime("2026-02-28"));
		expectedDetails.put("ttl", AttributeValue.fromDuration("-1500ms"));
		expectedDetails.put("window", AttributeValue.fromDuration("1h30m"));
		expectedDetails.put("owner", entity("PhotoFlash::User", "bob"));
		expectedDetails.put("foreignOwner", entity("Other::User", "carol"));
		expectedDetails.put("price", AttributeValue.fromDecimal("12.34"));
		expectedDetails.put("ratio", AttributeValue.fromDecimal("0.25"));
		expectedDetails.put("factor", AttributeValue.fromDecimal("1.5"));
		expectedDetails.put("smallest", AttributeValue.fromLongValue(Long.MIN_VALUE));
		expectedDetails.put("level", AttributeValue.fromString("HIGH"));
		expectedDetails.put("initial", AttributeValue.fromString("x"));
		expectedDetails.put("maybe", AttributeValue.fromLongValue(7L));
		expectedDetails.put("history",
				set(record(Map.of("step", AttributeValue.fromLongValue(1L), "by", entity("PhotoFlash::User", "alice"))),
						record(Map.of("step", AttributeValue.fromLongValue(2L)))));
		expectedDetails.put("matrix",
				set(set(AttributeValue.fromLongValue(1L), AttributeValue.fromLongValue(2L)), set()));
		expectedDetails.put("scores", set(AttributeValue.fromLongValue(3L), AttributeValue.fromLongValue(4L)));
		expectedDetails.put("sdk", AttributeValue.fromBooleanValue(true));

		assertThat(sdkRequest.context().contextMap()).containsOnlyKeys("request", "mfa").containsEntry("mfa",
				AttributeValue.fromBooleanValue(true));
		AttributeValue details = sdkRequest.context().contextMap().get("request");
		assertThat(details.record()).doesNotContainKeys("absent", "nothing");
		assertThat(details).isEqualTo(record(expectedDetails));
	}

	@Test
	void convertsCedarDecimalBoundariesExactlyAndRejectsTheNextValue() {
		assertThat(convert(new BigDecimal("-922337203685477.5808")))
				.isEqualTo(AttributeValue.fromDecimal("-922337203685477.5808"));
		assertThat(convert(new BigDecimal("922337203685477.5807")))
				.isEqualTo(AttributeValue.fromDecimal("922337203685477.5807"));
		assertThat(convert(new BigDecimal("1E+3"))).isEqualTo(AttributeValue.fromDecimal("1000.0"));
		assertThat(convert(new BigDecimal("0.00000"))).isEqualTo(AttributeValue.fromDecimal("0.0"));
		assertThat(convert(-0.0d)).isEqualTo(AttributeValue.fromDecimal("0.0"));
		assertThat(convert(0.1f)).isEqualTo(AttributeValue.fromDecimal("0.1"));

		assertThatThrownBy(() -> convert(new BigDecimal("922337203685477.5808")))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("outside the supported range");
		assertThatThrownBy(() -> convert(new BigDecimal("-922337203685477.5809")))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("outside the supported range");
		assertThatThrownBy(() -> convert(Map.of("prices", List.of(new BigDecimal("1.00001")))))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("attribute.prices[0]")
				.hasMessageContaining("without rounding");
		assertThatThrownBy(() -> convert(Double.NaN)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> convert(Double.POSITIVE_INFINITY)).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void convertsCedarLongAndDatetimeBoundariesAndRejectsValuesJustOutside() {
		BigInteger maxLong = BigInteger.valueOf(Long.MAX_VALUE);
		assertThat(convert(maxLong)).isEqualTo(AttributeValue.fromLongValue(Long.MAX_VALUE));
		assertThatThrownBy(() -> convert(List.of(maxLong.add(BigInteger.ONE))))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("attribute[0]");
		assertThatThrownBy(() -> convert(BigInteger.valueOf(Long.MIN_VALUE).subtract(BigInteger.ONE)))
				.isInstanceOf(IllegalArgumentException.class);

		Instant min = Instant.parse("0000-01-01T00:00:00Z");
		Instant max = Instant.parse("9999-12-31T23:59:59.999Z");
		assertThat(convert(min)).isEqualTo(AttributeValue.fromDatetime("0000-01-01T00:00:00.000Z"));
		assertThat(convert(max)).isEqualTo(AttributeValue.fromDatetime("9999-12-31T23:59:59.999Z"));
		assertThat(convert(LocalDate.of(0, 1, 1))).isEqualTo(AttributeValue.fromDatetime("0000-01-01"));
		assertThat(convert(LocalDate.of(9999, 12, 31))).isEqualTo(AttributeValue.fromDatetime("9999-12-31"));

		assertThatThrownBy(() -> convert(min.minusMillis(1))).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("outside the supported range 0000-01-01 to 9999-12-31");
		assertThatThrownBy(() -> convert(max.plusMillis(1))).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> convert(OffsetDateTime.of(0, 1, 1, 0, 30, 0, 0, ZoneOffset.ofHours(1))))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> convert(LocalDate.of(10000, 1, 1))).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> convert(LocalDate.of(-1, 12, 31))).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void rejectsACycleHiddenBehindRecordSetAndArrayLevels() {
		Map<String, Object> root = new LinkedHashMap<>();
		List<Object> list = new ArrayList<>();
		Object[] array = new Object[] { root };
		list.add(array);
		root.put("a", list);

		assertThatThrownBy(() -> convert(root)).isInstanceOf(IllegalArgumentException.class)
				.hasMessage("Cyclic Cedar value at attribute.a[0][0] refers back to attribute");
	}

	@Test
	void acceptsTheSameAcyclicStructureReusedAcrossEntitiesAndContext() {
		Map<String, Object> address = Map.of("city", "Zagreb", "zip", List.of(10000, 10010));
		Entity photo = new Entity(new EntityRef("Photo", "42"), Map.of("takenAt", address, "copies", List.of(address)),
				Set.of());
		AuthorizationRequest request = AuthorizationRequest.builder(alice, "ViewPhoto", photo.ref())
				.context(Map.of("viewerAddress", address)).entities(photo).build();

		IsAuthorizedRequest sdkRequest = factory.isAuthorized(target, request);

		AttributeValue expectedAddress = record(Map.of("city", AttributeValue.fromString("Zagreb"), "zip",
				set(AttributeValue.fromLongValue(10000L), AttributeValue.fromLongValue(10010L))));
		assertThat(sdkRequest.context().contextMap()).containsEntry("viewerAddress", expectedAddress);
		assertThat(entityItem(sdkRequest.entities().entityList(), "PhotoFlash::Photo", "42").attributes())
				.containsEntry("takenAt", expectedAddress).containsEntry("copies", set(expectedAddress));
	}

	@Test
	void treatsComplexDuplicateEntitiesAsEqualWhenTheirWireFormsMatch() {
		Entity first = new Entity(new EntityRef("Photo", "42"),
				Map.of("owner", new EntityRef("User", "bob"), "price", new BigDecimal("1.50"), "reviews",
						List.of(Map.of("by", new EntityRef("User", "carol"), "tags", List.of("a", "b")),
								Map.of("by", new EntityRef("User", "dave"), "tags", List.of()))),
				new LinkedHashSet<>(List.of(new EntityRef("Album", "a1"), new EntityRef("PhotoFlash::Album", "a2"))));
		Entity second = new Entity(new EntityRef("PhotoFlash::Photo", "42"),
				Map.of("owner", AttributeValue.fromEntityIdentifier(id("PhotoFlash::User", "bob")), "price", 1.5d,
						"reviews",
						new Object[] { Map.of("by", new EntityRef("PhotoFlash::User", "dave"), "tags", Set.of()),
								Map.of("by", new EntityRef("User", "carol"), "tags", new String[] { "b", "a" }) }),
				new LinkedHashSet<>(List.of(new EntityRef("Album", "a2"), new EntityRef("Album", "a1"))));
		AuthorizationRequest request = AuthorizationRequest.builder(alice, "ViewPhoto", first.ref())
				.entities(first, second).build();

		List<EntityItem> entities = factory.isAuthorized(target, request).entities().entityList();

		assertThat(entities).extracting(EntityItem::identifier).containsExactly(id("PhotoFlash::User", "alice"),
				id("PhotoFlash::Photo", "42"));
		assertThat(entityItem(entities, "PhotoFlash::Photo", "42").attributes()).containsEntry("price",
				AttributeValue.fromDecimal("1.5"));
	}

	@Test
	void rejectsDuplicateEntitiesThatDifferOnlyDeepInsideANestedRecord() {
		Entity first = new Entity(new EntityRef("Photo", "42"),
				Map.of("reviews", List.of(Map.of("by", new EntityRef("User", "carol"), "score", 5))), Set.of());
		Entity second = new Entity(new EntityRef("Photo", "42"),
				Map.of("reviews", List.of(Map.of("by", new EntityRef("User", "carol"), "score", 4))), Set.of());
		AuthorizationRequest request = AuthorizationRequest.builder(alice, "ViewPhoto", first.ref())
				.entities(first, second).build();

		assertThatThrownBy(() -> factory.isAuthorized(target, request)).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("PhotoFlash::Photo::\"42\" is defined more than once");
	}

	@Test
	void sendsComplexEntitiesPerChunkAcrossTheThirtyItemBoundary() {
		Entity album = new Entity(new EntityRef("Album", "holidays"),
				Map.of("visibility", Map.of("public", false, "sharedWith", List.of(new EntityRef("User", "bob"))),
						"createdAt", Instant.parse("2025-12-24T18:00:00Z")),
				Set.of());
		List<BatchAuthorizationRequest.Item> items = IntStream.range(0, 31).mapToObj(i -> {
			Entity photo = new Entity(new EntityRef("Photo", "p" + i),
					Map.of("size", Map.of("bytes", BigInteger.valueOf(1_000L * i), "ratio", new BigDecimal("1.5")),
							"album", album.ref()),
					Set.of(album.ref()));
			return BatchAuthorizationRequest.Item.builder("ViewPhoto", photo.ref())
					.context(Map.of("position", i, "window", Duration.ofSeconds(i))).entities(photo).build();
		}).toList();
		BatchAuthorizationRequest request = BatchAuthorizationRequest.builder(alice).items(items).sharedEntities(album)
				.build();

		List<BatchIsAuthorizedRequest> batches = factory.batchIsAuthorized(target, request);

		assertThat(batches).hasSize(2);
		assertThat(batches.get(0).requests()).hasSize(30);
		assertThat(batches.get(1).requests()).hasSize(1);
		assertThat(batches.get(0).entities().entityList())
				.hasSize(32).extracting(EntityItem::identifier).startsWith(id("PhotoFlash::User", "alice"),
						id("PhotoFlash::Album", "holidays"), id("PhotoFlash::Photo", "p0"))
				.doesNotContain(id("PhotoFlash::Photo", "p30"));
		assertThat(batches.get(1).entities().entityList()).extracting(EntityItem::identifier).containsExactly(
				id("PhotoFlash::User", "alice"), id("PhotoFlash::Album", "holidays"), id("PhotoFlash::Photo", "p30"));
		assertThat(batches.get(1).requests().get(0).context().contextMap())
				.containsEntry("position", AttributeValue.fromLongValue(30L))
				.containsEntry("window", AttributeValue.fromDuration("30000ms"));
		assertThat(entityItem(batches.get(1).entities().entityList(), "PhotoFlash::Photo", "p30").attributes())
				.containsEntry("size",
						record(Map.of("bytes", AttributeValue.fromLongValue(30_000L), "ratio",
								AttributeValue.fromDecimal("1.5"))))
				.containsEntry("album", entity("PhotoFlash::Album", "holidays"));
		assertThat(entityItem(batches.get(1).entities().entityList(), "PhotoFlash::Album", "holidays").attributes())
				.containsEntry("visibility",
						record(Map.of("public", AttributeValue.fromBooleanValue(false), "sharedWith",
								set(entity("PhotoFlash::User", "bob")))))
				.containsEntry("createdAt", AttributeValue.fromDatetime("2025-12-24T18:00:00.000Z"));
	}

	@Test
	void appliesCustomConversionAtEveryNestingLevelBeforeBuiltInConversion() {
		VerifiedPermissionsRequestFactory custom = new VerifiedPermissionsRequestFactory() {
			@Override
			protected AttributeValue customAttributeValue(PolicyStoreTarget target, Object value, String path) {
				if (value instanceof Money money) {
					return AttributeValue.fromRecord(Map.of("amount", AttributeValue.fromDecimal(money.amount()),
							"currency", AttributeValue.fromString(money.currency())));
				}
				if (value instanceof Duration duration) {
					return AttributeValue.fromDuration(duration.toHours() + "h");
				}
				return null;
			}
		};
		Map<String, Object> value = Map.of("orders",
				new Object[] { Map.of("total", new Money("9.99", "EUR"), "lines", List.of(new Money("4.5", "EUR"))) },
				"sla", Duration.ofHours(4));

		AttributeValue converted = custom.attributeValue(target, value, "context");

		AttributeValue total = record(
				Map.of("amount", AttributeValue.fromDecimal("9.99"), "currency", AttributeValue.fromString("EUR")));
		AttributeValue line = record(
				Map.of("amount", AttributeValue.fromDecimal("4.5"), "currency", AttributeValue.fromString("EUR")));
		assertThat(converted).isEqualTo(record(Map.of("orders", set(record(Map.of("total", total, "lines", set(line)))),
				"sla", AttributeValue.fromDuration("4h"))));
	}

	@Test
	void reportsThePathOfAnUnsupportedValueDeepInsideAStructure() {
		Map<String, Object> value = Map.of("history", List.of(Map.of("meta", new Object[] { "ok", new Object() })));

		assertThatThrownBy(() -> convert(value)).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("java.lang.Object at attribute.history[0].meta[1]");
	}

	enum Level {

		LOW, HIGH {
			@Override
			public String toString() {
				return "high";
			}
		}

	}

	record Money(String amount, String currency) {
	}

	private AttributeValue convert(Object value) {
		return factory.attributeValue(target, value, "attribute");
	}

	private static EntityItem entityItem(List<EntityItem> entities, String type, String id) {
		return entities.stream().filter(item -> item.identifier().equals(id(type, id))).findFirst().orElseThrow();
	}

	private static EntityIdentifier id(String type, String id) {
		return EntityIdentifier.builder().entityType(type).entityId(id).build();
	}

	private static AttributeValue entity(String type, String id) {
		return AttributeValue.fromEntityIdentifier(id(type, id));
	}

	private static AttributeValue record(Map<String, AttributeValue> values) {
		return AttributeValue.fromRecord(values);
	}

	private static AttributeValue set(AttributeValue... values) {
		return AttributeValue.fromSet(List.of(values));
	}
}
