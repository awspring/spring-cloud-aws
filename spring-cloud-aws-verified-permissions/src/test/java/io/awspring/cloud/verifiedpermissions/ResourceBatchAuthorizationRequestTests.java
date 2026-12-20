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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ResourceBatchAuthorizationRequestTests {

	private static final PrincipalSource.EntityPrincipal ALICE = PrincipalSource.entity(EntityRef.of("User", "alice"));

	private static final PrincipalSource.EntityPrincipal BOB = PrincipalSource.entity(EntityRef.of("User", "bob"));

	private static final EntityRef PHOTO = EntityRef.of("Photo", "42");

	@Test
	void itemBuilderUsesEmptyOptionalValuesByDefault() {
		ResourceBatchAuthorizationRequest.Item item = ResourceBatchAuthorizationRequest.Item.builder(ALICE, "EditPhoto")
				.build();

		assertThat(item).isEqualTo(ResourceBatchAuthorizationRequest.Item.of(ALICE, "EditPhoto"));
		assertThat(item.context()).isEmpty();
		assertThat(item.entities()).isEmpty();
		assertThat(item.actionType()).isNull();
	}

	@Test
	void itemBuilderSetsOptionalValues() {
		Entity team = Entity.of(EntityRef.of("Team", "t1"));

		ResourceBatchAuthorizationRequest.Item item = ResourceBatchAuthorizationRequest.Item.builder(ALICE, "EditPhoto")
				.context(Map.of("mfa", true)).entities(team).actionType("PhotoFlash::Action").build();

		assertThat(item.principal()).isEqualTo(ALICE);
		assertThat(item.context()).containsEntry("mfa", true);
		assertThat(item.entities()).containsExactly(team);
		assertThat(item.actionType()).isEqualTo("PhotoFlash::Action");
	}

	@Test
	void batchBuilderAddsItemsInOrderAndSharedEntities() {
		Entity photo = Entity.of(PHOTO);

		ResourceBatchAuthorizationRequest request = ResourceBatchAuthorizationRequest.builder(PHOTO)
				.addItem(ALICE, "EditPhoto").addItem(ResourceBatchAuthorizationRequest.Item.of(BOB, "EditPhoto"))
				.addSharedEntity(photo).build();

		assertThat(request.resource()).isEqualTo(PHOTO);
		assertThat(request.items()).extracting(ResourceBatchAuthorizationRequest.Item::principal).containsExactly(ALICE,
				BOB);
		assertThat(request.sharedEntities()).containsExactly(photo);
	}

	@Test
	void copiesItemsAndNestedContextSoLaterChangesDoNotChangeTheRequest() {
		List<ResourceBatchAuthorizationRequest.Item> items = new ArrayList<>();
		items.add(ResourceBatchAuthorizationRequest.Item.of(ALICE, "EditPhoto"));
		Map<String, Object> nested = new HashMap<>(Map.of("level", 1));
		ResourceBatchAuthorizationRequest.Item withContext = new ResourceBatchAuthorizationRequest.Item(BOB,
				"EditPhoto", Map.of("device", nested));

		ResourceBatchAuthorizationRequest request = new ResourceBatchAuthorizationRequest(PHOTO, items, List.of());
		items.add(withContext);
		nested.put("level", 2);

		assertThat(request.items()).hasSize(1);
		assertThat(withContext.context()).isEqualTo(Map.of("device", Map.of("level", 1)));
	}

	@Test
	void rejectsMissingValues() {
		assertThatIllegalArgumentException().isThrownBy(() -> ResourceBatchAuthorizationRequest.builder(null).build())
				.withMessage("resource must not be null");
		assertThatIllegalArgumentException()
				.isThrownBy(() -> ResourceBatchAuthorizationRequest.Item.of(null, "EditPhoto"))
				.withMessage("principal must not be null");
		List<ResourceBatchAuthorizationRequest.Item> withNull = new ArrayList<>();
		withNull.add(null);
		assertThatIllegalArgumentException()
				.isThrownBy(() -> new ResourceBatchAuthorizationRequest(PHOTO, withNull, List.of()))
				.withMessage("items must not contain null elements");
	}
}
