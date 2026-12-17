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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.github.benmanes.caffeine.cache.Caffeine;
import io.awspring.cloud.autoconfigure.ConfiguredAwsClient;
import io.awspring.cloud.autoconfigure.core.AwsAutoConfiguration;
import io.awspring.cloud.autoconfigure.core.CredentialsProviderAutoConfiguration;
import io.awspring.cloud.autoconfigure.core.RegionProviderAutoConfiguration;
import io.awspring.cloud.verifiedpermissions.AuthorizationOutcome;
import io.awspring.cloud.verifiedpermissions.AuthorizationRequest;
import io.awspring.cloud.verifiedpermissions.Entity;
import io.awspring.cloud.verifiedpermissions.EntityRef;
import io.awspring.cloud.verifiedpermissions.PolicyStoreTarget;
import io.awspring.cloud.verifiedpermissions.PrincipalSource;
import io.awspring.cloud.verifiedpermissions.VerifiedPermissionsOperations;
import io.awspring.cloud.verifiedpermissions.VerifiedPermissionsRequestFactory;
import io.awspring.cloud.verifiedpermissions.VerifiedPermissionsTemplate;
import io.awspring.cloud.verifiedpermissions.cache.DecisionCache;
import io.awspring.cloud.verifiedpermissions.cache.NoOpDecisionCache;
import io.awspring.cloud.verifiedpermissions.mapping.EntityLoadContext;
import io.awspring.cloud.verifiedpermissions.mapping.EntityLoader;
import io.awspring.cloud.verifiedpermissions.security.AuthorizationQuery;
import io.awspring.cloud.verifiedpermissions.security.DefaultPrincipalResolver;
import io.awspring.cloud.verifiedpermissions.security.PolicyStoreResolver;
import io.awspring.cloud.verifiedpermissions.security.PrincipalResolver;
import io.awspring.cloud.verifiedpermissions.security.TokenMode;
import io.awspring.cloud.verifiedpermissions.security.TokenModeOverride;
import io.awspring.cloud.verifiedpermissions.security.TokenModeResolver;
import io.awspring.cloud.verifiedpermissions.security.VerifiedPermissionsAuthorizer;
import io.awspring.cloud.verifiedpermissions.security.method.AvpPostAuthorize;
import io.awspring.cloud.verifiedpermissions.security.method.AvpPreAuthorize;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.Ordered;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.authorization.method.AuthorizationInterceptorsOrder;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import software.amazon.awssdk.services.verifiedpermissions.VerifiedPermissionsClient;
import software.amazon.awssdk.services.verifiedpermissions.model.Decision;
import software.amazon.awssdk.services.verifiedpermissions.model.IsAuthorizedRequest;
import software.amazon.awssdk.services.verifiedpermissions.model.IsAuthorizedResponse;

/**
 * Tests for {@link VerifiedPermissionsAutoConfiguration}.
 *
 * @author Matej Nedic
 */
class VerifiedPermissionsAutoConfigurationTest {

	private static final String PRE_AUTHORIZE_ADVISOR = "preAuthorizeAuthorizationMethodInterceptor";

	private static final String POST_AUTHORIZE_ADVISOR = "postAuthorizeAuthorizationMethodInterceptor";

	private static final String POST_FILTER_ADVISOR = "postFilterAuthorizationMethodInterceptor";

	private static final AutoConfigurations CONFIGURATIONS = AutoConfigurations.of(AopAutoConfiguration.class,
			AwsAutoConfiguration.class, RegionProviderAutoConfiguration.class,
			CredentialsProviderAutoConfiguration.class, VerifiedPermissionsAutoConfiguration.class,
			VerifiedPermissionsSecurityAutoConfiguration.class,
			VerifiedPermissionsMethodSecurityAutoConfiguration.class);

	private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
			.withPropertyValues("spring.cloud.aws.region.static:eu-west-1",
					"spring.cloud.aws.verified-permissions.policy-store-id:policy-store-alias/photos",
					"spring.cloud.aws.verified-permissions.namespace:PhotoFlash")
			.withConfiguration(CONFIGURATIONS);

	private final ReactiveWebApplicationContextRunner reactiveContextRunner = new ReactiveWebApplicationContextRunner()
			.withPropertyValues("spring.cloud.aws.region.static:eu-west-1",
					"spring.cloud.aws.verified-permissions.policy-store-id:ps-1")
			.withConfiguration(CONFIGURATIONS);

