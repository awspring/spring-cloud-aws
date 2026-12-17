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
package io.awspring.cloud.verifiedpermissions.mapping;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.awspring.cloud.verifiedpermissions.Entity;
import io.awspring.cloud.verifiedpermissions.EntityRef;
import io.awspring.cloud.verifiedpermissions.PolicyStoreTarget;
import io.awspring.cloud.verifiedpermissions.security.AuthorizationCall;
import io.awspring.cloud.verifiedpermissions.security.TokenModeOverride;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.verifiedpermissions.model.AttributeValue;
import software.amazon.awssdk.services.verifiedpermissions.model.EntityIdentifier;

class DefaultEntityGraphResolverTests {

	private final PolicyStoreTarget target = new PolicyStoreTarget("store", "PhotoFlash");
	private final AuthorizationCall call = new AuthorizationCall(null, "ViewPhoto", EntityRef.of("Photo", "1"), null,
			null, TokenModeOverride.DEFAULT);

	@Test
	void rejectsGraphEntriesWhoseKeysDoNotMatchEntityReferences() {
		EntityRef alice = EntityRef.of("User", "alice");
		Entity admin = Entity.of(EntityRef.of("User", "admin"));

		assertThatThrownBy(() -> new EntityGraph(Map.of(alice, admin), Set.of()))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("does not match entity reference");
	}

	@Test
	void loadsRelatedEntitiesByDepth() {
		EntityLoader loader = new EntityLoader() {
			@Override
			public boolean supports(EntityRef ref) {
				return ref.type().equals("Album");
			}

			@Override
			public Map<EntityRef, Entity> loadAll(Set<EntityRef> refs, EntityLoadContext context) {
				EntityRef album = refs.iterator().next();
				return Map.of(album, new Entity(album, Map.of("owner", EntityRef.of("User", "alice")), Set.of()));
			}
		};
		Entity photo = new Entity(EntityRef.of("Photo", "1"), Map.of(), Set.of(EntityRef.of("Album", "a1")));

		EntityGraph graph = new DefaultEntityGraphResolver(List.of(loader), 2).resolve(List.of(photo),
				new EntityLoadContext(target, call));

		assertThat(graph.entities()).containsKeys(photo.ref(), EntityRef.of("Album", "a1"));
		assertThat(graph.unresolvedReferences()).contains(EntityRef.of("User", "alice"));
	}

	@Test
	void rejectsConflictingDefinitionsOfTheSameEntity() {
		EntityRef photoRef = EntityRef.of("Photo", "1");
		Entity first = new Entity(photoRef, Map.of("owner", "alice"), Set.of());
		Entity second = new Entity(photoRef, Map.of("owner", "bob"), Set.of());
		DefaultEntityGraphResolver resolver = new DefaultEntityGraphResolver(List.of(), 0);

		assertThatThrownBy(() -> resolver.resolve(List.of(first, second), new EntityLoadContext(target, call)))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("Conflicting definitions for entity Photo::\"1\": attribute owner has different values");
	}

	@Test
	void treatsNamespacedAndPlainReferencesAsTheSameEntity() {
		List<EntityRef> requested = new ArrayList<>();
		EntityLoader loader = new EntityLoader() {
			@Override
			public boolean supports(EntityRef ref) {
				return true;
			}

			@Override
			public Map<EntityRef, Entity> loadAll(Set<EntityRef> refs, EntityLoadContext context) {
				requested.addAll(refs);
				EntityRef album = EntityRef.of("Album", "a1");
				return refs.contains(album)
						? Map.of(album,
								new Entity(album, Map.of("cover", EntityRef.of("PhotoFlash::Photo", "1")), Set.of()))
						: Map.of();
			}
		};
		Entity photo = new Entity(EntityRef.of("Photo", "1"), Map.of(), Set.of(EntityRef.of("Album", "a1")));

		EntityGraph graph = new DefaultEntityGraphResolver(List.of(loader), 3).resolve(List.of(photo),
				new EntityLoadContext(target, call));

		assertThat(requested).containsExactly(EntityRef.of("Album", "a1"));
		assertThat(graph.entities()).containsOnlyKeys(photo.ref(), EntityRef.of("Album", "a1"));
		assertThat(graph.unresolvedReferences()).isEmpty();
	}

