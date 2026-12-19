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
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AuthorizationRequestTests {

	private static final PrincipalSource ALICE = PrincipalSource.entity(EntityRef.of("User", "alice"));

	@Test
	void builderUsesEmptyOptionalValuesByDefault() {
		AuthorizationRequest request = AuthorizationRequest.builder(ALICE, "ViewPhoto", EntityRef.of("Photo", "42"))
				.build();

		assertThat(request).isEqualTo(AuthorizationRequest.of(ALICE, "ViewPhoto", EntityRef.of("Photo", "42")));
		assertThat(request.context()).isEmpty();
		assertThat(request.entities()).isEmpty();
		assertThat(request.actionType()).isNull();
	}

	@Test
	void builderSetsOptionalValues() {
		Entity photo = new Entity(EntityRef.of("Photo", "42"), Map.of("owner", EntityRef.of("User", "alice")),
				Set.of());

		AuthorizationRequest request = AuthorizationRequest.builder(ALICE, "ViewPhoto", EntityRef.of("Photo", "42"))
				.context(Map.of("mfa", true)).entities(photo).actionType("PhotoFlash::CustomAction").build();

		assertThat(request.context()).containsEntry("mfa", true);
		assertThat(request.entities()).containsExactly(photo);
		assertThat(request.actionType()).isEqualTo("PhotoFlash::CustomAction");
	}

	@Test
	void builderCopiesCollections() {
		Map<String, Object> context = new LinkedHashMap<>();
		context.put("mfa", true);
		List<Entity> entities = new ArrayList<>();
		entities.add(Entity.of(EntityRef.of("Photo", "42")));

		AuthorizationRequest request = AuthorizationRequest.builder(ALICE, "ViewPhoto", EntityRef.of("Photo", "42"))
				.context(context).entities(entities).build();
		context.put("mfa", false);
		entities.clear();

		assertThat(request.context()).containsEntry("mfa", true);
		assertThat(request.entities()).hasSize(1);
	}

	@Test
	void builderPassesBlankActionThrough() {
		AuthorizationRequest request = AuthorizationRequest.builder(ALICE, " ", EntityRef.of("Photo", "42")).build();

		assertThat(request.action()).isEqualTo(" ");
	}

	@Test
	void builderRejectsMissingRequiredValues() {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> AuthorizationRequest.builder(null, "ViewPhoto", EntityRef.of("Photo", "42")).build())
				.withMessageContaining("principal");
		assertThatIllegalArgumentException()
				.isThrownBy(() -> AuthorizationRequest.builder(ALICE, null, EntityRef.of("Photo", "42")).build())
				.withMessageContaining("action");
		assertThatIllegalArgumentException()
				.isThrownBy(() -> AuthorizationRequest.builder(ALICE, "ViewPhoto", null).build())
				.withMessageContaining("resource");
	}
}
