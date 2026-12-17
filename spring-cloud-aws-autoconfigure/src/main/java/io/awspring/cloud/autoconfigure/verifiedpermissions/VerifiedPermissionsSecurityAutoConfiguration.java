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
import io.awspring.cloud.verifiedpermissions.cache.DecisionCache;
import io.awspring.cloud.verifiedpermissions.mapping.EntityGraphResolver;
import io.awspring.cloud.verifiedpermissions.mapping.EntityLoader;
import io.awspring.cloud.verifiedpermissions.mapping.EntityResolver;
import io.awspring.cloud.verifiedpermissions.security.AuthorizationCall;
import io.awspring.cloud.verifiedpermissions.security.ContextProvider;
import io.awspring.cloud.verifiedpermissions.security.DefaultPrincipalResolver;
import io.awspring.cloud.verifiedpermissions.security.PolicyStoreResolver;
import io.awspring.cloud.verifiedpermissions.security.PrincipalEntityContributor;
import io.awspring.cloud.verifiedpermissions.security.PrincipalResolver;
import io.awspring.cloud.verifiedpermissions.security.TokenModeResolver;
import io.awspring.cloud.verifiedpermissions.security.VerifiedPermissionsAuthorizer;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;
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
			if (beanFactory.containsBean("avp")) {
				if (!beanFactory.isTypeMatch("avp", VerifiedPermissionsAuthorizer.class)) {
					throw new IllegalStateException("Bean named 'avp' must be a VerifiedPermissionsAuthorizer, got "
							+ beanFactory.getType("avp"));
				}
				return;
			}
			String[] names = beanFactory.getBeanNamesForType(VerifiedPermissionsAuthorizer.class, true, false);
			if (names.length == 1) {
				beanFactory.registerAlias(names[0], "avp");
				return;
			}
			if (names.length > 1) {
				List<String> primary = Arrays.stream(names).filter(name -> beanFactory.containsBeanDefinition(name)
						&& beanFactory.getMergedBeanDefinition(name).isPrimary()).toList();
				if (primary.size() == 1) {
					beanFactory.registerAlias(primary.get(0), "avp");
					return;
				}
				throw new IllegalStateException("Multiple VerifiedPermissionsAuthorizer beans found: "
						+ Arrays.toString(names) + ". Name one 'avp' or mark exactly one @Primary.");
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
			ObjectProvider<SecurityContextHolderStrategy> securityContextHolderStrategy,
			VerifiedPermissionsProperties properties) {
		if (policyStoreResolver instanceof PropertiesPolicyStoreResolver resolver) {
			resolver.validate();
		}
		VerifiedPermissionsAuthorizer authorizer = new VerifiedPermissionsAuthorizer(operations, principalResolver,
				entityResolvers.orderedStream().toList(), entityLoaders.orderedStream().toList(), graphResolver,
				principalContributors.orderedStream().toList(), contextProviders.orderedStream().toList(),
				policyStoreResolver, tokenModeResolver, decisionCache, properties.getCache().getTtl(),
				properties.getCache().getTokenExpirySkew(), properties.getRequestDeduplication().isEnabled());
		securityContextHolderStrategy.ifAvailable(authorizer::setSecurityContextHolderStrategy);
		return authorizer;
	}

	@Bean
	@ConditionalOnMissingBean
	PolicyStoreResolver verifiedPermissionsPolicyStoreResolver(VerifiedPermissionsProperties properties) {
		return new PropertiesPolicyStoreResolver(properties.getPolicyStoreId(), properties.getNamespace());
	}

	@Bean
	@ConditionalOnMissingBean
	TokenModeResolver verifiedPermissionsTokenModeResolver(VerifiedPermissionsProperties properties) {
		return call -> properties.getTokenMode();
	}

	private static final class PropertiesPolicyStoreResolver implements PolicyStoreResolver {

		@Nullable
		private final String policyStoreId;

		@Nullable
		private final String namespace;

		private PropertiesPolicyStoreResolver(@Nullable String policyStoreId, @Nullable String namespace) {
			this.policyStoreId = policyStoreId;
			this.namespace = namespace;
		}

		private void validate() {
			if (this.policyStoreId == null) {
				throw new InvalidConfigurationPropertyValueException(
						VerifiedPermissionsProperties.PREFIX + ".policy-store-id", null,
						"A policy store id must be provided, or a PolicyStoreResolver bean declared");
			}
		}

		@Override
		public PolicyStoreTarget resolve(AuthorizationCall call) {
			validate();
			return new PolicyStoreTarget(this.policyStoreId, this.namespace);
		}
	}
}