	@Test
	void plainAndConfiguredQualifiedReferencesUseSameCanonicalLoaderOnce() {
		List<Set<EntityRef>> plainRequests = new ArrayList<>();
		List<Set<EntityRef>> qualifiedRequests = new ArrayList<>();
		EntityLoader plainLoader = recordingLoader("Album", plainRequests);
		EntityLoader qualifiedLoader = recordingLoader("PhotoFlash::Album", qualifiedRequests);
		EntityRef plain = EntityRef.of("Album", "a1");
		EntityRef qualified = EntityRef.of("PhotoFlash::Album", "a1");
		Entity photo = Entity.of(EntityRef.of("Photo", "1"), Map.of("plain", plain, "qualified", qualified));

		EntityGraph graph = new DefaultEntityGraphResolver(List.of(plainLoader, qualifiedLoader), 1)
				.resolve(List.of(photo), new EntityLoadContext(target, call));

		assertThat(plainRequests).containsExactly(Set.of(plain));
		assertThat(qualifiedRequests).isEmpty();
		assertThat(graph.entities()).containsOnlyKeys(photo.ref(), plain);
		assertThat(graph.unresolvedReferences()).isEmpty();
	}

	@Test
	void relatedReferencesInOtherNamespacesRemainQualified() {
		List<Set<EntityRef>> requests = new ArrayList<>();
		EntityRef album = EntityRef.of("Archive::Album", "a1");
		Entity photo = Entity.of(EntityRef.of("Photo", "1"), Map.of("album", album));

		EntityGraph graph = new DefaultEntityGraphResolver(List.of(recordingLoader("Archive::Album", requests)), 1)
				.resolve(List.of(photo), new EntityLoadContext(target, call));

		assertThat(requests).containsExactly(Set.of(album));
		assertThat(graph.entities()).containsOnlyKeys(photo.ref(), album);
	}

	@Test
	void mergesValuesThatAreEquivalentAfterCedarNormalization() {
		EntityRef photo = EntityRef.of("Photo", "1");
		Entity first = Entity.of(photo,
				Map.of("owner", EntityRef.of("User", "alice"), "count", 1, "tags", List.of("a", "b")));
		Entity second = Entity.of(EntityRef.of("PhotoFlash::Photo", "1"),
				Map.of("owner", EntityRef.of("PhotoFlash::User", "alice"), "count", 1L, "tags", List.of("b", "a")));

		EntityGraph graph = new DefaultEntityGraphResolver(List.of(), 0).resolve(List.of(first, second),
				new EntityLoadContext(target, call));

		assertThat(graph.entities()).containsOnlyKeys(photo);
	}

	@Test
	void mergesSdkAndJavaValuesWithTheSameCedarRepresentation() {
		EntityRef photo = EntityRef.of("Photo", "1");
		Entity first = Entity.of(photo, Map.of("label", "summer", "owner", EntityRef.of("User", "alice"), "count", 1));
		Entity second = Entity.of(EntityRef.of("PhotoFlash::Photo", "1"),
				Map.of("label", AttributeValue.fromString("summer"), "owner",
						AttributeValue.fromEntityIdentifier(
								EntityIdentifier.builder().entityType("PhotoFlash::User").entityId("alice").build()),
						"count", AttributeValue.fromLongValue(1L)));

		EntityGraph graph = new DefaultEntityGraphResolver(List.of(), 0).resolve(List.of(first, second),
				new EntityLoadContext(target, call));

		assertThat(graph.entities()).containsOnlyKeys(photo);
	}

	@Test
	void keepsExplicitSdkEntityNamespacesWhenComparingGraphValues() {
		EntityRef photo = EntityRef.of("Photo", "1");
		Entity first = Entity.of(photo, Map.of("owner", EntityRef.of("User", "alice")));
		Entity second = Entity.of(EntityRef.of("PhotoFlash::Photo", "1"), Map.of("owner", AttributeValue
				.fromEntityIdentifier(EntityIdentifier.builder().entityType("User").entityId("alice").build())));

		assertThatThrownBy(() -> new DefaultEntityGraphResolver(List.of(), 0).resolve(List.of(first, second),
				new EntityLoadContext(target, call))).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("Conflicting definitions");
	}

