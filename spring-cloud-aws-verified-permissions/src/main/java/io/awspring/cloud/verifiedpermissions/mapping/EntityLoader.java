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
import io.awspring.cloud.verifiedpermissions.EntityRef;
import java.util.Map;
import java.util.Set;

/**
 * Batch-loads entity attributes for supported references. Loaders are considered in Spring order, and the first loader
 * whose {@link #supports(EntityRef)} method returns {@code true} owns that reference; a missing result does not fall
 * through to another loader. {@link #loadAll(Set, EntityLoadContext)} must return only requested keys, and every
 * value's reference must equal its map key.
 * <p>
 * Implementations are singleton collaborators and must be thread-safe. A loaded entity must depend only on the
 * reference, policy-store target, and authentication. It must not vary by action, resource, method invocation, or
 * return object because loads and principal graphs can be shared by several authorization calls. Implementations must
 * not re-enter the authorizer while loading.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
public interface EntityLoader {
	boolean supports(EntityRef ref);

	Map<EntityRef, Entity> loadAll(Set<EntityRef> refs, EntityLoadContext context);
}
