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
package io.awspring.cloud.verifiedpermissions.security;

import io.awspring.cloud.verifiedpermissions.Entity;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.util.Assert;

/**
 * One authorization query for the current authenticated principal: an action, a resource, context, and additional
 * entities. The principal always comes from the Spring Security {@code Authentication}; it cannot be overridden by a
 * query.
 *
 * @param action Cedar action id
 * @param resource an {@link io.awspring.cloud.verifiedpermissions.EntityRef}, an {@link Entity}, or an object an
 * {@link io.awspring.cloud.verifiedpermissions.mapping.EntityResolver} maps
 * @param context Cedar context for this query; {@code null} values are allowed and left out of the request
 * @param entities additional entities the policies need, sent as given. They must not have the identifier of the
 * authenticated principal, one of its related entities, one of their groups, or an entity their attributes refer to.
 * @param actionType Cedar action type ({@code Action} or {@code <namespace>::Action}), or {@code null} for the
 * configured namespace's {@code Action} type. Verified Permissions validates this value.
 * @author Matej Nedic
 * @since 4.3.0
 */
public record AuthorizationQuery(String action, Object resource, Map<String, ? extends @Nullable Object> context, List<Entity> entities,
		@Nullable String actionType) {

	public AuthorizationQuery {
		Assert.notNull(action, "action must not be null");
		Assert.notNull(resource, "resource must not be null");
		Assert.notNull(context, "context must not be null");
		Assert.notNull(entities, "entities must not be null");
		context = Collections.unmodifiableMap(new LinkedHashMap<>(context));
		entities = List.copyOf(entities);
	}

	public AuthorizationQuery(String action, Object resource, Map<String, ? extends @Nullable Object> context, List<Entity> entities) {
		this(action, resource, context, entities, null);
	}

	public AuthorizationQuery(String action, Object resource, Map<String, ? extends @Nullable Object> context) {
		this(action, resource, context, List.of(), null);
	}

	/**
	 * Creates a query with no context, additional entities or explicit action type.
	 * @param action Cedar action id
	 * @param resource an {@code EntityRef}, an {@code Entity}, or an object an {@code EntityResolver} maps
	 * @return the query
	 */
	public static AuthorizationQuery of(String action, Object resource) {
		return new AuthorizationQuery(action, resource, Map.of());
	}
}
