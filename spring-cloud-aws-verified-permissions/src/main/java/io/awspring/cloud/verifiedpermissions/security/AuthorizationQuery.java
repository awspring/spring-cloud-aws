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
import io.awspring.cloud.verifiedpermissions.PrincipalSource;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.util.Assert;

/**
 * One authorization query: an optional principal, an action, a resource, context, and additional entities.
 * <p>
 * A {@code null} principal means that the principal is resolved from the current authentication. The action type is
 * optional and defaults to the configured namespace's {@code Action} type.
 *
 * @param action Cedar action id
 * @param resource an {@code EntityRef}, an {@code Entity}, or an object an entity resolver can map
 * @param context annotation or caller context for this query
 * @param returnObject the method return value the query belongs to, if any
 * @param principal the principal for this query, or {@code null} to use the current authentication
 * @param entities additional entities the policies need
 * @param actionType Cedar action type ({@code Action} or {@code <namespace>::Action}), or {@code null} for the
	 * configured namespace's {@code Action} type. Verified Permissions validates this value.
 * @author Matej Nedic
 * @since 4.3.0
 */
public record AuthorizationQuery(String action, Object resource, Map<String, ?> context,
		@Nullable Object returnObject, @Nullable PrincipalSource principal, List<Entity> entities,
		@Nullable String actionType) {

	public AuthorizationQuery {
		Assert.hasText(action, "action must not be empty");
		Assert.notNull(resource, "resource must not be null");
		context = Collections.unmodifiableMap(new LinkedHashMap<>(context));
		entities = List.copyOf(entities);
	}

	public AuthorizationQuery(String action, Object resource, Map<String, ?> context,
			@Nullable Object returnObject) {
		this(action, resource, context, returnObject, null, List.of(), null);
	}

	public AuthorizationQuery(@Nullable PrincipalSource principal, String action, Object resource,
			Map<String, ?> context, List<Entity> entities) {
		this(action, resource, context, null, principal, entities, null);
	}

	public AuthorizationQuery(@Nullable PrincipalSource principal, String action, @Nullable String actionType,
			Object resource, Map<String, ?> context, List<Entity> entities) {
		this(action, resource, context, null, principal, entities, actionType);
	}

	/**
	 * Returns a copy of this query with the given return object.
	 * @param returnObject the method return value the query belongs to
	 * @return the copy
	 */
	public AuthorizationQuery withReturnObject(@Nullable Object returnObject) {
		return new AuthorizationQuery(this.action, this.resource, this.context, returnObject, this.principal,
				this.entities, this.actionType);
	}
}