	@Test
	void rejectsDirectCyclicAttributeContainers() {
		List<Object> cycle = new ArrayList<>();
		cycle.add(cycle);
		Entity photo = Entity.of(EntityRef.of("Photo", "1"), Map.of("cycle", cycle));

		assertThatThrownBy(() -> new DefaultEntityGraphResolver(List.of(), 1).resolve(List.of(photo),
				new EntityLoadContext(target, call))).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("Cyclic Cedar value").hasMessageContaining("entity Photo::\"1\".cycle[0]");
	}

	@Test
	void rejectsIndirectCyclicAttributeContainers() {
		Map<String, Object> record = new LinkedHashMap<>();
		List<Object> values = new ArrayList<>();
		record.put("values", values);
		values.add(record);
		Entity photo = Entity.of(EntityRef.of("Photo", "1"), Map.of("cycle", record));

		assertThatThrownBy(() -> new DefaultEntityGraphResolver(List.of(), 1).resolve(List.of(photo),
				new EntityLoadContext(target, call))).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("Cyclic Cedar value").hasMessageContaining("cycle.values[0]");
	}

	@Test
	void callDepthOverridesTheDefaultDepth() {
		EntityLoader chain = new EntityLoader() {
			@Override
			public boolean supports(EntityRef ref) {
				return true;
			}

			@Override
			public Map<EntityRef, Entity> loadAll(Set<EntityRef> refs, EntityLoadContext context) {
				Map<EntityRef, Entity> result = new LinkedHashMap<>();
				for (EntityRef ref : refs) {
					Set<EntityRef> parents = switch (ref.type()) {
					case "Album" -> Set.of(EntityRef.of("Account", "acc1"));
					case "Account" -> Set.of(EntityRef.of("Org", "banned"));
					default -> Set.of();
					};
					result.put(ref, new Entity(ref, Map.of(), parents));
				}
				return result;
			}
		};
		Entity photo = new Entity(EntityRef.of("Photo", "1"), Map.of(), Set.of(EntityRef.of("Album", "a1")));
		DefaultEntityGraphResolver resolver = new DefaultEntityGraphResolver(List.of(chain), 1);

		EntityGraph byDefault = resolver.resolve(List.of(photo), new EntityLoadContext(target, call));
		EntityGraph deeper = resolver.resolve(List.of(photo), new EntityLoadContext(target, callWithDepth(3)));
		EntityGraph rootOnly = resolver.resolve(List.of(photo), new EntityLoadContext(target, callWithDepth(0)));

		assertThat(byDefault.entities()).containsOnlyKeys(photo.ref(), EntityRef.of("Album", "a1"));
		assertThat(deeper.entities()).containsOnlyKeys(photo.ref(), EntityRef.of("Album", "a1"),
				EntityRef.of("Account", "acc1"), EntityRef.of("Org", "banned"));
		assertThat(rootOnly.entities()).containsOnlyKeys(photo.ref());
		assertThat(rootOnly.unresolvedReferences()).containsExactly(EntityRef.of("Album", "a1"));
	}

	@Test
	void callRejectsDepthBelowTheDefaultMarker() {
		assertThatThrownBy(() -> callWithDepth(-2)).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("maxDepth");
	}

	@Test
	void preservesEntityAndUnresolvedReferenceEncounterOrder() {
		Entity first = new Entity(EntityRef.of("Photo", "2"), Map.of(),
				new LinkedHashSet<>(List.of(EntityRef.of("Album", "b"), EntityRef.of("Album", "a"))));
		Entity second = Entity.of(EntityRef.of("Photo", "1"));

		EntityGraph graph = new DefaultEntityGraphResolver(List.of(), 0).resolve(List.of(first, second),
				new EntityLoadContext(target, call));

		assertThat(graph.entities().keySet()).containsExactly(first.ref(), second.ref());
		assertThat(graph.unresolvedReferences()).containsExactly(EntityRef.of("Album", "b"),
				EntityRef.of("Album", "a"));
	}

