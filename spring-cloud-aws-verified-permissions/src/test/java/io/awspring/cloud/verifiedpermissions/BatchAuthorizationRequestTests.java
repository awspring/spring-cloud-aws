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

import java.util.Map;
import org.junit.jupiter.api.Test;

class BatchAuthorizationRequestTests {

	private static final PrincipalSource ALICE = PrincipalSource.entity(EntityRef.of("User", "alice"));

	@Test
	void itemBuilderUsesEmptyOptionalValuesByDefault() {
		BatchAuthorizationRequest.Item item = BatchAuthorizationRequest.Item
				.builder("ViewPhoto", EntityRef.of("Photo", "42")).build();

		assertThat(item).isEqualTo(BatchAuthorizationRequest.Item.of("ViewPhoto", EntityRef.of("Photo", "42")));
		assertThat(item.context()).isEmpty();
		assertThat(item.entities()).isEmpty();
		assertThat(item.actionType()).isNull();
	}

	@Test
	void itemBuilderSetsOptionalValues() {
		Entity album = Entity.of(EntityRef.of("Album", "a1"));

		BatchAuthorizationRequest.Item item = BatchAuthorizationRequest.Item
				.builder("ViewPhoto", EntityRef.of("Photo", "42")).context(Map.of("mfa", true)).entities(album)
				.actionType("PhotoFlash::CustomAction").build();

		assertThat(item.context()).containsEntry("mfa", true);
		assertThat(item.entities()).containsExactly(album);
		assertThat(item.actionType()).isEqualTo("PhotoFlash::CustomAction");
	}

	@Test
	void batchBuilderAddsItemsAndSharedEntities() {
		Entity album = Entity.of(EntityRef.of("Album", "a1"));
		BatchAuthorizationRequest.Item first = BatchAuthorizationRequest.Item
				.builder("ViewPhoto", EntityRef.of("Photo", "1")).entities(album).build();
		BatchAuthorizationRequest.Item second = BatchAuthorizationRequest.Item
				.builder("ViewPhoto", EntityRef.of("Photo", "2")).entities(album).build();

		BatchAuthorizationRequest request = BatchAuthorizationRequest.builder(ALICE).addItem(first).addItem(second)
				.addSharedEntity(Entity.of(EntityRef.of("Album", "shared"))).build();

		assertThat(request.principal()).isEqualTo(ALICE);
		assertThat(request.items()).containsExactly(first, second);
		assertThat(request.sharedEntities()).containsExactly(Entity.of(EntityRef.of("Album", "shared")));
	}

	@Test
	void itemBuilderPassesBlankActionThrough() {
		BatchAuthorizationRequest.Item item = BatchAuthorizationRequest.Item.builder(" ", EntityRef.of("Photo", "42"))
				.build();

		assertThat(item.action()).isEqualTo(" ");
	}

	@Test
	void batchBuilderRejectsMissingPrincipal() {
		assertThatIllegalArgumentException().isThrownBy(() -> BatchAuthorizationRequest.builder(null).build())
				.withMessageContaining("principal");
	}
}
