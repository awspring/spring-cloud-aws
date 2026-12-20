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

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.util.Assert;

/**
 * A single authorization question: may the principal perform the action on the resource?
 *
 * @param principal where the principal comes from
 * @param action the action id without namespace, for example {@code ViewPhoto}
 * @param resource the resource
 * @param context the Cedar context, copied deeply so later changes to nested values do not change the request
 * @param entities entities the policies need, for example the resource with its attributes
 * @param actionType the action type ({@code Action} or {@code <namespace>::Action}), or {@code null} for the
 * configured namespace's {@code Action} type. Verified Permissions validates this value.
 * @author Matej Nedic
 * @since 4.3.0
 */
// @formatter:off
public record AuthorizationRequest(PrincipalSource principal, String action, EntityRef resource,
		Map<String, @Nullable Object> context, List<Entity> entities, @Nullable String actionType) {

	public AuthorizationRequest {
		Assert.notNull(principal, "principal must not be null");
		Assert.notNull(action, "action must not be null");
		Assert.notNull(resource, "resource must not be null");
		Assert.notNull(context, "context must not be null");
		Assert.notNull(entities, "entities must not be null");
		context = NestedValues.copy(context, "context");
		entities = List.copyOf(entities);
	}

	public AuthorizationRequest(PrincipalSource principal, String action, EntityRef resource,
			Map<String, @Nullable Object> context, List<Entity> entities) {
		this(principal, action, resource, context, entities, null);
	}

	/**
	 * Creates a builder with the required request fields.
	 * @param principal where the principal comes from
	 * @param action the action id without namespace
	 * @param resource the resource
	 * @return a new builder
	 */
	public static Builder builder(PrincipalSource principal, String action, EntityRef resource) {
		return new Builder(principal, action, resource);
	}

	/**
	 * Creates a request with no context, additional entities, or explicit action type.
	 * @param principal where the principal comes from
	 * @param action the action id without namespace
	 * @param resource the resource
	 * @return the request
	 */
	public static AuthorizationRequest of(PrincipalSource principal, String action, EntityRef resource) {
		return builder(principal, action, resource).build();
	}

	/**
	 * Builder for {@link AuthorizationRequest}.
	 *
	 * @author Matej Nedic
	 * @since 4.3.0
	 */
	public static final class Builder {

		private final PrincipalSource principal;

		private final String action;

		private final EntityRef resource;

		private Map<String, @Nullable Object> context = new LinkedHashMap<>();

		private List<Entity> entities = List.of();

		@Nullable
		private String actionType;

		private Builder(PrincipalSource principal, String action, EntityRef resource) {
			this.principal = principal;
			this.action = action;
			this.resource = resource;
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

		public AuthorizationRequest build() {
			return new AuthorizationRequest(this.principal, this.action, this.resource, this.context, this.entities,
					this.actionType);
		}
	}
}
// @formatter:on
