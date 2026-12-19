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
import io.awspring.cloud.verifiedpermissions.EntityRef;
import io.awspring.cloud.verifiedpermissions.PrincipalSource;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.security.access.hierarchicalroles.NullRoleHierarchy;
import org.springframework.security.access.hierarchicalroles.RoleHierarchy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.server.resource.authentication.AbstractOAuth2TokenAuthenticationToken;
import org.springframework.util.Assert;
import org.springframework.util.ClassUtils;
import org.springframework.util.StringUtils;

/**
 * Default {@link PrincipalResolver}.
 * <ul>
 * <li>{@link TokenMode#ENTITY}: the principal is {@code <principalEntityType>::"<authentication name>"}. An
 * authentication without a name is rejected with {@link IllegalStateException}. Each granted authority that starts with
 * the role prefix becomes a parent of type {@code groupEntityType} with the prefix removed, so {@code ROLE_ADMIN}
 * becomes {@code Role::"ADMIN"}.</li>
 * <li>{@link TokenMode#IDENTITY_TOKEN}: the raw OIDC ID token ({@code token_use} = {@code id}) is sent, normally from
 * an OIDC login. A resource-server JWT is usually an access token and belongs to {@code ACCESS_TOKEN} mode.</li>
 * <li>{@link TokenMode#ACCESS_TOKEN}: the raw access token of a resource server authentication (for example
 * {@code JwtAuthenticationToken}) is sent. Its claims are placed in {@code context.token}.</li>
 * </ul>
 * Tokens are sent as they are; the selected mode determines which Verified Permissions token field receives the value,
 * but the resolver does not validate the token source or {@code token_use}. Verified Permissions validates the token
 * and rejects values it cannot verify, such as opaque tokens or a resource-server access token selected as an identity
 * token. {@link VerifiedPermissionsAuthorizer} denies anonymous and unauthenticated callers before it calls the
 * resolver.
 * <p>
 * Authorities are mapped through the {@link RoleHierarchy} set with {@link #setRoleHierarchy(RoleHierarchy)}, so
 * {@code ROLE_ADMIN > ROLE_USER} gives an administrator both {@code Role::"ADMIN"} and {@code Role::"USER"} as parents,
 * as {@code hasRole} sees them. The role prefix is set by the constructor and does not follow a
 * {@code GrantedAuthorityDefaults} bean.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
public class DefaultPrincipalResolver implements PrincipalResolver {

	private static final boolean RESOURCE_SERVER_PRESENT = ClassUtils.isPresent(
			"org.springframework.security.oauth2.server.resource.authentication.AbstractOAuth2TokenAuthenticationToken",
			DefaultPrincipalResolver.class.getClassLoader());

	private static final boolean OIDC_PRESENT = ClassUtils.isPresent(
			"org.springframework.security.oauth2.core.oidc.user.OidcUser",
			DefaultPrincipalResolver.class.getClassLoader());

	private final String principalEntityType;

	private final String groupEntityType;

	private final String rolePrefix;

	private RoleHierarchy roleHierarchy = new NullRoleHierarchy();

	public DefaultPrincipalResolver() {
		this("User", "Role", "ROLE_");
	}

	public DefaultPrincipalResolver(String principalEntityType, String groupEntityType, String rolePrefix) {
		Assert.notNull(principalEntityType, "principalEntityType must not be null");
		Assert.notNull(groupEntityType, "groupEntityType must not be null");
		Assert.notNull(rolePrefix, "rolePrefix must not be null");
		this.principalEntityType = principalEntityType;
		this.groupEntityType = groupEntityType;
		this.rolePrefix = rolePrefix;
	}

	/**
	 * Sets the role hierarchy whose reachable authorities become groups in token mode {@code entity}. The default is
	 * {@link NullRoleHierarchy}, which maps the authorities as granted.
	 * @param roleHierarchy the role hierarchy
	 */
	public void setRoleHierarchy(RoleHierarchy roleHierarchy) {
		Assert.notNull(roleHierarchy, "roleHierarchy must not be null");
		this.roleHierarchy = roleHierarchy;
	}

	@Override
	public PrincipalSource resolve(Authentication authentication, TokenMode tokenMode) {
		Assert.notNull(authentication, "authentication must not be null");
		Assert.notNull(tokenMode, "tokenMode must not be null");
		return switch (tokenMode) {
		case ENTITY -> entityPrincipal(authentication);
		case IDENTITY_TOKEN -> PrincipalSource.identityToken(token(authentication, tokenMode));
		case ACCESS_TOKEN -> PrincipalSource.accessToken(token(authentication, tokenMode));
		};
	}

	private PrincipalSource entityPrincipal(Authentication authentication) {
		Set<EntityRef> groups = new LinkedHashSet<>();
		Collection<? extends GrantedAuthority> authorities = authentication.getAuthorities();
		// A custom Authentication may return null; NullRoleHierarchy returns its argument unchanged.
		for (GrantedAuthority authority : roleHierarchy
				.getReachableGrantedAuthorities(authorities != null ? authorities : List.of())) {
			String name = authority != null ? authority.getAuthority() : null;
			if (name != null && name.startsWith(rolePrefix) && name.length() > rolePrefix.length()) {
				groups.add(new EntityRef(groupEntityType, name.substring(rolePrefix.length())));
			}
		}
		String name = authentication.getName();
		if (!StringUtils.hasText(name)) {
			// An empty name would give every such caller the same principal.
			throw new IllegalStateException("The authentication " + authentication.getClass().getName()
					+ " has no name, so it cannot be sent as a " + principalEntityType
					+ " entity. Provide a PrincipalResolver bean that maps it to a principal.");
		}
		Entity principal = new Entity(new EntityRef(principalEntityType, name), Map.of(), groups);
		return new PrincipalSource.EntityPrincipal(principal, List.of());
	}

	private String token(Authentication authentication, TokenMode tokenMode) {
		if (RESOURCE_SERVER_PRESENT) {
			String token = ResourceServerTokens.tokenValue(authentication);
			if (token != null) {
				return token;
			}
		}
		if (OIDC_PRESENT && tokenMode == TokenMode.IDENTITY_TOKEN) {
			String token = OidcTokens.idToken(authentication);
			if (token != null) {
				return token;
			}
		}
		String needs = tokenMode == TokenMode.ACCESS_TOKEN
				? "a resource-server bearer token authentication, such as JwtAuthenticationToken"
				: "an OIDC login (an OidcUser principal) or a resource-server bearer token authentication";
		throw new IllegalStateException("token-mode " + tokenMode + " needs " + needs + ", but the authentication is a "
				+ authentication.getClass().getName() + ". Use token-mode entity or provide a PrincipalResolver bean.");
	}

	private static final class ResourceServerTokens {

		@Nullable
		static String tokenValue(Authentication authentication) {
			if (authentication instanceof AbstractOAuth2TokenAuthenticationToken<?> token) {
				return token.getToken().getTokenValue();
			}
			return null;
		}
	}

	private static final class OidcTokens {

		@Nullable
		static String idToken(Authentication authentication) {
			if (authentication.getPrincipal() instanceof OidcUser user) {
				return user.getIdToken().getTokenValue();
			}
			return null;
		}
	}
}
