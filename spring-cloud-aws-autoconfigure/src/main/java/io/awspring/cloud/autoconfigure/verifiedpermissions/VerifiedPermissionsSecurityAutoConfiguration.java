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
package io.awspring.cloud.autoconfigure.verifiedpermissions;

import io.awspring.cloud.verifiedpermissions.PolicyStoreTarget;
import io.awspring.cloud.verifiedpermissions.security.PolicyStoreResolver;
import io.awspring.cloud.verifiedpermissions.security.TokenModeResolver;
import java.util.Set;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

/**
 * Security-dependent Verified Permissions infrastructure. Kept separate from
 * {@link VerifiedPermissionsAutoConfiguration} so the low-level operations API remains usable without Spring Security.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
@AutoConfiguration(after = VerifiedPermissionsAutoConfiguration.class)
@ConditionalOnClass(name = { "org.springframework.security.core.Authentication",
		"org.aopalliance.intercept.MethodInvocation" })
@ConditionalOnProperty(name = "spring.cloud.aws.verified-permissions.enabled", havingValue = "true", matchIfMissing = true)
public class VerifiedPermissionsSecurityAutoConfiguration {

	@Bean
	@ConditionalOnMissingBean
	PolicyStoreResolver verifiedPermissionsPolicyStoreResolver(VerifiedPermissionsProperties properties) {
		String policyStoreId = properties.getPolicyStoreId();
		return call -> new PolicyStoreTarget(policyStoreId, properties.getNamespace(),
				Set.of(properties.getPrincipalEntityType(), properties.getGroupEntityType()), policyStoreId);
	}

	@Bean
	@ConditionalOnMissingBean
	TokenModeResolver verifiedPermissionsTokenModeResolver(VerifiedPermissionsProperties properties) {
		return call -> properties.getTokenMode();
	}
}
