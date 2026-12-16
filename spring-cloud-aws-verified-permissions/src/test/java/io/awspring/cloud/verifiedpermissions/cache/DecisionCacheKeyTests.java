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
package io.awspring.cloud.verifiedpermissions.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import io.awspring.cloud.verifiedpermissions.AuthorizationRequest;
import io.awspring.cloud.verifiedpermissions.Entity;
import io.awspring.cloud.verifiedpermissions.EntityRef;
import io.awspring.cloud.verifiedpermissions.PolicyStoreTarget;
import io.awspring.cloud.verifiedpermissions.PrincipalSource;
import io.awspring.cloud.verifiedpermissions.VerifiedPermissionsRequestFactory;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.verifiedpermissions.model.AttributeValue;

class DecisionCacheKeyTests {

	private static final VerifiedPermissionsRequestFactory FACTORY = new VerifiedPermissionsRequestFactory();

	private static final PolicyStoreTarget TARGET = new PolicyStoreTarget("store", null);

	private static final PrincipalSource PRINCIPAL = PrincipalSource.entity(EntityRef.of("User", "alice"));

	private static final EntityRef PHOTO = EntityRef.of("Photo", "1");

	@Test
	void equalRequestsProduceEqualKeys() {
		assertThat(key(Map.of("mfa", true))).isEqualTo(key(Map.of("mfa", true)))
				.hasSameHashCodeAs(key(Map.of("mfa", true)));
	}

	@Test
	void equalValuesProduceEqualKeysRegardlessOfOrder() {
		Map<String, Object> first = new LinkedHashMap<>();
		first.put("a", 1);
		first.put("b", List.of("x", "y"));
		Map<String, Object> second = new LinkedHashMap<>();
		second.put("b", List.of("y", "x"));
		second.put("a", 1L);

		assertThat(key(first)).isEqualTo(key(second));
		assertThat(key(Map.of("mfa", true))).isEqualTo(key(Map.of("mfa", AttributeValue.fromBooleanValue(true))));
	}

	@Test
	void entityOrderDoesNotChangeTheKey() {
		Entity album = Entity.of(EntityRef.of("Album", "a1"));
		Entity account = Entity.of(EntityRef.of("Account", "acc1"));

		assertThat(key(PRINCIPAL, Map.of(), List.of(album, account)))
				.isEqualTo(key(PRINCIPAL, Map.of(), List.of(account, album)));
	}

	@Test
	void sdkAttributeValuesWithRedactedToStringStillProduceDistinctKeys() {
		assertThat(key(Map.of("mfa", AttributeValue.fromBooleanValue(true))))
				.isNotEqualTo(key(Map.of("mfa", AttributeValue.fromBooleanValue(false))));
		assertThat(key(Map.of("level", AttributeValue.fromLongValue(1L))))
				.isNotEqualTo(key(Map.of("level", AttributeValue.fromLongValue(2L))));
		assertThat(key(Map.of("name", AttributeValue.fromString("a"))))
				.isNotEqualTo(key(Map.of("name", AttributeValue.fromString("b"))));
	}

	@Test
	void stringValuesCannotForgeExtraContextEntries() {
		Map<String, Object> forged = Map.of("a", "x,java.lang.String:b:java.lang.String:y");
		Map<String, Object> genuine = new LinkedHashMap<>();
		genuine.put("a", "x");
		genuine.put("b", "y");

		assertThat(key(forged)).isNotEqualTo(key(genuine));
	}

	@Test
	void stringValuesCannotForgeExtraEntityAttributes() {
		Entity forged = new Entity(PHOTO, Map.of("title", "t\u0000owner"), Set.of());
		Entity genuine = new Entity(PHOTO, Map.of("title", "t", "owner", ""), Set.of());

		assertThat(key(PRINCIPAL, Map.of(), List.of(forged))).isNotEqualTo(key(PRINCIPAL, Map.of(), List.of(genuine)));
	}

	@Test
	void distinguishesTypesThatShareAToString() {
		assertThat(key(Map.of("v", "1"))).isNotEqualTo(key(Map.of("v", 1L)));
		assertThat(key(Map.of("v", "true"))).isNotEqualTo(key(Map.of("v", true)));
		assertThat(key(Map.of("v", List.of("a,b")))).isNotEqualTo(key(Map.of("v", List.of("a", "b"))));
	}

	@Test
	void entityAttributesAndParentsArePartOfTheKey() {
		Entity aliceAlbum = new Entity(EntityRef.of("Album", "a1"), Map.of("owner", "alice"), Set.of());
		Entity bobAlbum = new Entity(EntityRef.of("Album", "a1"), Map.of("owner", "bob"), Set.of());
		Entity bannedAlbum = new Entity(EntityRef.of("Album", "a1"), Map.of("owner", "alice"),
				Set.of(EntityRef.of("Org", "banned")));

		assertThat(key(PRINCIPAL, Map.of(), List.of(aliceAlbum)))
				.isNotEqualTo(key(PRINCIPAL, Map.of(), List.of(bobAlbum)))
				.isNotEqualTo(key(PRINCIPAL, Map.of(), List.of(bannedAlbum)));
	}

