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
 * <p>
 * The action type is optional and defaults to the configured namespace's {@code Action} type.
 *
 * @param action Cedar action id
 * @param resource an {@code EntityRef}, an {@code Entity}, or an object an entity resolver can map
 * @param context annotation or caller context for this query
 * @param returnObject the method return value the query belongs to, if any
 * @param entities additional entities the policies need; they cannot redefine the authenticated principal, its related
 * entities or the groups they belong to
 * @param actionType Cedar action type ({@code Action} or {@code <namespace>::Action}), or {@code null} for the
 * configured namespace's {@code Action} type. Verified Permissions validates this value.
 * @param maxDepth related-entity traversal depth for this query, or {@link AuthorizationCall#DEFAULT_MAX_DEPTH} to use
 * the configured {@code entity-loading.max-depth}
 * @author Matej Nedic
 * @since 4.3.0
 */
public record AuthorizationQuery(String action, Object resource, Map<String, ?> context,
		@Nullable Object returnObject, List<Entity> entities, @Nullable String actionType, int maxDepth) {

	public AuthorizationQuery {
		Assert.hasText(action, "action must not be empty");
		Assert.notNull(resource, "resource must not be null");
		Assert.isTrue(maxDepth >= AuthorizationCall.DEFAULT_MAX_DEPTH,
				"maxDepth must be -1 (configured default) or not negative");
		context = Collections.unmodifiableMap(new LinkedHashMap<>(context));
		entities = List.copyOf(entities);
	}

	public AuthorizationQuery(String action, Object resource, Map<String, ?> context, @Nullable Object returnObject,
			List<Entity> entities, @Nullable String actionType) {
		this(action, resource, context, returnObject, entities, actionType, AuthorizationCall.DEFAULT_MAX_DEPTH);
	}

	public AuthorizationQuery(String action, Object resource, Map<String, ?> context,
			@Nullable Object returnObject) {
		this(action, resource, context, returnObject, List.of(), null);
	}

	/**
	 * Returns a copy of this query with the given return object.
	 * @param returnObject the method return value the query belongs to
	 * @return the copy
	 */
	public AuthorizationQuery withReturnObject(@Nullable Object returnObject) {
		return new AuthorizationQuery(this.action, this.resource, this.context, returnObject, this.entities,
				this.actionType, this.maxDepth);
	}

	/**
	 * Returns a copy of this query with the given related-entity traversal depth.
	 * @param maxDepth the depth, or {@link AuthorizationCall#DEFAULT_MAX_DEPTH} to use the configured
	 * {@code entity-loading.max-depth}
	 * @return the copy
	 */
	public AuthorizationQuery withMaxDepth(int maxDepth) {
		return new AuthorizationQuery(this.action, this.resource, this.context, this.returnObject, this.entities,
				this.actionType, maxDepth);
	}
}
