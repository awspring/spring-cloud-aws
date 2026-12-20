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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.awspring.cloud.verifiedpermissions.EntityRef;
import io.awspring.cloud.verifiedpermissions.PrincipalSource;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.hierarchicalroles.RoleHierarchyImpl;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class DefaultPrincipalResolverTests {

	@Test
	void mapsNameAndRoles() {
		TestingAuthenticationToken authentication = new TestingAuthenticationToken("alice", "pw", "ROLE_ADMIN",
				"SCOPE_read");

		PrincipalSource source = new DefaultPrincipalResolver().resolve(authentication, TokenMode.ENTITY);

		assertThat(source).isInstanceOfSatisfying(PrincipalSource.EntityPrincipal.class, principal -> {
			assertThat(principal.principal().ref()).isEqualTo(new EntityRef("User", "alice"));
			assertThat(principal.principal().parents()).containsExactly(new EntityRef("Role", "ADMIN"));
		});
	}

	@Test
	void mapsTheRolesReachableThroughTheRoleHierarchy() {
		TestingAuthenticationToken authentication = new TestingAuthenticationToken("alice", "pw", "ROLE_ADMIN");
		DefaultPrincipalResolver resolver = new DefaultPrincipalResolver();
		resolver.setRoleHierarchy(RoleHierarchyImpl.fromHierarchy("ROLE_ADMIN > ROLE_USER"));

		PrincipalSource source = resolver.resolve(authentication, TokenMode.ENTITY);

		assertThat(source).isInstanceOfSatisfying(PrincipalSource.EntityPrincipal.class,
				principal -> assertThat(principal.principal().parents())
						.containsExactlyInAnyOrder(new EntityRef("Role", "ADMIN"), new EntityRef("Role", "USER")));
	}

	@Test
	void rejectsNullRoleHierarchy() {
		assertThatThrownBy(() -> new DefaultPrincipalResolver().setRoleHierarchy(null))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("roleHierarchy");
	}

	@Test
	void passesBlankEntityTypesThrough() {
		TestingAuthenticationToken authentication = new TestingAuthenticationToken("alice", "pw", "ROLE_ADMIN");
		DefaultPrincipalResolver resolver = new DefaultPrincipalResolver("", "", "ROLE_");

		PrincipalSource source = resolver.resolve(authentication, TokenMode.ENTITY);

		assertThat(source).isInstanceOfSatisfying(PrincipalSource.EntityPrincipal.class, principal -> {
			assertThat(principal.principal().ref().type()).isEmpty();
			assertThat(principal.principal().parents()).extracting(EntityRef::type).containsExactly("");
		});
	}

	@Test
	void rejectsMissingAuthenticationBecauseTheAuthorizerChecksItFirst() {
		DefaultPrincipalResolver resolver = new DefaultPrincipalResolver();

		assertThatThrownBy(() -> resolver.resolve(null, TokenMode.ENTITY)).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("authentication");
	}

	@Test
	void sendsRawJwtInTokenMode() {
		Jwt jwt = Jwt.withTokenValue("raw.jwt.value").header("alg", "none").subject("alice").issuedAt(Instant.now())
				.expiresAt(Instant.now().plusSeconds(60)).build();

		PrincipalSource source = new DefaultPrincipalResolver().resolve(new JwtAuthenticationToken(jwt, List.of()),
				TokenMode.ACCESS_TOKEN);

		assertThat(source).isEqualTo(PrincipalSource.accessToken("raw.jwt.value"));
	}

	@Test
	void selectedIdentityModePassesResourceServerTokenThroughForAwsValidation() {
		Jwt jwt = Jwt.withTokenValue("raw.jwt.value").header("alg", "none").subject("alice").issuedAt(Instant.now())
				.expiresAt(Instant.now().plusSeconds(60)).build();

		PrincipalSource source = new DefaultPrincipalResolver().resolve(new JwtAuthenticationToken(jwt, List.of()),
				TokenMode.IDENTITY_TOKEN);

		assertThat(source).isEqualTo(PrincipalSource.identityToken("raw.jwt.value"));
	}

	@Test
	void readsOidcIdToken() {
		Instant issuedAt = Instant.parse("2026-11-05T07:59:00Z");
		Instant expiresAt = Instant.parse("2026-11-05T08:00:00Z");
		OidcIdToken idToken = new OidcIdToken("raw.id.token", issuedAt, expiresAt, Map.of("sub", "alice"));
		DefaultOidcUser user = new DefaultOidcUser(AuthorityUtils.createAuthorityList("ROLE_USER"), idToken);
		TestingAuthenticationToken authentication = new TestingAuthenticationToken(user, null, List.of());

		PrincipalSource source = new DefaultPrincipalResolver().resolve(authentication, TokenMode.IDENTITY_TOKEN);

		assertThat(source).isEqualTo(PrincipalSource.identityToken("raw.id.token"));
	}

	@Test
	void sendsOpaqueTokensAsGiven() {
		OAuth2AccessToken token = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "opaque", Instant.now(),
				Instant.now().plusSeconds(60));
		BearerTokenAuthentication authentication = new BearerTokenAuthentication(
				new DefaultOAuth2AuthenticatedPrincipal("alice", Map.of("sub", "alice"), List.of()), token, List.of());

		assertThat(new DefaultPrincipalResolver().resolve(authentication, TokenMode.ACCESS_TOKEN))
				.isEqualTo(PrincipalSource.accessToken("opaque"));
	}

	@Test
	void rejectsNonTokenAuthenticationInTokenMode() {
		assertThatThrownBy(() -> new DefaultPrincipalResolver()
				.resolve(new TestingAuthenticationToken("alice", "pw", "ROLE_USER"), TokenMode.IDENTITY_TOKEN))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("IDENTITY_TOKEN");
	}

	@Test
	void rejectsAnAuthenticationWithoutANameInsteadOfSharingOnePrincipal() {
		DefaultPrincipalResolver resolver = new DefaultPrincipalResolver();

		assertThatThrownBy(() -> resolver.resolve(new TestingAuthenticationToken("", "pw"), TokenMode.ENTITY))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("has no name");
		assertThatThrownBy(() -> resolver.resolve(new TestingAuthenticationToken(" ", "pw"), TokenMode.ENTITY))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("has no name");
	}

	@Test
	void treatsNullAuthoritiesAsNone() {
		TestingAuthenticationToken authentication = new TestingAuthenticationToken("alice", "pw") {
			@Override
			public Collection<GrantedAuthority> getAuthorities() {
				return null;
			}
		};

		assertThat(new DefaultPrincipalResolver().resolve(authentication, TokenMode.ENTITY)).isInstanceOfSatisfying(
				PrincipalSource.EntityPrincipal.class,
				principal -> assertThat(principal.principal().parents()).isEmpty());
	}

	@Test
	void tokenModeErrorsNameWhatEachModeAccepts() {
		TestingAuthenticationToken password = new TestingAuthenticationToken("alice", "pw", "ROLE_USER");
		DefaultPrincipalResolver resolver = new DefaultPrincipalResolver();

		assertThatThrownBy(() -> resolver.resolve(password, TokenMode.ACCESS_TOKEN))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("a resource-server bearer token authentication, such as JwtAuthenticationToken")
				.hasMessageNotContaining("OIDC");
		assertThatThrownBy(() -> resolver.resolve(password, TokenMode.IDENTITY_TOKEN))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("an OIDC login");
	}
}