	@AfterEach
	void clearSecurityContext() {
		SecurityContextHolder.clearContext();
	}

	@Test
	void createsBlockingBeans() {
		contextRunner.run(context -> {
			assertThat(context).hasSingleBean(VerifiedPermissionsClient.class);
			assertThat(context).hasSingleBean(VerifiedPermissionsTemplate.class);
			assertThat(context).hasSingleBean(DefaultPrincipalResolver.class);
			assertThat(context).getBean("avp").isInstanceOf(VerifiedPermissionsAuthorizer.class);
			PolicyStoreTarget target = context.getBean(PolicyStoreResolver.class).resolve(null);
			assertThat(target.policyStoreId()).isEqualTo("policy-store-alias/photos");
		});
	}

	@Test
	void directOperationsWorkWithoutSpringSecurity() {
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		when(client.isAuthorized(any(IsAuthorizedRequest.class)))
				.thenReturn(IsAuthorizedResponse.builder().decision(Decision.ALLOW).build());
		contextRunner
				.withClassLoader(new FilteredClassLoader(
						(Predicate<String>) name -> name.startsWith("org.springframework.security.")))
				.withBean(VerifiedPermissionsClient.class, () -> client).run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context).hasSingleBean(VerifiedPermissionsOperations.class);
					assertThat(context).doesNotHaveBean("avp");

					VerifiedPermissionsOperations operations = context.getBean(VerifiedPermissionsOperations.class);
					AuthorizationRequest request = AuthorizationRequest.of(
							PrincipalSource.entity(EntityRef.of("User", "alice")), "ViewPhoto",
							EntityRef.of("Photo", "1"));
					AuthorizationOutcome outcome = operations
							.authorize(new PolicyStoreTarget("policy-store-alias/photos", "PhotoFlash"), request);