	@Test
	void sdkAttributeValuesAreOpaqueToGraphDiscovery() {
		List<Set<EntityRef>> requests = new ArrayList<>();
		AttributeValue owner = AttributeValue.fromEntityIdentifier(
				EntityIdentifier.builder().entityType("PhotoFlash::User").entityId("alice").build());
		Entity photo = Entity.of(EntityRef.of("Photo", "1"), Map.of("owner", owner));

		EntityGraph graph = new DefaultEntityGraphResolver(List.of(recordingLoader("User", requests)), 1)
				.resolve(List.of(photo), new EntityLoadContext(target, call));

		assertThat(requests).isEmpty();
		assertThat(graph.entities()).containsOnlyKeys(photo.ref());
		assertThat(graph.unresolvedReferences()).isEmpty();
	}

	@Test
	void firstSupportingLoaderOwnsMissingReferencesWithoutFallback() {
		List<Set<EntityRef>> firstRequests = new ArrayList<>();
		List<Set<EntityRef>> secondRequests = new ArrayList<>();
		EntityLoader first = new EntityLoader() {
			@Override
			public boolean supports(EntityRef ref) {
				return true;
			}

			@Override
			public Map<EntityRef, Entity> loadAll(Set<EntityRef> refs, EntityLoadContext context) {
				firstRequests.add(refs);
				return Map.of();
			}
		};
		Entity photo = new Entity(EntityRef.of("Photo", "1"), Map.of(), Set.of(EntityRef.of("Album", "a1")));

		EntityGraph graph = new DefaultEntityGraphResolver(List.of(first, recordingLoader("Album", secondRequests)), 1)
				.resolve(List.of(photo), new EntityLoadContext(target, call));

		assertThat(firstRequests).containsExactly(Set.of(EntityRef.of("Album", "a1")));
		assertThat(secondRequests).isEmpty();
		assertThat(graph.unresolvedReferences()).containsExactly(EntityRef.of("Album", "a1"));
	}

	@Test
	void entityReferenceCyclesLoadEachEntityOnce() {
		List<Set<EntityRef>> requests = new ArrayList<>();
		EntityLoader loader = new EntityLoader() {
			@Override
			public boolean supports(EntityRef ref) {
				return true;
			}

			@Override
			public Map<EntityRef, Entity> loadAll(Set<EntityRef> refs, EntityLoadContext context) {
				requests.add(refs);
				Map<EntityRef, Entity> result = new LinkedHashMap<>();
				for (EntityRef ref : refs) {
					EntityRef parent = ref.type().equals("Album") ? EntityRef.of("Account", "a1")
							: EntityRef.of("Album", "a1");
					result.put(ref, new Entity(ref, Map.of(), Set.of(parent)));
				}
				return result;
			}
		};
		Entity photo = new Entity(EntityRef.of("Photo", "1"), Map.of(), Set.of(EntityRef.of("Album", "a1")));

		EntityGraph graph = new DefaultEntityGraphResolver(List.of(loader), 5).resolve(List.of(photo),
				new EntityLoadContext(target, call));

		assertThat(requests).containsExactly(Set.of(EntityRef.of("Album", "a1")),
				Set.of(EntityRef.of("Account", "a1")));
		assertThat(graph.entities()).containsOnlyKeys(photo.ref(), EntityRef.of("Album", "a1"),
				EntityRef.of("Account", "a1"));
		assertThat(graph.unresolvedReferences()).isEmpty();
	}

	private static EntityLoader recordingLoader(String type, List<Set<EntityRef>> requests) {
		return new EntityLoader() {
			@Override
			public boolean supports(EntityRef ref) {
				return ref.type().equals(type);
			}

			@Override
			public Map<EntityRef, Entity> loadAll(Set<EntityRef> refs, EntityLoadContext context) {
				requests.add(refs);
				Map<EntityRef, Entity> result = new LinkedHashMap<>();
				refs.forEach(ref -> result.put(ref, Entity.of(ref)));
				return result;
			}
		};
	}

	private static AuthorizationCall callWithDepth(int maxDepth) {
		return new AuthorizationCall(null, "ViewPhoto", EntityRef.of("Photo", "1"), null, null,
				TokenModeOverride.DEFAULT, null, maxDepth);
	}
}
