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
package io.awspring.cloud.verifiedpermissions.mapping;

import io.awspring.cloud.verifiedpermissions.Entity;
import java.util.Collection;

/**
 * Expands loaded entities into a bounded related-entity graph. Implementations must preserve every root definition and
 * may only add definitions for related entities.
 * <p>
 * Implementations are singleton collaborators and must be thread-safe. A result may depend only on the roots, policy
 * store target, authentication, and effective traversal depth. It must not vary by action, resource, method invocation,
 * return object, token-mode override, or action type because a principal graph can be shared by several authorization
 * calls with the same target, token mode, and depth.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
@FunctionalInterface
public interface EntityGraphResolver {
	EntityGraph resolve(Collection<Entity> roots, EntityLoadContext context);
}
