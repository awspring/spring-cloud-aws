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
import io.awspring.cloud.verifiedpermissions.mapping.EntityResolver;
import io.awspring.cloud.verifiedpermissions.security.DefaultPrincipalResolver;
import io.awspring.cloud.verifiedpermissions.security.PrincipalResolver;
import io.awspring.cloud.verifiedpermissions.security.VerifiedPermissionsAuthorizer;
import java.util.Arrays;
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
import org.springframework.security.access.hierarchicalroles.RoleHierarchy;
import org.springframework.security.authentication.AuthenticationTrustResolver;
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

	/**
	 * Name of the authorizer used by the {@code @avp} SpEL bean and by the AVP annotations.
	 */
	static final String AUTHORIZER_BEAN = "avp";

	@Bean
	@Role(BeanDefinition.ROLE_INFRASTRUCTURE)
	static BeanFactoryPostProcessor verifiedPermissionsAuthorizerAlias() {
		return beanFactory -> {
			// Local lookups only: an 'avp' bean of a parent context must not stop this context from aliasing its own
			// authorizer, or the AVP annotations here would use the parent's policy store.
			if (beanFactory.containsLocalBean(AUTHORIZER_BEAN)) {
				if (!beanFactory.isTypeMatch(AUTHORIZER_BEAN, VerifiedPermissionsAuthorizer.class)) {
					throw new IllegalStateException("Bean named '" + AUTHORIZER_BEAN
							+ "' must be a VerifiedPermissionsAuthorizer, got " + beanFactory.getType(AUTHORIZER_BEAN));
				}
				return;
			}
			String[] names = beanFactory.getBeanNamesForType(VerifiedPermissionsAuthorizer.class, true, false);
			if (names.length == 1) {
				beanFactory.registerAlias(names[0], AUTHORIZER_BEAN);
				return;
			}
			if (names.length > 1) {
				List<String> primary = Arrays.stream(names).filter(name -> beanFactory.containsBeanDefinition(name)
						&& beanFactory.getMergedBeanDefinition(name).isPrimary()).toList();
				if (primary.size() == 1) {
					beanFactory.registerAlias(primary.get(0), AUTHORIZER_BEAN);
					return;
				}
				throw new IllegalStateException("Multiple VerifiedPermissionsAuthorizer beans found: "
						+ Arrays.toString(names) + ". Name one 'avp' or mark exactly one @Primary.");
			}
		};
	}

	@Bean
	@ConditionalOnMissingBean
	PrincipalResolver verifiedPermissionsPrincipalResolver(VerifiedPermissionsProperties properties,
			ObjectProvider<RoleHierarchy> roleHierarchy) {
		DefaultPrincipalResolver resolver = new DefaultPrincipalResolver(properties.getPrincipalEntityType(),
				properties.getGroupEntityType(), properties.getRolePrefix());
		roleHierarchy.ifAvailable(resolver::setRoleHierarchy);
		return resolver;
	}

	@Bean(name = AUTHORIZER_BEAN)
	@ConditionalOnMissingBean
	VerifiedPermissionsAuthorizer avp(VerifiedPermissionsOperations operations, PrincipalResolver principalResolver,
			ObjectProvider<EntityResolver> entityResolvers,
			ObjectProvider<SecurityContextHolderStrategy> securityContextHolderStrategy,
			ObjectProvider<AuthenticationTrustResolver> trustResolver, VerifiedPermissionsProperties properties) {
		String policyStoreId = properties.getPolicyStoreId();
		if (!StringUtils.hasText(policyStoreId)) {
			throw new InvalidConfigurationPropertyValueException(
					VerifiedPermissionsProperties.PREFIX + ".policy-store-id", null,
					"A policy store id must be provided, or a VerifiedPermissionsAuthorizer bean declared");
		}
		VerifiedPermissionsAuthorizer authorizer = new VerifiedPermissionsAuthorizer(operations,
				new PolicyStoreTarget(policyStoreId, properties.getNamespace()), properties.getTokenMode(),
				principalResolver, entityResolvers.orderedStream().toList());
		securityContextHolderStrategy.ifAvailable(authorizer::setSecurityContextHolderStrategy);
		trustResolver.ifAvailable(authorizer::setAuthenticationTrustResolver);
		return authorizer;
	}
}
