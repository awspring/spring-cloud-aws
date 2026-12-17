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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.springframework.util.Assert;

/**
 * Resolved entity graph and references without loaded bodies. Both collections preserve resolver encounter order.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
public record EntityGraph(Map<EntityRef, Entity> entities, Set<EntityRef> unresolvedReferences) {
	public EntityGraph {
		entities.forEach((ref, entity) -> Assert.isTrue(ref.equals(entity.ref()),
				() -> "EntityGraph key " + ref + " does not match entity reference " + entity.ref()));
		entities = Collections.unmodifiableMap(new LinkedHashMap<>(entities));
		unresolvedReferences = Collections.unmodifiableSet(new LinkedHashSet<>(unresolvedReferences));
	}
}
