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
import io.awspring.cloud.verifiedpermissions.VerifiedPermissionsOperations;
import io.awspring.cloud.verifiedpermissions.VerifiedPermissionsRequestFactory;
import io.awspring.cloud.verifiedpermissions.cache.DecisionCache;
import io.awspring.cloud.verifiedpermissions.mapping.EntityGraphResolver;
import io.awspring.cloud.verifiedpermissions.mapping.EntityLoader;
import io.awspring.cloud.verifiedpermissions.mapping.EntityResolver;
import io.awspring.cloud.verifiedpermissions.security.ContextProvider;
import io.awspring.cloud.verifiedpermissions.security.DefaultPrincipalResolver;
import io.awspring.cloud.verifiedpermissions.security.PolicyStoreResolver;
import io.awspring.cloud.verifiedpermissions.security.PrincipalEntityContributor;
import io.awspring.cloud.verifiedpermissions.security.PrincipalResolver;
import io.awspring.cloud.verifiedpermissions.security.TokenModeResolver;
import io.awspring.cloud.verifiedpermissions.security.VerifiedPermissionsAuthorizer;
import java.util.LinkedHashSet;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Role;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.util.StringUtils;

/**
 * Security-dependent Verified Permissions infrastructure. Kept separate from
 * {@link VerifiedPermissionsAutoConfiguration} so the low-level operations API remains usable without Spring Security.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
@AutoConfiguration(after = VerifiedPermissionsAutoConfiguration.class)
@ConditionalOnClass(name = { "io.awspring.cloud.verifiedpermissions.security.VerifiedPermissionsAuthorizer",
		"org.springframework.security.core.Authentication", "org.aopalliance.intercept.MethodInvocation" })
@ConditionalOnBooleanProperty(prefix = VerifiedPermissionsProperties.PREFIX, name = "enabled", matchIfMissing = true)
public class VerifiedPermissionsSecurityAutoConfiguration {

	@Bean
	@Role(BeanDefinition.ROLE_INFRASTRUCTURE)
	static BeanFactoryPostProcessor verifiedPermissionsAuthorizerAlias() {
		return beanFactory -> {
			if (!beanFactory.containsBean("avp")) {
				String[] authorizerNames = beanFactory.getBeanNamesForType(VerifiedPermissionsAuthorizer.class, true,
						false);
				if (authorizerNames.length == 1) {
					beanFactory.registerAlias(authorizerNames[0], "avp");
				}
			}
		};
	}

	@Bean
	@ConditionalOnMissingBean
	PrincipalResolver verifiedPermissionsPrincipalResolver(VerifiedPermissionsProperties properties) {
		return new DefaultPrincipalResolver(properties.getPrincipalEntityType(), properties.getGroupEntityType(),
				properties.getRolePrefix());
	}

	@Bean(name = "avp")
	@ConditionalOnMissingBean
	VerifiedPermissionsAuthorizer avp(VerifiedPermissionsOperations operations, PrincipalResolver principalResolver,
			ObjectProvider<EntityResolver> entityResolvers, ObjectProvider<EntityLoader> entityLoaders,
			EntityGraphResolver graphResolver, ObjectProvider<PrincipalEntityContributor> principalContributors,
			ObjectProvider<ContextProvider> contextProviders, PolicyStoreResolver policyStoreResolver,
			TokenModeResolver tokenModeResolver, DecisionCache decisionCache,
			ObjectProvider<VerifiedPermissionsRequestFactory> requestFactory,
			ObjectProvider<SecurityContextHolderStrategy> securityContextHolderStrategy,
			VerifiedPermissionsProperties properties) {
		VerifiedPermissionsAuthorizer authorizer = new VerifiedPermissionsAuthorizer(operations, principalResolver,
				entityResolvers.orderedStream().toList(), entityLoaders.orderedStream().toList(), graphResolver,
				principalContributors.orderedStream().toList(), contextProviders.orderedStream().toList(),
				policyStoreResolver, tokenModeResolver, decisionCache, properties.getCache().getTtl(),
				properties.getCache().getTokenExpirySkew(), properties.getRequestDeduplication().isEnabled());
		requestFactory.ifAvailable(authorizer::setRequestFactory);
		securityContextHolderStrategy.ifAvailable(authorizer::setSecurityContextHolderStrategy);
		return authorizer;
	}

	@Bean
	@ConditionalOnMissingBean
	PolicyStoreResolver verifiedPermissionsPolicyStoreResolver(VerifiedPermissionsProperties properties) {
		String policyStoreId = properties.getPolicyStoreId();
		if (!StringUtils.hasText(policyStoreId)) {
			throw new InvalidConfigurationPropertyValueException(
					VerifiedPermissionsProperties.PREFIX + ".policy-store-id", policyStoreId,
					"A policy store id must be provided, or a PolicyStoreResolver bean declared");
		}
		return call -> new PolicyStoreTarget(policyStoreId, properties.getNamespace(),
				new LinkedHashSet<>(List.of(properties.getPrincipalEntityType(), properties.getGroupEntityType())),
				policyStoreId);
	}

	@Bean
	@ConditionalOnMissingBean
	TokenModeResolver verifiedPermissionsTokenModeResolver(VerifiedPermissionsProperties properties) {
		return call -> properties.getTokenMode();
	}
}
