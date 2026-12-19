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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Finding: {@link AuthorizationRequest}, {@link BatchAuthorizationRequest} and {@link Entity} copy only their top-level
 * maps and lists, so nested values stay shared with the caller, and arrays make {@code equals} compare by identity.
 */
class NestedValueCopyTests {

	private static final PrincipalSource ALICE = PrincipalSource.entity(EntityRef.of("User", "alice"));

	private static final EntityRef PHOTO = EntityRef.of("Photo", "1");

	@Test
	void changingNestedContextAfterBuildDoesNotChangeTheRequest() {
		List<String> tags = new ArrayList<>(List.of("cats"));
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("tags", tags);

		AuthorizationRequest request = AuthorizationRequest.builder(ALICE, "ViewPhoto", PHOTO)
				.context(Map.of("meta", meta)).build();
		tags.add("dogs");
		meta.put("trusted", true);

		assertThat(request.context()).isEqualTo(Map.of("meta", Map.of("tags", List.of("cats"))));
	}

	@Test
	void changingNestedContextAfterBuildDoesNotChangeABatchItem() {
		List<String> scopes = new ArrayList<>(List.of("read"));

		BatchAuthorizationRequest.Item item = BatchAuthorizationRequest.Item.builder("ViewPhoto", PHOTO)
				.context(Map.of("token", Map.of("scopes", scopes))).build();
		scopes.add("admin");

		assertThat(item.context()).isEqualTo(Map.of("token", Map.of("scopes", List.of("read"))));
	}

	@Test
	void changingNestedAttributesAfterCreationDoesNotChangeTheEntity() {
		List<String> owners = new ArrayList<>(List.of("alice"));

		Entity entity = Entity.of(PHOTO, Map.of("sharing", Map.of("owners", owners)));
		owners.add("mallory");

		assertThat(entity.attributes()).isEqualTo(Map.of("sharing", Map.of("owners", List.of("alice"))));
	}

	@Test
	void changingAnArrayAttributeAfterCreationDoesNotChangeTheEntity() {
		String[] tags = { "cats" };

		Entity entity = Entity.of(PHOTO, Map.of("tags", tags));
		tags[0] = "admin";

		assertThat(entity).isEqualTo(Entity.of(PHOTO, Map.of("tags", new String[] { "cats" })));
	}

	@Test
	void entitiesWithEqualArrayAttributesAreEqual() {
		Entity first = new Entity(PHOTO, Map.of("tags", new String[] { "a", "b" }), Set.of());
		Entity second = new Entity(PHOTO, Map.of("tags", new String[] { "a", "b" }), Set.of());

		assertThat(first).isEqualTo(second);
		assertThat(first).hasSameHashCodeAs(second);
	}
}