	@Test
	void tokensArePartOfTheKeyButNotOfItsText() {
		DecisionCacheKey identity = key(PrincipalSource.identityToken("header.alice.sig"), Map.of(), List.of());
		DecisionCacheKey otherIdentity = key(PrincipalSource.identityToken("header.bob.sig"), Map.of(), List.of());
		DecisionCacheKey access = key(PrincipalSource.accessToken("header.alice.sig"), Map.of(), List.of());

		assertThat(identity).isNotEqualTo(otherIdentity).isNotEqualTo(access)
				.isNotEqualTo(key(PRINCIPAL, Map.of(), List.of()));
		assertThat(identity.toString()).doesNotContain("header.alice.sig");
	}

	@Test
	void emptySetAndEmptyRecordProduceDistinctKeys() {
		assertThat(key(Map.of("tags", List.of()))).isNotEqualTo(key(Map.of("tags", Map.of())));
		assertThat(key(Map.of("tags", AttributeValue.fromSet(List.of()))))
				.isNotEqualTo(key(Map.of("tags", AttributeValue.fromRecord(Map.of()))));
		Entity withSet = new Entity(PHOTO, Map.of("tags", List.of()), Set.of());
		Entity withRecord = new Entity(PHOTO, Map.of("tags", Map.of()), Set.of());
		assertThat(key(PRINCIPAL, Map.of(), List.of(withSet)))
				.isNotEqualTo(key(PRINCIPAL, Map.of(), List.of(withRecord)));
	}

	@Test
	void loneSurrogateDoesNotCollideWithQuestionMark() {
		assertThat(DecisionCacheKey.of(TARGET, AuthorizationRequest.of(PRINCIPAL, "View", EntityRef.of("Photo", "?")),
				FACTORY))
				.isNotEqualTo(DecisionCacheKey.of(TARGET,
						AuthorizationRequest.of(PRINCIPAL, "View", EntityRef.of("Photo", "\uD800")), FACTORY));
		assertThat(key(Map.of("v", "?"))).isNotEqualTo(key(Map.of("v", "\uDC00")));
	}

	@Test
	void partitionStoreAndNamespaceArePartOfTheKey() {
		AuthorizationRequest request = AuthorizationRequest.of(PRINCIPAL, "View", PHOTO);
		DecisionCacheKey base = DecisionCacheKey.of(TARGET, request, FACTORY);

		assertThat(DecisionCacheKey.of(new PolicyStoreTarget("store", null, Set.of(), "other"), request, FACTORY))
				.isNotEqualTo(base);
		assertThat(DecisionCacheKey.of(new PolicyStoreTarget("other", null, Set.of(), "store"), request, FACTORY))
				.isNotEqualTo(base);
		assertThat(DecisionCacheKey.of(new PolicyStoreTarget("store", "App"), request, FACTORY)).isNotEqualTo(base);
	}

	@Test
	void actionAndResourceArePartOfTheKey() {
		DecisionCacheKey view = DecisionCacheKey.of(TARGET, AuthorizationRequest.of(PRINCIPAL, "View", PHOTO), FACTORY);

		assertThat(DecisionCacheKey.of(TARGET, AuthorizationRequest.of(PRINCIPAL, "Edit", PHOTO), FACTORY))
				.isNotEqualTo(view);
		assertThat(DecisionCacheKey.of(TARGET, AuthorizationRequest.of(PRINCIPAL, "View", EntityRef.of("Photo", "2")),
				FACTORY)).isNotEqualTo(view);
		assertThat(view.cachePartition()).isEqualTo("store");
		assertThat(view.policyStoreId()).isEqualTo("store");
		assertThat(view.action()).isEqualTo("View");
		assertThat(view.resource()).isEqualTo(PHOTO);
	}

	@Test
	void conflictingEntityDefinitionsAreRejected() {
		Entity alicePhoto = new Entity(PHOTO, Map.of("owner", "alice"), Set.of());
		Entity bobPhoto = new Entity(PHOTO, Map.of("owner", "bob"), Set.of());

		assertThatIllegalArgumentException().isThrownBy(() -> key(PRINCIPAL, Map.of(), List.of(alicePhoto, bobPhoto)))
				.withMessageContaining("Conflicting definitions");
	}

	@Test
	void conflictingPrincipalEntityDefinitionsAreRejected() {
		Entity principal = Entity.of(EntityRef.of("User", "alice"));
		Entity adminRole = new Entity(EntityRef.of("Role", "r1"), Map.of("level", "admin"), Set.of());
		Entity userRole = new Entity(EntityRef.of("Role", "r1"), Map.of("level", "user"), Set.of());
		PrincipalSource conflicting = new PrincipalSource.EntityPrincipal(principal, List.of(adminRole, userRole));

		assertThatIllegalArgumentException().isThrownBy(() -> key(conflicting, Map.of(), List.of()))
				.withMessageContaining("Conflicting definitions");
	}

	@Test
	void rejectsValuesThatCannotBeSentToVerifiedPermissions() {
		record Opaque(String secret) {
		}
		assertThatIllegalArgumentException().isThrownBy(() -> key(Map.of("v", new Opaque("s"))))
				.withMessageContaining("Opaque");
	}

	private static DecisionCacheKey key(Map<String, ?> context) {
		return key(PRINCIPAL, context, List.of());
	}

	private static DecisionCacheKey key(PrincipalSource principal, Map<String, ?> context, List<Entity> entities) {
		return DecisionCacheKey.of(TARGET,
				AuthorizationRequest.builder(principal, "View", PHOTO).context(context).entities(entities).build(),
				FACTORY);
	}
}
