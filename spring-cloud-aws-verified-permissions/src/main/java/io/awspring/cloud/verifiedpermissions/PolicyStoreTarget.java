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

import org.jspecify.annotations.Nullable;
import org.springframework.util.Assert;

/**
 * The policy store an authorization request is sent to, and the Cedar namespace added to entity and action types that
 * do not have one.
 *
 * @param policyStoreId policy store id or alias
 * @param namespace Cedar namespace, if any
 * @author Matej Nedic
 * @since 4.3.0
 */
public record PolicyStoreTarget(String policyStoreId, @Nullable String namespace) {

	public PolicyStoreTarget {
		Assert.notNull(policyStoreId, "policyStoreId must not be null");
	}

	/**
	 * Returns the entity type prefixed with this target's namespace, unless it is already namespaced.
	 */
	public String qualifyType(String type) {
		return namespace == null || type.contains("::") ? type : namespace + "::" + type;
	}

	/**
	 * Returns the reference with its type qualified by {@link #qualifyType(String)}.
	 */
	public EntityRef qualify(EntityRef ref) {
		String type = qualifyType(ref.type());
		return type.equals(ref.type()) ? ref : new EntityRef(type, ref.id());
	}
}
