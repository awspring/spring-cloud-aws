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
import org.springframework.util.StringUtils;

/**
 * The policy store an authorization request is sent to, and the Cedar namespace added to entity and action types that
 * do not have one.
 *
 * @param policyStoreId policy store id or alias; must not be blank
 * @param namespace Cedar namespace, or {@code null} for none; must not be blank
 * @author Matej Nedic
 * @since 4.3.0
 */
public record PolicyStoreTarget(String policyStoreId, @Nullable String namespace) {

	public PolicyStoreTarget {
		Assert.hasText(policyStoreId, "policyStoreId must not be blank");
		Assert.isTrue(namespace == null || StringUtils.hasText(namespace),
				"namespace must be null or not blank");
	}

	/**
	 * Returns the entity type prefixed with this target's namespace, unless it is already namespaced.
	 */
	public String qualifyType(String type) {
		return namespace == null || type.contains("::") ? type : namespace + "::" + type;
	}
}
