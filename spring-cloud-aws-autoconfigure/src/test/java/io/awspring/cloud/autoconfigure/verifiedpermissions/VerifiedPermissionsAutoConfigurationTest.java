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
import io.awspring.cloud.verifiedpermissions.mapping.AnnotatedEntityResolver;
import io.awspring.cloud.verifiedpermissions.mapping.AvpAttribute;
import io.awspring.cloud.verifiedpermissions.mapping.AvpEntity;
import io.awspring.cloud.verifiedpermissions.mapping.AvpEntityId;
import io.awspring.cloud.verifiedpermissions.mapping.EntityResolver;
import io.awspring.cloud.verifiedpermissions.security.AvpAuthorizationResult;
import io.awspring.cloud.verifiedpermissions.security.DefaultPrincipalResolver;
import io.awspring.cloud.verifiedpermissions.security.PrincipalResolver;
import io.awspring.cloud.verifiedpermissions.security.TokenMode;
import io.awspring.cloud.verifiedpermissions.security.VerifiedPermissionsAuthorizer;
import io.awspring.cloud.verifiedpermissions.security.method.AvpPostAuthorize;
import io.awspring.cloud.verifiedpermissions.security.method.AvpPreAuthorize;
import java.io.Serializable;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import org.aopalliance.intercept.MethodInvocation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.Ordered;
import org.springframework.security.access.PermissionEvaluator;
import org.springframework.security.access.hierarchicalroles.RoleHierarchy;
import org.springframework.security.access.hierarchicalroles.RoleHierarchyImpl;
import org.springframework.security.authentication.AuthenticationTrustResolver;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.authorization.AuthorizationEventPublisher;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.authorization.SpringAuthorizationEventPublisher;
import org.springframework.security.authorization.event.AuthorizationDeniedEvent;
import org.springframework.security.authorization.method.AuthorizationInterceptorsOrder;
import org.springframework.security.authorization.method.AuthorizeReturnObject;
import org.springframework.security.authorization.method.HandleAuthorizationDenied;
import org.springframework.security.authorization.method.MethodAuthorizationDeniedHandler;
import org.springframework.security.authorization.method.MethodInvocationResult;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.core.GrantedAuthorityDefaults;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import software.amazon.awssdk.services.verifiedpermissions.VerifiedPermissionsClient;
import software.amazon.awssdk.services.verifiedpermissions.model.ActionIdentifier;
import software.amazon.awssdk.services.verifiedpermissions.model.Decision;
import software.amazon.awssdk.services.verifiedpermissions.model.EntityIdentifier;
import software.amazon.awssdk.services.verifiedpermissions.model.IsAuthorizedRequest;
import software.amazon.awssdk.services.verifiedpermissions.model.IsAuthorizedResponse;
import software.amazon.awssdk.services.verifiedpermissions.model.IsAuthorizedWithTokenRequest;
import software.amazon.awssdk.services.verifiedpermissions.model.IsAuthorizedWithTokenResponse;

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
		});
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		when(client.isAuthorized(any(IsAuthorizedRequest.class)))
				.thenReturn(IsAuthorizedResponse.builder().decision(Decision.ALLOW).build());
		contextRunner.withBean(VerifiedPermissionsClient.class, () -> client).run(context -> {
			TestingAuthenticationToken alice = new TestingAuthenticationToken("alice", "pw", List.of());
			alice.setAuthenticated(true);

			context.getBean("avp", VerifiedPermissionsAuthorizer.class).authorize(alice, "ViewPhoto",
					EntityRef.of("Photo", "1"), Map.of());

			ArgumentCaptor<IsAuthorizedRequest> captor = ArgumentCaptor.forClass(IsAuthorizedRequest.class);
			verify(client).isAuthorized(captor.capture());
			assertThat(captor.getValue().policyStoreId()).isEqualTo("policy-store-alias/photos");
			assertThat(captor.getValue().resource().entityType()).isEqualTo("PhotoFlash::Photo");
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
	void rejectsABlankPolicyStoreIdOrNamespace() {
		contextRunner.withPropertyValues("spring.cloud.aws.verified-permissions.policy-store-id=").run(context -> {
			assertThat(context).hasFailed();
			assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("policyStoreId");
		});
		// TestPropertyValues trims values, so the blank namespace is bound as an empty string
		contextRunner.withPropertyValues("spring.cloud.aws.verified-permissions.namespace= ").run(context -> {
			assertThat(context).hasFailed();
			assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("namespace");
		});
	}

	@Test
	void configuresTheRequestFactoryFromProperties() {
		contextRunner.run(context -> {
			VerifiedPermissionsRequestFactory factory = context.getBean(VerifiedPermissionsRequestFactory.class);
			VerifiedPermissionsProperties properties = context.getBean(VerifiedPermissionsProperties.class);
			assertThat(properties.getMaxBatchSize())
					.isEqualTo(VerifiedPermissionsRequestFactory.DEFAULT_MAX_BATCH_SIZE);
			assertThat(properties.getDatetimePattern())
					.isEqualTo(VerifiedPermissionsRequestFactory.DEFAULT_DATETIME_PATTERN);
			assertThat(factory.getMaxBatchSize()).isEqualTo(VerifiedPermissionsRequestFactory.DEFAULT_MAX_BATCH_SIZE);
			assertThat(factory.attributeValue(new PolicyStoreTarget("ps", null),
					Instant.parse("2026-03-01T01:30:00.123456Z"), "context.at").datetime())
					.isEqualTo("2026-03-01T01:30:00.123Z");
		});
		contextRunner
				.withPropertyValues("spring.cloud.aws.verified-permissions.max-batch-size=50",
						"spring.cloud.aws.verified-permissions.datetime-pattern=uuuu-MM-dd'T'HH:mm:ssXXX")
				.run(context -> {
					VerifiedPermissionsRequestFactory factory = context
							.getBean(VerifiedPermissionsRequestFactory.class);
					assertThat(factory.getMaxBatchSize()).isEqualTo(50);
					assertThat(factory.attributeValue(new PolicyStoreTarget("ps", null),
							Instant.parse("2026-03-01T01:30:00.123Z"), "context.at").datetime())
							.isEqualTo("2026-03-01T01:30:00Z");
				});
	}

	@Test
	void rejectsAnInvalidMaxBatchSizeOrDatetimePattern() {
		contextRunner.withPropertyValues("spring.cloud.aws.verified-permissions.max-batch-size=0").run(context -> {
			assertThat(context).hasFailed();
			assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("maxBatchSize");
		});
		contextRunner.withPropertyValues("spring.cloud.aws.verified-permissions.datetime-pattern=uuuu-MM-dd{")
				.run(context -> {
					assertThat(context).hasFailed();
					assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("datetimePattern");
				});
	}

	@Test
	void passesConfiguredAwsDomainStringsThrough() {
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		when(client.isAuthorized(any(IsAuthorizedRequest.class)))
				.thenReturn(IsAuthorizedResponse.builder().decision(Decision.ALLOW).build());
		contextRunner
				.withPropertyValues("spring.cloud.aws.verified-permissions.principal-entity-type=",
						"spring.cloud.aws.verified-permissions.group-entity-type=")
				.withBean(VerifiedPermissionsClient.class, () -> client).run(context -> {
					assertThat(context).hasNotFailed();
					TestingAuthenticationToken alice = new TestingAuthenticationToken("alice", "pw", "ROLE_USER");

					context.getBean("avp", VerifiedPermissionsAuthorizer.class).authorize(alice, "ViewPhoto",
							EntityRef.of("Photo", "1"), Map.of());

					ArgumentCaptor<IsAuthorizedRequest> captor = ArgumentCaptor.forClass(IsAuthorizedRequest.class);
					verify(client).isAuthorized(captor.capture());
					IsAuthorizedRequest sent = captor.getValue();
					assertThat(sent.policyStoreId()).isEqualTo("policy-store-alias/photos");
					assertThat(sent.principal().entityType()).isEqualTo("PhotoFlash::");
					assertThat(sent.principal().entityId()).isEqualTo("alice");
					assertThat(sent.entities().entityList()).singleElement()
							.satisfies(principal -> assertThat(principal.parents()).singleElement().satisfies(group -> {
								assertThat(group.entityType()).isEqualTo("PhotoFlash::");
								assertThat(group.entityId()).isEqualTo("USER");
							}));
				});
	}

	@Test
	void avpAliasIgnoresAnAvpBeanOfTheParentContext() {
		VerifiedPermissionsAuthorizer parentAuthorizer = mock(VerifiedPermissionsAuthorizer.class);
		VerifiedPermissionsAuthorizer tenantAuthorizer = mock(VerifiedPermissionsAuthorizer.class);
		try (AnnotationConfigApplicationContext parent = new AnnotationConfigApplicationContext()) {
			parent.registerBean("avp", VerifiedPermissionsAuthorizer.class, () -> parentAuthorizer);
			parent.refresh();

			contextRunner.withParent(parent)
					.withBean("tenantAuthorizer", VerifiedPermissionsAuthorizer.class, () -> tenantAuthorizer)
					.run(context -> {
						assertThat(context).hasNotFailed();
						assertThat(context.getBean("avp")).isSameAs(tenantAuthorizer);
					});
		}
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
	void avpAnnotationsApplyToObjectsReturnedFromAuthorizeReturnObjectMethods() {
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		when(client.isAuthorized(any(IsAuthorizedRequest.class))).thenAnswer(invocation -> {
			IsAuthorizedRequest request = invocation.getArgument(0);
			return IsAuthorizedResponse.builder()
					.decision("1".equals(request.resource().entityId()) ? Decision.ALLOW : Decision.DENY).build();
		});
		contextRunner.withBean(VerifiedPermissionsClient.class, () -> client)
				.withUserConfiguration(ReturnObjectSecurityConfig.class).run(context -> {
					SecurityContextHolder.getContext()
							.setAuthentication(new TestingAuthenticationToken("alice", "pw", "ROLE_USER"));
					PhotoAlbum album = context.getBean(PhotoLibrary.class).album();

					assertThat(album.delete("1")).isEqualTo("deleted 1");
					assertThatThrownBy(() -> album.delete("2")).isInstanceOf(AuthorizationDeniedException.class);
					verify(client, times(2)).isAuthorized(any(IsAuthorizedRequest.class));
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
	void annotationsUseTheAuthorizerNamedAvpWhenSeveralAuthorizersExist() {
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		when(client.isAuthorized(any(IsAuthorizedRequest.class)))
				.thenReturn(IsAuthorizedResponse.builder().decision(Decision.ALLOW).build());
		SecurityContextHolder.getContext()
				.setAuthentication(new TestingAuthenticationToken("alice", "pw", "ROLE_USER"));

		contextRunner.withBean(VerifiedPermissionsClient.class, () -> client)
				.withUserConfiguration(NamedAvpAndBillingAuthorizers.class, AvpOnlySecurityConfig.class)
				.run(context -> {
					assertThat(context.getBean(AvpOnlyPhotoService.class).delete("1")).isEqualTo("deleted 1");

					ArgumentCaptor<IsAuthorizedRequest> captor = ArgumentCaptor.forClass(IsAuthorizedRequest.class);
					verify(client).isAuthorized(captor.capture());
					assertThat(captor.getValue().policyStoreId()).isEqualTo("policy-store-alias/photos");
				});
	}

	@Test
	void annotationsPublishAuthorizationEventsOnlyWithAnEventPublisherBean() {
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		when(client.isAuthorized(any(IsAuthorizedRequest.class)))
				.thenReturn(IsAuthorizedResponse.builder().decision(Decision.DENY).build());
		SecurityContextHolder.getContext()
				.setAuthentication(new TestingAuthenticationToken("alice", "pw", "ROLE_USER"));
		ApplicationContextRunner runner = contextRunner.withBean(VerifiedPermissionsClient.class, () -> client)
				.withUserConfiguration(AvpOnlySecurityConfig.class, DeniedEvents.class);

		runner.run(context -> {
			assertThatThrownBy(() -> context.getBean(AvpOnlyPhotoService.class).delete("1"))
					.isInstanceOf(AuthorizationDeniedException.class);
			assertThat(context.getBean(DeniedEvents.class).results).isEmpty();
		});
		runner.withUserConfiguration(EventPublisherConfig.class).run(context -> {
			assertThatThrownBy(() -> context.getBean(AvpOnlyPhotoService.class).delete("1"))
					.isInstanceOf(AuthorizationDeniedException.class);
			assertThat(context.getBean(DeniedEvents.class).results).singleElement()
					.isInstanceOf(AvpAuthorizationResult.class);
		});
	}

	@Test
	void handleAuthorizationDeniedHandlersAreBeans() {
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		when(client.isAuthorized(any(IsAuthorizedRequest.class)))
				.thenReturn(IsAuthorizedResponse.builder().decision(Decision.DENY).build());
		SecurityContextHolder.getContext()
				.setAuthentication(new TestingAuthenticationToken("alice", "pw", "ROLE_USER"));
		ApplicationContextRunner runner = contextRunner.withBean(VerifiedPermissionsClient.class, () -> client)
				.withBean(MaskingService.class);

		runner.withBean(MaskingDeniedHandler.class).run(context -> {
			assertThat(context.getBean(MaskingService.class).view("1")).isEqualTo("masked");
			assertThat(context.getBean(MaskingService.class).find("1")).isEqualTo("masked find");
		});
		runner.run(context -> {
			assertThatThrownBy(() -> context.getBean(MaskingService.class).view("1"))
					.isInstanceOf(NoSuchBeanDefinitionException.class).hasMessageContaining("MaskingDeniedHandler");
			verify(client, times(3)).isAuthorized(any(IsAuthorizedRequest.class));
		});
	}

	@Test
	void authorizerUsesTheAuthenticationTrustResolverBean() {
		AuthenticationTrustResolver trustResolver = mock(AuthenticationTrustResolver.class);
		TestingAuthenticationToken alice = new TestingAuthenticationToken("alice", "pw", "ROLE_USER");

		contextRunner.withBean(AuthenticationTrustResolver.class, () -> trustResolver).run(context -> {
			assertThat(context.getBean(VerifiedPermissionsAuthorizer.class).isAuthenticated(alice)).isFalse();
			verify(trustResolver).isAuthenticated(alice);
		});
	}

	@Test
	void expressionsAndPrincipalUseTheRoleHierarchyAndPermissionEvaluatorBeans() {
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		when(client.isAuthorized(any(IsAuthorizedRequest.class)))
				.thenReturn(IsAuthorizedResponse.builder().decision(Decision.ALLOW).build());
		SecurityContextHolder.getContext()
				.setAuthentication(new TestingAuthenticationToken("alice", "pw", "ROLE_ADMIN"));

		contextRunner.withBean(VerifiedPermissionsClient.class, () -> client).withBean(RoleContextService.class)
				.withBean(RoleHierarchy.class, () -> RoleHierarchyImpl.fromHierarchy("ROLE_ADMIN > ROLE_USER"))
				.withBean(PermissionEvaluator.class, AllowingPermissionEvaluator::new).run(context -> {
					context.getBean(RoleContextService.class).view("1");

					ArgumentCaptor<IsAuthorizedRequest> captor = ArgumentCaptor.forClass(IsAuthorizedRequest.class);
					verify(client).isAuthorized(captor.capture());
					assertThat(captor.getValue().context().contextMap().get("user").booleanValue()).isTrue();
					assertThat(captor.getValue().context().contextMap().get("read").booleanValue()).isTrue();
					assertThat(captor.getValue().entities().entityList())
							.filteredOn(item -> item.identifier().entityType().equals("PhotoFlash::User"))
							.singleElement().satisfies(principal -> assertThat(principal.parents())
									.extracting(EntityIdentifier::entityId).containsExactlyInAnyOrder("ADMIN", "USER"));
				});
	}

	@Test
	void expressionsUseTheGrantedAuthorityDefaultsRolePrefix() {
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		when(client.isAuthorized(any(IsAuthorizedRequest.class)))
				.thenReturn(IsAuthorizedResponse.builder().decision(Decision.ALLOW).build());
		SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("alice", "pw", "USER"));

		contextRunner.withBean(VerifiedPermissionsClient.class, () -> client).withBean(RoleContextService.class)
				.withBean(GrantedAuthorityDefaults.class, () -> new GrantedAuthorityDefaults("")).run(context -> {
					context.getBean(RoleContextService.class).view("1");

					ArgumentCaptor<IsAuthorizedRequest> captor = ArgumentCaptor.forClass(IsAuthorizedRequest.class);
					verify(client).isAuthorized(captor.capture());
					assertThat(captor.getValue().context().contextMap().get("user").booleanValue()).isTrue();
					assertThat(captor.getValue().context().contextMap().get("read").booleanValue()).isFalse();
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
	void bindsTokenModeAndItsDefault() {
		contextRunner.run(context -> {
			VerifiedPermissionsProperties properties = context.getBean(VerifiedPermissionsProperties.class);
			assertThat(properties.getTokenMode()).isEqualTo(TokenMode.ENTITY);
		});
		contextRunner.withPropertyValues("spring.cloud.aws.verified-permissions.token-mode:entity").run(context -> {
			VerifiedPermissionsProperties properties = context.getBean(VerifiedPermissionsProperties.class);
			assertThat(properties.getTokenMode()).isEqualTo(TokenMode.ENTITY);
		});
	}

	@Test
	void exposesTheRequestFactoryAsABean() {
		contextRunner.run(context -> assertThat(context).hasSingleBean(VerifiedPermissionsRequestFactory.class));
	}

	@Test
	void customRequestFactoryReplacesTheDefaultAndIsUsedForRequests() {
		AtomicInteger conversions = new AtomicInteger();
		VerifiedPermissionsRequestFactory requestFactory = new VerifiedPermissionsRequestFactory() {
			@Override
			protected ActionIdentifier action(PolicyStoreTarget target, String action, String actionType) {
				conversions.incrementAndGet();
				return super.action(target, action, actionType);
			}
		};
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		when(client.isAuthorized(any(IsAuthorizedRequest.class)))
				.thenReturn(IsAuthorizedResponse.builder().decision(Decision.ALLOW).build());

		contextRunner.withBean(VerifiedPermissionsClient.class, () -> client)
				.withBean(VerifiedPermissionsRequestFactory.class, () -> requestFactory).run(context -> {
					assertThat(context).hasSingleBean(VerifiedPermissionsRequestFactory.class);
					assertThat(context.getBean(VerifiedPermissionsRequestFactory.class)).isSameAs(requestFactory);
					TestingAuthenticationToken alice = new TestingAuthenticationToken("alice", "pw", List.of());
					alice.setAuthenticated(true);

					context.getBean(VerifiedPermissionsAuthorizer.class).authorize(alice, "ViewPhoto",
							EntityRef.of("Photo", "1"), Map.of());

					assertThat(conversions).hasValue(1);
				});
	}

	@Test
	void authorizerUsesTheFactoryOfACustomTemplate() {
		AtomicInteger conversions = new AtomicInteger();
		VerifiedPermissionsRequestFactory templateFactory = new VerifiedPermissionsRequestFactory() {
			@Override
			protected ActionIdentifier action(PolicyStoreTarget target, String action, String actionType) {
				conversions.incrementAndGet();
				return super.action(target, action, actionType);
			}
		};
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		when(client.isAuthorized(any(IsAuthorizedRequest.class)))
				.thenReturn(IsAuthorizedResponse.builder().decision(Decision.ALLOW).build());

		contextRunner.withBean(VerifiedPermissionsTemplate.class,
				() -> new VerifiedPermissionsTemplate(client, templateFactory)).run(context -> {
					TestingAuthenticationToken alice = new TestingAuthenticationToken("alice", "pw", List.of());
					alice.setAuthenticated(true);

					context.getBean(VerifiedPermissionsAuthorizer.class).authorize(alice, "ViewPhoto",
							EntityRef.of("Photo", "1"), Map.of());

					assertThat(conversions).as("request built with the template's factory").hasValue(1);
				});
	}

	@Test
	void configuredTokenModeReachesThePrincipalResolver() {
		AtomicReference<TokenMode> receivedTokenMode = new AtomicReference<>();
		PrincipalResolver resolver = (authentication, tokenMode) -> {
			receivedTokenMode.set(tokenMode);
			return PrincipalSource.accessToken("access-token-value");
		};
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		when(client.isAuthorizedWithToken(any(IsAuthorizedWithTokenRequest.class)))
				.thenReturn(IsAuthorizedWithTokenResponse.builder().decision(Decision.ALLOW).build());

		contextRunner.withPropertyValues("spring.cloud.aws.verified-permissions.token-mode:access-token")
				.withBean(VerifiedPermissionsClient.class, () -> client)
				.withBean(PrincipalResolver.class, () -> resolver).run(context -> {
					TestingAuthenticationToken alice = new TestingAuthenticationToken("alice", "pw", List.of());
					alice.setAuthenticated(true);

					assertThat(context.getBean(VerifiedPermissionsAuthorizer.class)
							.authorize(alice, "ViewPhoto", EntityRef.of("Photo", "1"), Map.of()).isGranted()).isTrue();

					assertThat(receivedTokenMode).hasValue(TokenMode.ACCESS_TOKEN);
					ArgumentCaptor<IsAuthorizedWithTokenRequest> captor = ArgumentCaptor
							.forClass(IsAuthorizedWithTokenRequest.class);
					verify(client).isAuthorizedWithToken(captor.capture());
					assertThat(captor.getValue().policyStoreId()).isEqualTo("policy-store-alias/photos");
					assertThat(captor.getValue().accessToken()).isEqualTo("access-token-value");
					verify(client, times(0)).isAuthorized(any(IsAuthorizedRequest.class));
				});
	}

	@Test
	void entityResolverBeansAndAnnotatedEntitiesAreMapped() {
		EntityResolver tenants = domainObject -> domainObject instanceof TenantId tenant
				? Entity.of(EntityRef.of("Tenant", tenant.value()))
				: null;
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		when(client.isAuthorized(any(IsAuthorizedRequest.class)))
				.thenReturn(IsAuthorizedResponse.builder().decision(Decision.ALLOW).build());

		contextRunner.withBean(VerifiedPermissionsClient.class, () -> client)
				.withBean(EntityResolver.class, () -> tenants).run(context -> {
					assertThat(context).hasSingleBean(AnnotatedEntityResolver.class);
					VerifiedPermissionsAuthorizer authorizer = context.getBean(VerifiedPermissionsAuthorizer.class);
					TestingAuthenticationToken alice = new TestingAuthenticationToken("alice", "pw", List.of());
					alice.setAuthenticated(true);

					authorizer.authorize(alice, "ViewTenant", new TenantId("t1"), Map.of());
					authorizer.authorize(alice, "ViewPhoto", new AnnotatedPhoto("1", "Sunset"), Map.of());

					ArgumentCaptor<IsAuthorizedRequest> captor = ArgumentCaptor.forClass(IsAuthorizedRequest.class);
					verify(client, times(2)).isAuthorized(captor.capture());
					IsAuthorizedRequest tenantRequest = captor.getAllValues().get(0);
					assertThat(tenantRequest.resource().entityType()).isEqualTo("PhotoFlash::Tenant");
					assertThat(tenantRequest.resource().entityId()).isEqualTo("t1");
					assertThat(tenantRequest.entities().entityList()).extracting(item -> item.identifier().entityType())
							.containsExactlyInAnyOrder("PhotoFlash::User", "PhotoFlash::Tenant");
					IsAuthorizedRequest photoRequest = captor.getAllValues().get(1);
					assertThat(photoRequest.resource().entityType()).isEqualTo("PhotoFlash::Photo");
					assertThat(photoRequest.resource().entityId()).isEqualTo("1");
					assertThat(photoRequest.entities().entityList())
							.filteredOn(item -> item.identifier().entityType().equals("PhotoFlash::Photo"))
							.singleElement()
							.satisfies(item -> assertThat(item.attributes().get("title").string()).isEqualTo("Sunset"));
				});
	}

	@Test
	void customPrincipalResolverReplacesTheDefault() {
		PrincipalResolver services = (authentication, tokenMode) -> PrincipalSource
				.entity(EntityRef.of("Service", "batch-job"));
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		when(client.isAuthorized(any(IsAuthorizedRequest.class)))
				.thenReturn(IsAuthorizedResponse.builder().decision(Decision.ALLOW).build());

		contextRunner.withBean(VerifiedPermissionsClient.class, () -> client)
				.withBean(PrincipalResolver.class, () -> services).run(context -> {
					assertThat(context).hasSingleBean(PrincipalResolver.class);
					assertThat(context).doesNotHaveBean(DefaultPrincipalResolver.class);
					TestingAuthenticationToken alice = new TestingAuthenticationToken("alice", "pw", List.of());
					alice.setAuthenticated(true);

					context.getBean(VerifiedPermissionsAuthorizer.class).authorize(alice, "ViewPhoto",
							EntityRef.of("Photo", "1"), Map.of());

					ArgumentCaptor<IsAuthorizedRequest> captor = ArgumentCaptor.forClass(IsAuthorizedRequest.class);
					verify(client).isAuthorized(captor.capture());
					assertThat(captor.getValue().principal().entityType()).isEqualTo("PhotoFlash::Service");
					assertThat(captor.getValue().principal().entityId()).isEqualTo("batch-job");
				});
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
	static class NamedAvpAndBillingAuthorizers {

		@Bean
		VerifiedPermissionsAuthorizer avp(VerifiedPermissionsOperations operations) {
			return new VerifiedPermissionsAuthorizer(operations,
					new PolicyStoreTarget("policy-store-alias/photos", "PhotoFlash"));
		}

		@Bean
		VerifiedPermissionsAuthorizer billingAuthorizer(VerifiedPermissionsOperations operations) {
			return new VerifiedPermissionsAuthorizer(operations,
					new PolicyStoreTarget("policy-store-alias/billing", "Billing"));
		}
	}

	@Configuration(proxyBeanMethods = false)
	static class EventPublisherConfig {

		@Bean
		AuthorizationEventPublisher authorizationEventPublisher(ApplicationEventPublisher publisher) {
			return new SpringAuthorizationEventPublisher(publisher);
		}
	}

	static class DeniedEvents implements ApplicationListener<AuthorizationDeniedEvent<?>> {

		final List<AuthorizationResult> results = new CopyOnWriteArrayList<>();

		@Override
		public void onApplicationEvent(AuthorizationDeniedEvent<?> event) {
			results.add(event.getAuthorizationResult());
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
	static class ReturnObjectSecurityConfig {

		@Bean
		PhotoLibrary photoLibrary() {
			return new PhotoLibrary();
		}
	}

	public static class PhotoLibrary {

		@AuthorizeReturnObject
		public PhotoAlbum album() {
			return new PhotoAlbum();
		}
	}

	public static class PhotoAlbum {

		@AvpPreAuthorize(action = "DeletePhoto", resourceType = "Photo", resourceId = "#id")
		public String delete(String id) {
			return "deleted " + id;
		}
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

	static class MaskingService {

		@AvpPreAuthorize(action = "ViewPhoto", resourceType = "Photo", resourceId = "#id")
		@HandleAuthorizationDenied(handlerClass = MaskingDeniedHandler.class)
		public String view(String id) {
			return "viewed " + id;
		}

		@AvpPostAuthorize(action = "ViewPhoto", resourceType = "Photo", resourceId = "#id")
		@HandleAuthorizationDenied(handlerClass = MaskingDeniedHandler.class)
		public String find(String id) {
			return "found " + id;
		}
	}

	static class MaskingDeniedHandler implements MethodAuthorizationDeniedHandler {

		@Override
		public Object handleDeniedInvocation(MethodInvocation invocation, AuthorizationResult result) {
			return "masked";
		}

		@Override
		public Object handleDeniedInvocationResult(MethodInvocationResult invocationResult,
				AuthorizationResult result) {
			return "masked find";
		}
	}

	static class RoleContextService {

		@AvpPreAuthorize(action = "ViewPhoto", resourceType = "Photo", resourceId = "#id", context = "{'user': hasRole('USER'), 'read': hasPermission(#id, 'Photo', 'read')}")
		public String view(String id) {
			return "viewed " + id;
		}
	}

	static class AllowingPermissionEvaluator implements PermissionEvaluator {

		@Override
		public boolean hasPermission(Authentication authentication, Object targetDomainObject, Object permission) {
			return true;
		}

		@Override
		public boolean hasPermission(Authentication authentication, Serializable targetId, String targetType,
				Object permission) {
			return true;
		}
	}

	record TenantId(String value) {
	}

	@AvpEntity("Photo")
	record AnnotatedPhoto(@AvpEntityId String id, @AvpAttribute String title) {
	}
}
