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

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.util.Assert;

/**
 * Several authorization questions about one resource, each for its own principal, for example "which of these users
 * may edit this document". It is sent with {@code BatchIsAuthorized}. Principals are always
 * {@link PrincipalSource.EntityPrincipal entity principals}, because {@code BatchIsAuthorizedWithToken} carries a
 * single token for all items.
 * <p>
 * Use {@link BatchAuthorizationRequest} for several questions by one principal.
 *
 * @param resource resource shared by all items
 * @param items authorization questions, each with its own principal and entities; the AWS batch API evaluates every
 * item of a call against the entities of all items in that call
 * @param sharedEntities entities needed by every item, for example the resource with its attributes
 * @author Matej Nedic
 * @since 4.3.0
 */
// @formatter:off
public record ResourceBatchAuthorizationRequest(EntityRef resource, List<Item> items, List<Entity> sharedEntities) {

	public ResourceBatchAuthorizationRequest {
		Assert.notNull(resource, "resource must not be null");
		Assert.notNull(items, "items must not be null");
		Assert.noNullElements(items, "items must not contain null elements");
		Assert.notNull(sharedEntities, "sharedEntities must not be null");
		items = List.copyOf(items);
		sharedEntities = List.copyOf(sharedEntities);
	}

	/**
	 * Creates a builder with the shared resource.
	 * @param resource resource shared by all items
	 * @return a new builder
	 */
	public static Builder builder(EntityRef resource) {
		return new Builder(resource);
	}

	/**
	 * Builder for {@link ResourceBatchAuthorizationRequest}.
	 *
	 * @author Matej Nedic
	 * @since 4.3.0
	 */
	public static final class Builder {

		private final EntityRef resource;

		private List<Item> items = new ArrayList<>();

		private List<Entity> sharedEntities = new ArrayList<>();

		private Builder(EntityRef resource) {
			this.resource = resource;
		}

		public Builder items(Collection<Item> items) {
			Assert.notNull(items, "items must not be null");
			this.items = new ArrayList<>(items);
			return this;
		}

		public Builder items(Item... items) {
			Assert.notNull(items, "items must not be null");
			return items(List.of(items));
		}

		public Builder addItem(Item item) {
			Assert.notNull(item, "item must not be null");
			this.items.add(item);
			return this;
		}

		/**
		 * Adds an item with no context, additional entities, or explicit action type.
		 * @param principal principal of the item
		 * @param action action id without namespace
		 * @return this builder
		 */
		public Builder addItem(PrincipalSource.EntityPrincipal principal, String action) {
			return addItem(Item.of(principal, action));
		}

		public Builder sharedEntities(Collection<Entity> sharedEntities) {
			Assert.notNull(sharedEntities, "sharedEntities must not be null");
			this.sharedEntities = new ArrayList<>(sharedEntities);
			return this;
		}

		public Builder sharedEntities(Entity... sharedEntities) {
			Assert.notNull(sharedEntities, "sharedEntities must not be null");
			return sharedEntities(List.of(sharedEntities));
		}

		public Builder addSharedEntity(Entity entity) {
			Assert.notNull(entity, "entity must not be null");
			this.sharedEntities.add(entity);
			return this;
		}

		public ResourceBatchAuthorizationRequest build() {
			return new ResourceBatchAuthorizationRequest(this.resource, this.items, this.sharedEntities);
		}
	}

	/**
	 * One question in a batch.
	 *
	 * @param principal principal of this question, with its related entities
	 * @param action action id without namespace
	 * @param context Cedar context, copied deeply so later changes to nested values do not change the item
	 * @param entities entities needed by this item
	 * @param actionType action type ({@code Action} or {@code <namespace>::Action}), or {@code null} for the configured
	 * namespace's {@code Action} type. Verified Permissions validates this value.
	 */
	public record Item(PrincipalSource.EntityPrincipal principal, String action, Map<String, @Nullable Object> context,
			List<Entity> entities, @Nullable String actionType) {

		public Item {
			Assert.notNull(principal, "principal must not be null");
			Assert.notNull(action, "action must not be null");
			Assert.notNull(context, "context must not be null");
			Assert.notNull(entities, "entities must not be null");
			context = NestedValues.copy(context, "context");
			entities = List.copyOf(entities);
		}

		public Item(PrincipalSource.EntityPrincipal principal, String action, Map<String, @Nullable Object> context,
				List<Entity> entities) {
			this(principal, action, context, entities, null);
		}

		public Item(PrincipalSource.EntityPrincipal principal, String action, Map<String, @Nullable Object> context) {
			this(principal, action, context, List.of(), null);
		}

		/**
		 * Creates a builder with the required item fields.
		 * @param principal principal of this question
		 * @param action action id without namespace
		 * @return a new builder
		 */
		public static Builder builder(PrincipalSource.EntityPrincipal principal, String action) {
			return new Builder(principal, action);
		}

		/**
		 * Creates an item with no context, additional entities, or explicit action type.
		 * @param principal principal of this question
		 * @param action action id without namespace
		 * @return the item
		 */
		public static Item of(PrincipalSource.EntityPrincipal principal, String action) {
			return builder(principal, action).build();
		}

		/**
		 * Builder for {@link Item}.
		 *
		 * @author Matej Nedic
		 * @since 4.3.0
		 */
		public static final class Builder {

			private final PrincipalSource.EntityPrincipal principal;

			private final String action;

			private Map<String, @Nullable Object> context = new LinkedHashMap<>();

			private List<Entity> entities = List.of();

			@Nullable
			private String actionType;

			private Builder(PrincipalSource.EntityPrincipal principal, String action) {
				this.principal = principal;
				this.action = action;
			}

			public Builder context(Map<String, ?> context) {
				Assert.notNull(context, "context must not be null");
				this.context = new LinkedHashMap<>(context);
				return this;
			}

			public Builder entities(Collection<Entity> entities) {
				Assert.notNull(entities, "entities must not be null");
				this.entities = List.copyOf(entities);
				return this;
			}

			public Builder entities(Entity... entities) {
				Assert.notNull(entities, "entities must not be null");
				return entities(List.of(entities));
			}

			public Builder actionType(@Nullable String actionType) {
				this.actionType = actionType;
				return this;
			}

			public Item build() {
				return new Item(this.principal, this.action, this.context, this.entities, this.actionType);
			}
		}
	}
}
// @formatter:on