					assertThat(outcome.allowed()).isTrue();
				});
	}

	@Test
	void failsWithoutPolicyStore() {
		new ApplicationContextRunner().withPropertyValues("spring.cloud.aws.region.static:eu-west-1")
				.withConfiguration(CONFIGURATIONS).run(context -> {
					assertThat(context).hasFailed();
					assertThat(context.getStartupFailure()).rootCause()
							.hasMessageContaining("spring.cloud.aws.verified-permissions.policy-store-id");
				});
	}

	@Test
	void passesConfiguredAwsDomainStringsThrough() {
		contextRunner.withPropertyValues("spring.cloud.aws.verified-permissions.policy-store-id=",
				"spring.cloud.aws.verified-permissions.namespace= ",
				"spring.cloud.aws.verified-permissions.principal-entity-type=",
				"spring.cloud.aws.verified-permissions.group-entity-type=").run(context -> {
					assertThat(context).hasNotFailed();
					PolicyStoreTarget target = context.getBean(PolicyStoreResolver.class).resolve(null);
					assertThat(target.policyStoreId()).isEmpty();
					assertThat(target.namespace()).isEmpty();
				});
	}

	@Test
	void policyStoreIdIsOptionalWithACustomPolicyStoreResolver() {
		new ApplicationContextRunner().withPropertyValues("spring.cloud.aws.region.static:eu-west-1")
				.withConfiguration(CONFIGURATIONS)
				.withBean(PolicyStoreResolver.class, () -> call -> new PolicyStoreTarget("tenant-store", null))
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context).hasBean("avp");
				});
	}

	@Test
	void policyStoreIdIsOptionalForTheOperationsApiWithoutSpringSecurity() {
		new ApplicationContextRunner().withPropertyValues("spring.cloud.aws.region.static:eu-west-1")
				.withConfiguration(CONFIGURATIONS).withClassLoader(new FilteredClassLoader(
						(Predicate<String>) name -> name.startsWith("org.springframework.security.")))
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context).hasSingleBean(VerifiedPermissionsOperations.class);
				});
	}

	@Test
	void backsOffWhenTheVerifiedPermissionsModuleIsAbsent() {
		FilteredClassLoader withoutModule = new FilteredClassLoader("io.awspring.cloud.verifiedpermissions.");
		new ApplicationContextRunner().withPropertyValues("spring.cloud.aws.region.static:eu-west-1")
				.withConfiguration(CONFIGURATIONS).withClassLoader(withoutModule).run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context).doesNotHaveBean("avp");
					assertThat(context).doesNotHaveBean(VerifiedPermissionsSecurityAutoConfiguration.class);
					assertThat(context).doesNotHaveBean(VerifiedPermissionsMethodSecurityAutoConfiguration.class);
				});
		new ReactiveWebApplicationContextRunner().withPropertyValues("spring.cloud.aws.region.static:eu-west-1")
				.withConfiguration(CONFIGURATIONS).withClassLoader(withoutModule)
				.run(context -> assertThat(context).hasNotFailed());
	}

	@Test
	void canBeDisabled() {
		contextRunner.withPropertyValues("spring.cloud.aws.verified-permissions.enabled:false").run(context -> {
			assertThat(context).doesNotHaveBean(VerifiedPermissionsClient.class);
			assertThat(context).doesNotHaveBean("avp");
		});
	}

	@Test
	void methodSecurityCanBeDisabledWithoutDisablingAuthorizer() {
		contextRunner.withPropertyValues("spring.cloud.aws.verified-permissions.method-security.enabled:false")
				.run(context -> {
					assertThat(context).hasSingleBean(VerifiedPermissionsTemplate.class);
					assertThat(context).getBean("avp").isInstanceOf(VerifiedPermissionsAuthorizer.class);
					assertThat(context).hasSingleBean(PrincipalResolver.class);
					assertThat(context).hasSingleBean(PolicyStoreResolver.class);
					assertThat(context).hasSingleBean(TokenModeResolver.class);
					assertThat(context).doesNotHaveBean("avpPreAuthorizeAdvisor");
					assertThat(context).doesNotHaveBean("avpPostAuthorizeAdvisor");
					assertThat(context).doesNotHaveBean("avpPostFilterAdvisor");
				});
	}

	@Test
	void usesCustomEndpoint() {
		contextRunner.withPropertyValues("spring.cloud.aws.verified-permissions.endpoint:http://localhost:8090")
				.run(context -> {
					ConfiguredAwsClient client = new ConfiguredAwsClient(
							context.getBean(VerifiedPermissionsClient.class));
					assertThat(client.getEndpoint()).isEqualTo(URI.create("http://localhost:8090"));
					assertThat(client.isEndpointOverridden()).isTrue();
				});
	}

	@Test
	void appliesClientCustomizer() {
		contextRunner
				.withBean(VerifiedPermissionsClientCustomizer.class,
						() -> builder -> builder.endpointOverride(URI.create("http://customized:4566")))
				.run(context -> {
					ConfiguredAwsClient client = new ConfiguredAwsClient(
							context.getBean(VerifiedPermissionsClient.class));
					assertThat(client.getEndpoint()).isEqualTo(URI.create("http://customized:4566"));
				});
	}

	@Test
	void annotationsWorkEndToEndOnBlockingStack() {
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		when(client.isAuthorized(any(IsAuthorizedRequest.class))).thenAnswer(invocation -> {
			IsAuthorizedRequest request = invocation.getArgument(0);
			return IsAuthorizedResponse.builder()
					.decision("1".equals(request.resource().entityId()) ? Decision.ALLOW : Decision.DENY).build();
		});
		contextRunner.withBean(VerifiedPermissionsClient.class, () -> client)
				.withUserConfiguration(BlockingSecurityConfig.class).run(context -> {
					SecurityContextHolder.getContext()
							.setAuthentication(new TestingAuthenticationToken("alice", "pw", "ROLE_USER"));
					BlockingPhotoService service = context.getBean(BlockingPhotoService.class);

					assertThat(service.delete("1")).isEqualTo("deleted 1");
					assertThatThrownBy(() -> service.delete("2")).isInstanceOf(AuthorizationDeniedException.class);

					ArgumentCaptor<IsAuthorizedRequest> captor = ArgumentCaptor.forClass(IsAuthorizedRequest.class);
					verify(client, times(2)).isAuthorized(captor.capture());
					IsAuthorizedRequest sent = captor.getAllValues().get(0);
					assertThat(sent.policyStoreId()).isEqualTo("policy-store-alias/photos");
					assertThat(sent.principal().entityType()).isEqualTo("PhotoFlash::User");
					assertThat(sent.principal().entityId()).isEqualTo("alice");
					assertThat(sent.action().actionType()).isEqualTo("PhotoFlash::Action");
					assertThat(sent.action().actionId()).isEqualTo("DeletePhoto");
					assertThat(sent.resource().entityType()).isEqualTo("PhotoFlash::Photo");
				});
	}

	@Test
	void postAuthorizeCanAbstainForNullResourceId() {
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		contextRunner
				.withPropertyValues(
						"spring.cloud.aws.verified-permissions.method-security.deny-null-post-resource:false")
				.withBean(VerifiedPermissionsClient.class, () -> client)
				.withUserConfiguration(BlockingSecurityConfig.class).run(context -> {
					SecurityContextHolder.getContext()
							.setAuthentication(new TestingAuthenticationToken("alice", "pw", "ROLE_USER"));

					assertThat(context.getBean(BlockingPhotoService.class).findNothingById()).isNull();
					verify(client, times(0)).isAuthorized(any(IsAuthorizedRequest.class));
				});
	}

	@Test
	void methodSecurityPositiveOffsetIsAppliedToAvpAdvisors() {
		assertAdvisorOrders(PositiveOffsetSecurityConfig.class);
	}

	@Test
	void methodSecurityNegativeOffsetIsAppliedToAvpAdvisors() {
		assertAdvisorOrders(NegativeOffsetSecurityConfig.class);
	}

	@Test
	void annotationsWorkWithoutEnableMethodSecurityAndUseCustomContextStrategy() {
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		when(client.isAuthorized(any(IsAuthorizedRequest.class))).thenAnswer(invocation -> {
			IsAuthorizedRequest request = invocation.getArgument(0);
			return IsAuthorizedResponse.builder()
					.decision("1".equals(request.resource().entityId()) ? Decision.ALLOW : Decision.DENY).build();
		});
		SecurityContext securityContext = mock(SecurityContext.class);
		when(securityContext.getAuthentication())
				.thenReturn(new TestingAuthenticationToken("custom-user", "pw", "ROLE_USER"));
		SecurityContextHolderStrategy strategy = mock(SecurityContextHolderStrategy.class);
		when(strategy.getContext()).thenReturn(securityContext);
		when(strategy.getDeferredContext()).thenReturn(() -> securityContext);

		contextRunner.withBean(VerifiedPermissionsClient.class, () -> client)
				.withBean(SecurityContextHolderStrategy.class, () -> strategy)
				.withUserConfiguration(AvpOnlySecurityConfig.class).run(context -> {
					assertThat(context.getBean("avpPreAuthorizeAdvisor", Ordered.class).getOrder())
							.isEqualTo(AuthorizationInterceptorsOrder.PRE_AUTHORIZE.getOrder() + 1);
					assertThat(context.getBean("avpPostAuthorizeAdvisor", Ordered.class).getOrder())
							.isEqualTo(AuthorizationInterceptorsOrder.POST_AUTHORIZE.getOrder() - 1);
					assertThat(context.getBean("avpPostFilterAdvisor", Ordered.class).getOrder())
							.isEqualTo(AuthorizationInterceptorsOrder.POST_FILTER.getOrder() - 1);
					AvpOnlyPhotoService service = context.getBean(AvpOnlyPhotoService.class);

					assertThat(service.delete("1")).isEqualTo("deleted 1");
					assertThatThrownBy(() -> service.delete("2")).isInstanceOf(AuthorizationDeniedException.class);
					assertThat(context.getBean(VerifiedPermissionsAuthorizer.class).isAuthorized("DeletePhoto", "Photo",
							"1")).isTrue();

					ArgumentCaptor<IsAuthorizedRequest> captor = ArgumentCaptor.forClass(IsAuthorizedRequest.class);
					verify(client, times(3)).isAuthorized(captor.capture());
					assertThat(captor.getAllValues())
							.allSatisfy(request -> assertThat(request.principal().entityId()).isEqualTo("custom-user"));
				});
	}

	@Test
	void customAuthorizerBeanReplacesDefaultRegardlessOfBeanName() {
		VerifiedPermissionsAuthorizer custom = mock(VerifiedPermissionsAuthorizer.class);
		contextRunner.withBean("customAuthorizer", VerifiedPermissionsAuthorizer.class, () -> custom).run(context -> {
			assertThat(context).hasSingleBean(VerifiedPermissionsAuthorizer.class);
			assertThat(context.getBean(VerifiedPermissionsAuthorizer.class)).isSameAs(custom);
			assertThat(context.getBean("avp")).isSameAs(custom);
		});
	}

	@Test
	void customAuthorizerDoesNotRequireDefaultPolicyStoreConfiguration() {
		VerifiedPermissionsAuthorizer custom = mock(VerifiedPermissionsAuthorizer.class);
		new ApplicationContextRunner().withPropertyValues("spring.cloud.aws.region.static:eu-west-1")
				.withConfiguration(CONFIGURATIONS)
				.withBean("customAuthorizer", VerifiedPermissionsAuthorizer.class, () -> custom).run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context.getBean("avp")).isSameAs(custom);
				});
	}

	@Test
	void primaryCustomAuthorizerReceivesAvpAlias() {
		contextRunner.withUserConfiguration(MultipleAuthorizersWithPrimary.class).run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context.getBean("avp")).isSameAs(context.getBean("primaryAuthorizer"));
		});
	}

	@Test
	void ambiguousCustomAuthorizersFailAtStartup() {
		contextRunner.withUserConfiguration(AmbiguousAuthorizers.class).run(context -> {
			assertThat(context).hasFailed();
			assertThat(context.getStartupFailure()).hasMessageContaining("Multiple VerifiedPermissionsAuthorizer beans")
					.hasMessageContaining("Name one 'avp' or mark exactly one @Primary");
		});
	}

	@Test
	void unrelatedAvpBeanFailsAtStartup() {
		contextRunner.withUserConfiguration(UnrelatedAvpBean.class).run(context -> {
			assertThat(context).hasFailed();
			assertThat(context.getStartupFailure()).hasMessageContaining("Bean named 'avp' must be a")
					.hasMessageContaining("VerifiedPermissionsAuthorizer");
		});
	}

	@Test
	void rejectsInvalidBounds() {
		contextRunner.withPropertyValues("spring.cloud.aws.verified-permissions.entity-loading.max-depth:-1")
				.run(context -> assertThat(context).getFailure().rootCause().hasMessageContaining("maxDepth"));
		contextRunner.withPropertyValues("spring.cloud.aws.verified-permissions.cache.ttl:0s")
				.run(context -> assertThat(context).getFailure().rootCause().hasMessageContaining("ttl"));
		contextRunner.withPropertyValues("spring.cloud.aws.verified-permissions.cache.max-size:0")
				.run(context -> assertThat(context).getFailure().rootCause().hasMessageContaining("maxSize"));
		contextRunner.withPropertyValues("spring.cloud.aws.verified-permissions.cache.token-expiry-skew:-1s")
				.run(context -> assertThat(context).getFailure().rootCause().hasMessageContaining("tokenExpirySkew"));
	}

	@Test
	void bindsRenamedPropertiesAndDefaults() {
		contextRunner.run(context -> {
			VerifiedPermissionsProperties properties = context.getBean(VerifiedPermissionsProperties.class);
			assertThat(properties.getTokenMode()).isEqualTo(TokenMode.ENTITY);
			assertThat(properties.getRequestDeduplication().isEnabled()).isTrue();
			assertThat(properties.getEntityLoading().getMaxDepth()).isEqualTo(2);
		});
		contextRunner.withPropertyValues("spring.cloud.aws.verified-permissions.token-mode:entity",
				"spring.cloud.aws.verified-permissions.request-deduplication.enabled:false",
				"spring.cloud.aws.verified-permissions.entity-loading.max-depth:3").run(context -> {
					VerifiedPermissionsProperties properties = context.getBean(VerifiedPermissionsProperties.class);
					assertThat(properties.getTokenMode()).isEqualTo(TokenMode.ENTITY);
					assertThat(properties.getRequestDeduplication().isEnabled()).isFalse();
					assertThat(properties.getEntityLoading().getMaxDepth()).isEqualTo(3);
				});
	}

	@Test
	void configuredMaxDepthLimitsEntityLoading() {
		EntityLoader hierarchy = new EntityLoader() {
			@Override
			public boolean supports(EntityRef ref) {
				return ref.type().equals("Photo") || ref.type().equals("Album");
			}

			@Override
			public Map<EntityRef, Entity> loadAll(Set<EntityRef> refs, EntityLoadContext context) {
				Map<EntityRef, Entity> result = new LinkedHashMap<>();
				refs.forEach(ref -> result.put(ref, new Entity(ref, Map.of(),
						ref.type().equals("Photo") ? Set.of(EntityRef.of("Album", "a1")) : Set.of())));
				return result;
			}
		};
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		when(client.isAuthorized(any(IsAuthorizedRequest.class)))
				.thenReturn(IsAuthorizedResponse.builder().decision(Decision.ALLOW).build());
		contextRunner.withPropertyValues("spring.cloud.aws.verified-permissions.entity-loading.max-depth:0")
				.withBean(VerifiedPermissionsClient.class, () -> client).withBean(EntityLoader.class, () -> hierarchy)
				.run(context -> {
					VerifiedPermissionsAuthorizer authorizer = context.getBean(VerifiedPermissionsAuthorizer.class);
					TestingAuthenticationToken alice = new TestingAuthenticationToken("alice", "pw", List.of());
					alice.setAuthenticated(true);

					authorizer.authorize(alice, "ViewPhoto", EntityRef.of("Photo", "1"), Map.of());
					authorizer.authorize(alice,
							new AuthorizationQuery("ViewPhoto", EntityRef.of("Photo", "1"), Map.of(), null)
									.withMaxDepth(1),
							null, TokenModeOverride.DEFAULT);

					ArgumentCaptor<IsAuthorizedRequest> captor = ArgumentCaptor.forClass(IsAuthorizedRequest.class);
					verify(client, times(2)).isAuthorized(captor.capture());
					assertThat(captor.getAllValues().get(0).entities().entityList())
							.extracting(item -> item.identifier().entityType())
							.containsExactlyInAnyOrder("PhotoFlash::User", "PhotoFlash::Photo");
					assertThat(captor.getAllValues().get(1).entities().entityList())
							.extracting(item -> item.identifier().entityType())
							.containsExactlyInAnyOrder("PhotoFlash::User", "PhotoFlash::Photo", "PhotoFlash::Album");
				});
	}

	@Test
	void doesNotExposeTheRequestFactoryAsABean() {
		contextRunner.run(context -> assertThat(context).doesNotHaveBean(VerifiedPermissionsRequestFactory.class));
	}

	@Test
	void crossRequestCacheIsDisabledByDefault() {
		contextRunner.run(context -> assertThat(context).hasSingleBean(NoOpDecisionCache.class));
	}

	@Test
	void selectsCaffeineCacheByDefaultWhenEnabled() {
		contextRunner.withPropertyValues("spring.cloud.aws.verified-permissions.cache.enabled:true")
				.run(context -> assertThat(context).hasSingleBean(CaffeineDecisionCache.class));
	}

	@Test
	void enabledCacheWithoutCaffeineFailsWithActionableError() {
		contextRunner.withClassLoader(new FilteredClassLoader(Caffeine.class))
				.withPropertyValues("spring.cloud.aws.verified-permissions.cache.enabled:true")
				.run(context -> assertThat(context).getFailure().rootCause()
						.isInstanceOf(InvalidConfigurationPropertyValueException.class)
						.hasMessageContaining("spring.cloud.aws.verified-permissions.cache.enabled")
						.hasMessageContaining("com.github.ben-manes.caffeine:caffeine")
						.hasMessageContaining("cache.enabled=false").hasMessageContaining("custom DecisionCache bean"));
	}

	@Test
	void reactiveApplicationFailsInsteadOfRunningMethodsUnchecked() {
		reactiveContextRunner
				.run(context -> assertThat(context).getFailure().rootCause().isInstanceOf(IllegalStateException.class)
						.hasMessageContaining("does not support reactive web applications"));
	}

	@Test
	void reactiveApplicationStartsWithAuthorizerWhenMethodSecurityIsDisabled() {
		reactiveContextRunner.withPropertyValues("spring.cloud.aws.verified-permissions.method-security.enabled:false")
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context).getBean("avp").isInstanceOf(VerifiedPermissionsAuthorizer.class);
				});
	}

	@Test
	void missingCaffeineIsIgnoredWhileCacheIsDisabled() {
		contextRunner.withClassLoader(new FilteredClassLoader(Caffeine.class))
				.run(context -> assertThat(context).hasSingleBean(NoOpDecisionCache.class));
	}

	@Test
	void customDecisionCacheReplacesMissingCaffeine() {
		DecisionCache custom = new NoOpDecisionCache();
		contextRunner.withClassLoader(new FilteredClassLoader(Caffeine.class))
				.withPropertyValues("spring.cloud.aws.verified-permissions.cache.enabled:true")
				.withBean(DecisionCache.class, () -> custom)
				.run(context -> assertThat(context.getBean(DecisionCache.class)).isSameAs(custom));
	}

	@Test
	void customDecisionCacheOverridesBuiltInCache() {
		DecisionCache custom = new NoOpDecisionCache();
		contextRunner.withPropertyValues("spring.cloud.aws.verified-permissions.cache.enabled:true")
				.withBean(DecisionCache.class, () -> custom)
				.run(context -> assertThat(context.getBean(DecisionCache.class)).isSameAs(custom));
	}

	private void assertAdvisorOrders(Class<?> configuration) {
		contextRunner.withUserConfiguration(configuration).run(context -> {
			assertThat(context.getBean("avpPreAuthorizeAdvisor", Ordered.class).getOrder())
					.isEqualTo(context.getBean(PRE_AUTHORIZE_ADVISOR, Ordered.class).getOrder() + 1);
			assertThat(context.getBean("avpPostAuthorizeAdvisor", Ordered.class).getOrder())
					.isEqualTo(context.getBean(POST_AUTHORIZE_ADVISOR, Ordered.class).getOrder() - 1);
			assertThat(context.getBean("avpPostFilterAdvisor", Ordered.class).getOrder())
					.isEqualTo(context.getBean(POST_FILTER_ADVISOR, Ordered.class).getOrder() - 1);
		});
	}

	@Configuration(proxyBeanMethods = false)
	static class UnrelatedAvpBean {

		@Bean("avp")
		Object unrelatedAvp() {
			return new Object();
		}

		@Bean
		VerifiedPermissionsAuthorizer customAuthorizer() {
			return mock(VerifiedPermissionsAuthorizer.class);
		}
	}

	@Configuration(proxyBeanMethods = false)
	static class MultipleAuthorizersWithPrimary {

		@Bean
		VerifiedPermissionsAuthorizer secondaryAuthorizer() {
			return mock(VerifiedPermissionsAuthorizer.class);
		}

		@Bean
		@Primary
		VerifiedPermissionsAuthorizer primaryAuthorizer() {
			return mock(VerifiedPermissionsAuthorizer.class);
		}
	}

	@Configuration(proxyBeanMethods = false)
	static class AmbiguousAuthorizers {

		@Bean
		VerifiedPermissionsAuthorizer firstAuthorizer() {
			return mock(VerifiedPermissionsAuthorizer.class);
		}

		@Bean
		VerifiedPermissionsAuthorizer secondAuthorizer() {
			return mock(VerifiedPermissionsAuthorizer.class);
		}
	}

	@Configuration(proxyBeanMethods = false)
	static class AvpOnlySecurityConfig {

		@Bean
		AvpOnlyPhotoService avpOnlyPhotoService() {
			return new AvpOnlyPhotoService();
		}
	}

	static class AvpOnlyPhotoService {

		@AvpPreAuthorize(action = "DeletePhoto", resourceType = "Photo", resourceId = "#id")
		public String delete(String id) {
			return "deleted " + id;
		}
	}

	@Configuration(proxyBeanMethods = false)
	@EnableMethodSecurity(offset = 37)
	static class PositiveOffsetSecurityConfig {
	}

	@Configuration(proxyBeanMethods = false)
	@EnableMethodSecurity(offset = -37)
	static class NegativeOffsetSecurityConfig {
	}

	@Configuration(proxyBeanMethods = false)
	@EnableMethodSecurity
	static class BlockingSecurityConfig {

		@Bean
		BlockingPhotoService blockingPhotoService() {
			return new BlockingPhotoService();
		}
	}

	static class BlockingPhotoService {

		@AvpPreAuthorize(action = "DeletePhoto", resourceType = "Photo", resourceId = "#id")
		public String delete(String id) {
			return "deleted " + id;
		}

		@AvpPostAuthorize(action = "ViewPhoto", resourceType = "Photo", resourceId = "returnObject?.id")
		public EntityRef findNothingById() {
			return null;
		}
	}
}
