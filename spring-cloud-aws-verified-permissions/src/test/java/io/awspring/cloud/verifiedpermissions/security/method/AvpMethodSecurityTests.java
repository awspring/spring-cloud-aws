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
package io.awspring.cloud.verifiedpermissions.security.method;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.awspring.cloud.verifiedpermissions.AuthorizationRequest;
import io.awspring.cloud.verifiedpermissions.BatchAuthorizationRequest;
import io.awspring.cloud.verifiedpermissions.Entity;
import io.awspring.cloud.verifiedpermissions.EntityRef;
import io.awspring.cloud.verifiedpermissions.PolicyStoreTarget;
import io.awspring.cloud.verifiedpermissions.PrincipalSource;
import io.awspring.cloud.verifiedpermissions.security.AuthorizationQuery;
import io.awspring.cloud.verifiedpermissions.security.AvpAuthorizationResult;
import io.awspring.cloud.verifiedpermissions.security.VerifiedPermissionsAuthorizer;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.aopalliance.intercept.MethodInvocation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.Advisor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Role;
import org.springframework.core.annotation.AnnotationConfigurationException;
import org.springframework.expression.EvaluationContext;
import org.springframework.security.access.expression.method.DefaultMethodSecurityExpressionHandler;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.authorization.AuthorizationEventPublisher;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

class AvpMethodSecurityTests {

	private final PolicyStub policies = new PolicyStub("ViewPhoto Photo::\"1\"", "DeletePhoto Photo::\"1\"",
			"ViewPhoto Photo::\"3\"", "EditPhoto Photo::\"1\"", "Search Album::\"a1\"", "ViewPhoto Album::\"a1\"");

	private static final List<AuthorizationResult> authorizationEvents = new CopyOnWriteArrayList<>();

	private static final List<Observation.Context> observations = new CopyOnWriteArrayList<>();

	private static final List<Observation.Context> observationScopes = new CopyOnWriteArrayList<>();

	private static final AtomicInteger evaluationContexts = new AtomicInteger();

	private static final AtomicBoolean failContextCreation = new AtomicBoolean();

	private AnnotationConfigApplicationContext context;

	private PhotoService service;

	@BeforeEach
	void setUp() {
		authorizationEvents.clear();
		observations.clear();
		observationScopes.clear();
		evaluationContexts.set(0);
		failContextCreation.set(false);
		context = new AnnotationConfigApplicationContext();
		context.registerBean(PolicyStub.class, () -> policies);
		context.register(Config.class);
		context.refresh();
		service = context.getBean(PhotoService.class);
		SecurityContextHolder.getContext()
				.setAuthentication(new TestingAuthenticationToken("alice", "pw", "ROLE_USER"));
	}

	@AfterEach
	void tearDown() {
		SecurityContextHolder.clearContext();
		context.close();
	}

	@Test
	void methodSecurityComponentsRejectMissingExpressionHandler() {
		Supplier<VerifiedPermissionsAuthorizer> authorizer = () -> null;

		assertThatThrownBy(() -> new AvpPreAuthorizeAuthorizationManager(authorizer, null))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("expressionHandler");
		assertThatThrownBy(() -> new AvpPostAuthorizeAuthorizationManager(authorizer, null))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("expressionHandler");
		assertThatThrownBy(() -> new AvpPostFilterMethodInterceptor(authorizer, null))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("expressionHandler");
	}

	@Test
	void classLevelAnnotationOnAProxiedRepositoryInterfaceIsEnforced() {
		PhotoRepository repository = context.getBean(PhotoRepository.class);

		assertThat(repository.findById("1")).isEqualTo("photo 1");
		assertThatThrownBy(() -> repository.findById("2")).isInstanceOf(AuthorizationDeniedException.class);
		assertThat(policies.requests).extracting(AuthorizationRequest::resource)
				.containsExactly(EntityRef.of("Photo", "1"), EntityRef.of("Photo", "2"));
	}

	@Test
	void classLevelAnnotationDoesNotCoverInheritedMethodsLikeSpringSecurity() {
		AlbumService albums = context.getBean(AlbumService.class);

		assertThat(albums.open("2")).isEqualTo("opened 2");
		assertThat(policies.requests).isEmpty();
	}

	@Test
	void classLevelAnnotationDoesNotCoverObjectMethods() {
		AlbumService albums = context.getBean(AlbumService.class);

		assertThat(albums.toString()).contains("AlbumService");
		assertThat(policies.requests).isEmpty();
	}

	@Test
	void classLevelAnnotationDoesNotCoverOverriddenObjectMethods() {
		ObjectMethodAlbumService albums = context.getBean(ObjectMethodAlbumService.class);

		assertThat(albums.toString()).isEqualTo("object-method-album");
		assertThat(policies.requests).isEmpty();
	}

	@Test
	void rejectsTwoAnnotationsOfTheSameTypeOnOneMethod() {
		assertThatThrownBy(() -> service.deleteAndView("1")).isInstanceOf(AnnotationConfigurationException.class);
		assertThat(policies.requests).isEmpty();
	}

	@Test
	void postFilterKeepsTheDeclaredCollectionTypeAndDuplicates() {
		Photo one = new Photo("1", "alice");
		Photo two = new Photo("2", "bob");
		Photo three = new Photo("3", "carol");

		ArrayDeque<Photo> deque = service.albumDeque(new ArrayDeque<>(List.of(one, two, three)));
		Collection<Photo> collection = service.albumCollection(new ArrayDeque<>(List.of(one, one, two)));

		assertThat(deque).isInstanceOf(ArrayDeque.class).containsExactly(one, three);
		assertThat(collection).containsExactly(one, one);
	}

	@Test
	void postFilterPreservesGenericCollectionRuntimeType() {
		Photo one = new Photo("1", "alice");
		Photo two = new Photo("2", "bob");
		ArrayDeque<Photo> source = new ArrayDeque<>(List.of(one, two));

		ArrayDeque<Photo> filtered = service.genericAlbum(source);

		assertThat(filtered).isInstanceOf(ArrayDeque.class).containsExactly(one);
	}

	@Test
	void preAuthorizeWithDomainObject() {
		assertThat(service.view(new Photo("1", "alice"))).isEqualTo("viewed 1");

		AuthorizationRequest request = policies.requests.get(0);
		assertThat(request.principal()).hasToString(
				"EntityPrincipal[principal=Entity[User::\"alice\", attributes=[], parents=[Role::\"USER\"]], relatedEntities=[]]");
		assertThat(request.entities()).extracting(Entity::ref).containsExactly(new EntityRef("Photo", "1"));
		assertThat(request.entities().get(0).attributes()).containsEntry("owner", new EntityRef("User", "alice"));

		assertThatThrownBy(() -> service.view(new Photo("2", "bob"))).isInstanceOfSatisfying(
				AuthorizationDeniedException.class,
				denied -> assertThat(denied.getAuthorizationResult()).isInstanceOfSatisfying(
						AvpAuthorizationResult.class,
						result -> assertThat(result.getResource()).isEqualTo(new EntityRef("Photo", "2"))));
	}

	@Test
	void preAuthorizeWithTypeIdContextAndDefaultActionName() {
		service.deletePhoto("1");
		assertThat(policies.requests.get(0).action()).isEqualTo("DeletePhoto");

		service.search("a1", "cats");
		assertThat(policies.requests.get(1).context()).containsEntry("query", "cats");

		assertThatThrownBy(() -> service.deletePhoto("2")).isInstanceOf(AuthorizationDeniedException.class);
	}

	@Test
	void contextExpressionsEvaluateToAMapWithStringKeysOrNull() {
		service.viewWithContext("1", null);
		assertThat(policies.requests.get(0).context()).isEmpty();
		assertThatThrownBy(() -> service.viewWithContext("1", "tenant")).isInstanceOf(IllegalArgumentException.class)
				.hasMessage("context expression '#context' must evaluate to a Map, got java.lang.String");
		assertThatThrownBy(() -> service.viewWithContext("1", Map.of(1, "number")))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("context expression '#context' keys must be Strings, got 1");

		List<Photo> photos = List.of(new Photo("1", "alice"));
		assertThat(service.albumWithContext(photos, Map.of("tenant", "a"))).containsExactly(photos.get(0));
		assertThat(policies.requests.get(1).context()).containsEntry("tenant", "a");
		assertThat(service.albumWithContext(photos, null)).containsExactly(photos.get(0));
		assertThat(policies.requests.get(2).context()).isEmpty();
		assertThatThrownBy(() -> service.albumWithContext(photos, "tenant"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("context expression '#context' must evaluate to a Map, got java.lang.String");
		assertThatThrownBy(() -> service.albumWithContext(photos, Map.of(2, "number")))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("context expression '#context' keys must be Strings, got 2");
	}

	@Test
	void postFilterReusesOneEvaluationContextForAllElements() {
		List<Photo> photos = List.of(new Photo("1", "alice"), new Photo("2", "bob"), new Photo("3", "carol"));

		service.albumWithContext(photos, Map.of("tenant", "a"));

		assertThat(evaluationContexts).hasValue(1);
	}

	@Test
	void preAuthorizeQueryUsesAuthenticatedPrincipalActionResourceContextAndEntities() {
		assertThat(service.viewWithQuery("1")).isEqualTo("viewed 1");

		AuthorizationRequest request = policies.requests.get(0);
		assertThat(request.principal()).isEqualTo(PrincipalSource
				.entity(new Entity(EntityRef.of("User", "alice"), Map.of(), Set.of(EntityRef.of("Role", "USER")))));
		assertThat(request.action()).isEqualTo("ViewPhoto");
		assertThat(request.resource()).isEqualTo(EntityRef.of("Photo", "1"));
		assertThat(request.context()).containsEntry("source", "query");
		assertThat(request.entities()).extracting(Entity::ref).contains(EntityRef.of("Photo", "1"));
	}

	@Test
	void queryRejectsAuthorizationRequestWithExplicitPrincipal() {
		assertThatThrownBy(() -> service.viewWithRequestQuery("1")).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("AuthorizationRequest");
	}

	@Test
	void queryCanSupplyActionType() {
		assertThatThrownBy(() -> service.shareWithQuery("1")).isInstanceOf(AuthorizationDeniedException.class);

		AuthorizationRequest request = policies.requests.get(0);
		assertThat(request.actionType()).isEqualTo("Custom::Action");
		assertThat(request.action()).isEqualTo("SharePhoto");
	}

	@Test
	void queryAttributesAreMutuallyExclusiveWithConvenienceAttributes() {
		assertThatThrownBy(() -> service.invalidQuery("1")).isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("cannot combine query");
	}

	@Test
	void deniesUnauthenticatedCallersWithoutCallingVerifiedPermissions() {
		SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("alice", "pw", List.of()) {
			@Override
			public boolean isAuthenticated() {
				return false;
			}
		});

		assertThatThrownBy(() -> service.deletePhoto("1")).isInstanceOf(AuthorizationDeniedException.class);
		assertThat(policies.requests).isEmpty();
	}

	@Test
	void supportsComposedAuthorizationAnnotations() {
		assertThat(service.deleteWithComposedAnnotation("1")).isEqualTo("deleted 1");
		assertThatThrownBy(() -> service.deleteWithComposedAnnotation("2"))
				.isInstanceOf(AuthorizationDeniedException.class);
	}

	@Test
	void supportsTemplatedComposedAuthorizationAnnotations() {
		assertThat(service.actOnPhoto("1")).isEqualTo("acted on 1");
		assertThat(policies.requests.get(0).context()).containsEntry("k", "v");
		assertThatThrownBy(() -> service.actOnPhoto("2")).isInstanceOf(AuthorizationDeniedException.class);
	}

	@Test
	void postAuthorizeChecksReturnedObject() {
		assertThat(service.find("1").id()).isEqualTo("1");
		assertThatThrownBy(() -> service.find("2")).isInstanceOf(AuthorizationDeniedException.class);
		assertThatThrownBy(service::findNothing).isInstanceOf(AuthorizationDeniedException.class);
		assertThatThrownBy(service::findNothingById).isInstanceOf(AuthorizationDeniedException.class);
	}

	@Test
	void preAuthorizeDeniesNullResourceId() {
		assertThatThrownBy(() -> service.deletePhoto(null)).isInstanceOf(AuthorizationDeniedException.class)
				.extracting(ex -> ((AuthorizationDeniedException) ex).getAuthorizationResult())
				.isInstanceOfSatisfying(AvpAuthorizationResult.class, result -> assertThat(result.getReason())
						.contains("resourceId expression '#id'").contains("evaluated to null"));
		assertThat(policies.requests).isEmpty();
	}

	@Test
	void postAuthorizeRejectsAsynchronousReturnValues() {
		assertThatThrownBy(() -> service.findAsync("1")).isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("blocking return values only").hasMessageContaining("CompletableFuture");
		assertThat(policies.requests).isEmpty();
	}

	@Test
	void postAuthorizeQueryCanUseReturnedObject() {
		assertThat(service.findWithQuery("1").id()).isEqualTo("1");
		assertThatThrownBy(() -> service.findWithQuery("2")).isInstanceOf(AuthorizationDeniedException.class);
	}

	@Test
	void postFilterSendsAllElementsInOneBatchCallWithTheirOwnEntities() {
		List<Photo> photos = IntStream.rangeClosed(1, 40).mapToObj(i -> new Photo(String.valueOf(i), "bob")).toList();

		assertThat(service.album(photos)).extracting(Photo::id).containsExactly("1", "3");
		assertThat(service.albumArray(photos.toArray(Photo[]::new))).extracting(Photo::id).containsExactly("1", "3");
		assertThat(service.albumSet(Set.copyOf(photos))).extracting(Photo::id).containsExactlyInAnyOrder("1", "3");

		assertThat(policies.singleCalls).hasValue(0);
		assertThat(policies.batchCalls).hasValue(3);
		assertThat(policies.batchRequests).allSatisfy(batch -> {
			assertThat(batch.items()).hasSize(40);
			assertThat(batch.sharedEntities()).isEmpty();
			assertThat(batch.items()).allSatisfy(item -> assertThat(item.entities()).containsExactly(
					new Entity(item.resource(), Map.of("owner", EntityRef.of("User", "bob")), Set.of())));
		});
		assertThat(policies.batchRequests.get(0).items()).extracting(BatchAuthorizationRequest.Item::resource)
				.containsExactlyElementsOf(photos.stream().map(photo -> EntityRef.of("Photo", photo.id())).toList());
		assertThat(policies.sdkBatches).extracting(request -> request.requests().size()).containsExactly(30, 10, 30, 10,
				30, 10);
		assertThat(policies.questions).hasSize(120);
	}

	@Test
	void postFilterQuerySendsEachElementWithItsOwnEntities() {
		List<Photo> photos = List.of(new Photo("1", "alice"), new Photo("2", "bob"));

		assertThat(service.albumWithQuery(photos)).extracting(Photo::id).containsExactly("1");

		assertThat(policies.batchCalls).hasValue(1);
		assertThat(policies.questions).extracting(AuthorizationRequest::entities).containsExactly(
				List.of(photoEntity("1", "alice"), Entity.of(EntityRef.of("Album", "a1"))),
				List.of(photoEntity("2", "bob"), Entity.of(EntityRef.of("Album", "a1"))));
		assertThat(policies.sdkBatches).singleElement()
				.satisfies(request -> assertThat(request.entities().entityList())
						.extracting(item -> item.identifier().entityType() + "::" + item.identifier().entityId())
						.containsExactly("User::alice", "Photo::1", "Album::a1", "Photo::2"));
	}

	@Test
	void postFilterAcceptsAnIdenticalEntityFromSeveralElementsAndRejectsDifferentOnes() {
		List<Photo> sameOwner = List.of(new Photo("1", "alice"), new Photo("3", "alice"));
		List<Photo> differentOwners = List.of(new Photo("1", "alice"), new Photo("3", "bob"));

		assertThat(service.albumWithSharedAlbum(sameOwner)).extracting(Photo::id).containsExactly("1", "3");
		assertThat(policies.sdkBatches).singleElement().satisfies(request -> assertThat(request.entities().entityList())
				.filteredOn(item -> item.identifier().entityType().equals("Album")).hasSize(1));

		assertThatThrownBy(() -> service.albumWithSharedAlbum(differentOwners))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("Album::\"a1\" is defined more than once");
		assertThat(policies.batchCalls).hasValue(1);
	}

	@Test
	void postFilterQueryCanUseCommonResource() {
		List<Photo> photos = List.of(new Photo("1", "alice"), new Photo("2", "bob"));

		assertThat(service.albumWithCommonResource(photos)).hasSize(2);
		assertThat(policies.batchCalls).hasValue(1);
		assertThat(policies.questions).extracting(AuthorizationRequest::resource)
				.containsExactly(EntityRef.of("Album", "a1"), EntityRef.of("Album", "a1"));
	}

	@Test
	void postFilterSupportsMapAndOptional() {
		Map<String, Photo> photos = new LinkedHashMap<>();
		photos.put("a", new Photo("1", "alice"));
		photos.put("b", new Photo("2", "bob"));
		photos.put("c", new Photo("3", "alice"));

		assertThat(service.albumMap(photos)).containsOnlyKeys("a", "c");
		assertThat(service.optionalPhoto(new Photo("1", "alice"))).contains(new Photo("1", "alice"));
		assertThat(service.optionalPhoto(new Photo("2", "bob"))).isEmpty();
	}

	@Test
	void postFilterPublishesAuthorizationEventsAndObservations() {
		service.album(List.of(new Photo("1", "alice"), new Photo("2", "bob")));

		assertThat(authorizationEvents).hasSize(2);
		assertThat(authorizationEvents).extracting(AuthorizationResult::isGranted).containsExactly(true, false);
		assertThat(observations).hasSize(1);
		assertThat(observationScopes).containsExactlyElementsOf(observations);
		assertThat(observations.get(0).getError()).isNull();
	}

	@Test
	void postFilterObservesQueryEvaluationFailures() {
		List<Photo> photos = List.of(new Photo("1", "alice"));

		assertThatThrownBy(() -> service.albumWithContext(photos, "tenant"))
				.isInstanceOf(IllegalArgumentException.class);

		assertThat(observations).hasSize(1);
		assertThat(observations.get(0).getError()).isInstanceOf(IllegalArgumentException.class);
		assertThat(observationScopes).containsExactlyElementsOf(observations);
	}

	@Test
	void postFilterObservesEvaluationContextCreationFailures() {
		failContextCreation.set(true);

		assertThatThrownBy(() -> service.albumWithContext(List.of(new Photo("1", "alice")), Map.of("tenant", "a")))
				.isInstanceOf(IllegalStateException.class).hasMessage("context creation failed");

		assertThat(observations).singleElement()
				.satisfies(observation -> assertThat(observation.getError()).isInstanceOf(IllegalStateException.class));
	}

	@Test
	void postFilterRejectsUnsupportedReturnTypeBeforeInvokingMethod() {
		assertThatThrownBy(() -> service.unsupported()).isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("Collection, array, Map, Optional and Stream");
		assertThatThrownBy(() -> service.unsupportedIterable()).isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("Collection, array, Map, Optional and Stream");
		assertThatThrownBy(() -> service.unsupportedStreamSubtype()).isInstanceOf(IllegalStateException.class)
				.hasMessageContaining(PhotoStream.class.getName());
		assertThatThrownBy(() -> service.unsupportedStreamSupertype()).isInstanceOf(IllegalStateException.class)
				.hasMessageContaining(AutoCloseable.class.getName());
		assertThat(service.unsupportedCalled).isFalse();
	}

	@Test
	void postFilterWithoutAuthenticationThrowsBeforeInvokingMethod() {
		SecurityContextHolder.clearContext();

		assertThatThrownBy(() -> service.album(List.of(new Photo("1", "alice"))))
				.isInstanceOf(AuthenticationCredentialsNotFoundException.class);
	}

	@Test
	void postFilterWithUnauthenticatedTokenThrows() {
		SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("alice", "pw", List.of()) {
			@Override
			public boolean isAuthenticated() {
				return false;
			}
		});

		assertThatThrownBy(() -> service.album(List.of())).isInstanceOfSatisfying(AuthorizationDeniedException.class,
				denied -> assertThat(denied.getAuthorizationResult()).isInstanceOf(AvpAuthorizationResult.class));
		assertThatThrownBy(() -> service.album(List.of(new Photo("1", "alice"))))
				.isInstanceOf(AuthorizationDeniedException.class);
		assertThat(authorizationEvents).hasSize(2).allSatisfy(event -> {
			assertThat(event).isInstanceOf(AvpAuthorizationResult.class);
			assertThat(event.isGranted()).isFalse();
		});
		assertThat(observations).hasSize(2).allSatisfy(
				observation -> assertThat(observation.getError()).isInstanceOf(AuthorizationDeniedException.class));
		assertThat(observationScopes).containsExactlyElementsOf(observations);
	}

	@Test
	void postFilterOnStreamAuthorizesLazilyInBatchesOfThirtyAndClosesTheSource() {
		AtomicInteger pulled = new AtomicInteger();
		AtomicBoolean closed = new AtomicBoolean();
		Stream<Photo> unbounded = Stream.iterate(1, i -> i + 1).peek(i -> pulled.incrementAndGet())
				.map(i -> new Photo(String.valueOf(i), "bob")).onClose(() -> closed.set(true));

		try (Stream<Photo> filtered = service.albumStream(unbounded)) {
			assertThat(filtered.limit(2)).extracting(Photo::id).containsExactly("1", "3");
		}

		assertThat(pulled).hasValue(30);
		assertThat(policies.singleCalls).hasValue(0);
		assertThat(policies.batchCalls).hasValue(1);
		assertThat(policies.batchRequests).singleElement().satisfies(batch -> assertThat(batch.items()).hasSize(30));
		assertThat(policies.questions).hasSize(30);
		assertThat(closed).isTrue();
	}

	@Test
	void postFilterOnStreamSendsARemainingSingleElementAsASingleRequest() {
		Stream<Photo> photos = IntStream.rangeClosed(1, 31).mapToObj(i -> new Photo(String.valueOf(i), "bob"));

		try (Stream<Photo> filtered = service.albumStream(photos)) {
			assertThat(filtered).extracting(Photo::id).containsExactly("1", "3");
		}

		assertThat(policies.batchRequests).singleElement().satisfies(batch -> assertThat(batch.items()).hasSize(30));
		assertThat(policies.requests).extracting(AuthorizationRequest::resource)
				.containsExactly(EntityRef.of("Photo", "31"));
		assertThat(policies.questions).hasSize(31);
	}

	@Test
	void spelBeanWorksWithPreAuthorize() {
		assertThat(service.viewWithSpel("1")).isEqualTo("viewed 1");
		assertThatThrownBy(() -> service.viewWithSpel("2")).isInstanceOf(AuthorizationDeniedException.class);
	}

	@Test
	void allowedActionsUsesOneBatchCall() {
		VerifiedPermissionsAuthorizer avp = context.getBean(VerifiedPermissionsAuthorizer.class);

		assertThat(avp.allowedActions(new Photo("1", "alice"), "ViewPhoto", "EditPhoto", "DeletePhoto", "SharePhoto"))
				.containsExactly("ViewPhoto", "EditPhoto", "DeletePhoto");
		assertThat(policies.batchCalls).hasValue(1);
		assertThat(policies.singleCalls).hasValue(0);
	}

	private static Entity photoEntity(String id, String owner) {
		return new Entity(EntityRef.of("Photo", id), Map.of("owner", EntityRef.of("User", owner)), Set.of());
	}

	@Configuration
	@EnableMethodSecurity
	static class Config {

		@Bean
		VerifiedPermissionsAuthorizer avp(PolicyStub policies) {
			return new VerifiedPermissionsAuthorizer(policies.blocking(), new PolicyStoreTarget("default", null));
		}

		@Bean
		PhotoService photoService() {
			return new PhotoService();
		}

		@Bean
		PhotoAuthorization photoAuthorization() {
			return new PhotoAuthorization();
		}

		@Bean
		AlbumService albumService() {
			return new AlbumService();
		}

		@Bean
		ObjectMethodAlbumService objectMethodAlbumService() {
			return new ObjectMethodAlbumService();
		}

		/**
		 * Mimics a Spring Data repository: the bean is a JDK proxy whose target does not implement the annotated
		 * interface, and the method-security proxy is created around it.
		 */
		@Bean
		FactoryBean<PhotoRepository> photoRepository() {
			return new FactoryBean<>() {
				@Override
				public PhotoRepository getObject() {
					ProxyFactory factory = new ProxyFactory(new BaseRepositoryImpl());
					factory.addInterface(PhotoRepository.class);
					return (PhotoRepository) factory.getProxy();
				}

				@Override
				public Class<?> getObjectType() {
					return PhotoRepository.class;
				}
			};
		}

		@Bean
		@Role(BeanDefinition.ROLE_INFRASTRUCTURE)
		static Advisor avpPre(ObjectProvider<VerifiedPermissionsAuthorizer> avp, ApplicationContext context) {
			return AvpPreAuthorizeAuthorizationManager
					.interceptor(new AvpPreAuthorizeAuthorizationManager(avp::getObject, () -> handler(context)));
		}

		@Bean
		@Role(BeanDefinition.ROLE_INFRASTRUCTURE)
		static Advisor avpPost(ObjectProvider<VerifiedPermissionsAuthorizer> avp, ApplicationContext context) {
			return AvpPostAuthorizeAuthorizationManager
					.interceptor(new AvpPostAuthorizeAuthorizationManager(avp::getObject, () -> handler(context)));
		}

		@Bean
		@Role(BeanDefinition.ROLE_INFRASTRUCTURE)
		static Advisor avpPostFilter(ObjectProvider<VerifiedPermissionsAuthorizer> avp, ApplicationContext context) {
			AvpPostFilterMethodInterceptor interceptor = new AvpPostFilterMethodInterceptor(avp::getObject,
					() -> handler(context));
			interceptor.setAuthorizationEventPublisher(new AuthorizationEventPublisher() {
				@Override
				public <T> void publishAuthorizationEvent(Supplier<Authentication> authentication, T object,
						AuthorizationResult result) {
					authorizationEvents.add(result);
				}
			});
			ObservationRegistry registry = ObservationRegistry.create();
			registry.observationConfig().observationHandler(new ObservationHandler<Observation.Context>() {
				@Override
				public boolean supportsContext(Observation.Context context) {
					return true;
				}

				@Override
				public void onScopeOpened(Observation.Context context) {
					observationScopes.add(context);
				}

				@Override
				public void onStop(Observation.Context context) {
					observations.add(context);
				}
			});
			interceptor.setObservationRegistry(registry);
			return interceptor;
		}

		static DefaultMethodSecurityExpressionHandler handler(ApplicationContext context) {
			DefaultMethodSecurityExpressionHandler handler = new DefaultMethodSecurityExpressionHandler() {
				@Override
				public EvaluationContext createEvaluationContext(Supplier<? extends Authentication> authentication,
						MethodInvocation invocation) {
					evaluationContexts.incrementAndGet();
					if (failContextCreation.getAndSet(false)) {
						throw new IllegalStateException("context creation failed");
					}
					return super.createEvaluationContext(authentication, invocation);
				}
			};
			handler.setApplicationContext(context);
			return handler;
		}
	}

	@Target({ ElementType.METHOD, ElementType.TYPE })
	@Retention(RetentionPolicy.RUNTIME)
	@AvpPreAuthorize(action = "DeletePhoto", resourceType = "Photo", resourceId = "#id")
	@interface CanDeletePhoto {
	}

	@Target({ ElementType.METHOD, ElementType.TYPE })
	@Retention(RetentionPolicy.RUNTIME)
	@AvpPreAuthorize(action = "ViewPhoto", resourceType = "Photo", resourceId = "#id")
	@interface CanViewPhoto {
	}

	@Target({ ElementType.METHOD, ElementType.TYPE })
	@Retention(RetentionPolicy.RUNTIME)
	@AvpPreAuthorize(action = "{action}", resourceType = "Photo", resourceId = "#id", context = "{'k': 'v'}")
	@interface CanActOnPhoto {

		String action();
	}

	public interface BaseRepository<ID> {
		String findById(ID id);
	}

	public static class BaseRepositoryImpl implements BaseRepository<String> {
		@Override
		public String findById(String id) {
			return "photo " + id;
		}
	}

	public static class BaseAlbumService {
		public String open(String id) {
			return "opened " + id;
		}
	}

	@AvpPreAuthorize(action = "ViewPhoto", resourceType = "Photo", resourceId = "#id")
	public static class AlbumService extends BaseAlbumService {
	}

	public static class ObjectMethodBaseAlbumService extends BaseAlbumService {
		@Override
		public String toString() {
			return "object-method-album";
		}
	}

	@AvpPreAuthorize(action = "ViewPhoto", resourceType = "Photo", resourceId = "#id")
	public static class ObjectMethodAlbumService extends ObjectMethodBaseAlbumService {
	}

	@AvpPreAuthorize(action = "ViewPhoto", resourceType = "Photo", resourceId = "#id")
	public interface PhotoRepository extends BaseRepository<String> {
	}

	public static class PhotoAuthorization {

		public AuthorizationQuery viewQuery(String id) {
			return new AuthorizationQuery("ViewPhoto", EntityRef.of("Photo", id), Map.of("source", "query"), List
					.of(new Entity(EntityRef.of("Photo", id), Map.of("owner", EntityRef.of("User", "bob")), Set.of())));
		}

		public AuthorizationRequest viewRequest(String id) {
			return new AuthorizationRequest(PrincipalSource.entity(EntityRef.of("User", "bob")), "ViewPhoto",
					EntityRef.of("Photo", id), Map.of(), List.of());
		}

		public AuthorizationQuery shareQuery(String id) {
			return new AuthorizationQuery("SharePhoto", EntityRef.of("Photo", id), Map.of(), List.of(),
					"Custom::Action");
		}

		public AuthorizationQuery returnedPhotoQuery(Photo photo) {
			return new AuthorizationQuery("ViewPhoto", photo, Map.of());
		}

		public AuthorizationQuery filterQuery(Photo photo) {
			return new AuthorizationQuery("ViewPhoto", photo, Map.of(),
					List.of(Entity.of(EntityRef.of("Album", "a1"))));
		}

		public AuthorizationQuery sharedAlbumQuery(Photo photo) {
			return new AuthorizationQuery("ViewPhoto", photo, Map.of(), List.of(new Entity(EntityRef.of("Album", "a1"),
					Map.of("owner", EntityRef.of("User", photo.owner())), Set.of())));
		}

		public AuthorizationQuery commonResourceQuery() {
			return AuthorizationQuery.of("ViewPhoto", EntityRef.of("Album", "a1"));
		}
	}

	public interface PhotoStream extends Stream<Photo> {
	}

	static class PhotoService {

		boolean unsupportedCalled;

		@AvpPreAuthorize(action = "ViewPhoto", resource = "#photo")
		public String view(Photo photo) {
			return "viewed " + photo.id();
		}

		@AvpPreAuthorize(query = "@photoAuthorization.viewQuery(#id)")
		public String viewWithQuery(String id) {
			return "viewed " + id;
		}

		@AvpPreAuthorize(query = "@photoAuthorization.viewRequest(#id)")
		public String viewWithRequestQuery(String id) {
			return "viewed " + id;
		}

		@AvpPreAuthorize(query = "@photoAuthorization.shareQuery(#id)")
		public void shareWithQuery(String id) {
		}

		@AvpPreAuthorize(action = "ViewPhoto", query = "@photoAuthorization.viewQuery(#id)")
		public void invalidQuery(String id) {
		}

		@AvpPreAuthorize(resourceType = "Photo", resourceId = "#id")
		public void deletePhoto(String id) {
		}

		@CanDeletePhoto
		public String deleteWithComposedAnnotation(String id) {
			return "deleted " + id;
		}

		@CanActOnPhoto(action = "ViewPhoto")
		public String actOnPhoto(String id) {
			return "acted on " + id;
		}

		@CanDeletePhoto
		@CanViewPhoto
		public String deleteAndView(String id) {
			return "deleted " + id;
		}

		@AvpPostFilter(action = "ViewPhoto")
		public ArrayDeque<Photo> albumDeque(ArrayDeque<Photo> photos) {
			return photos;
		}

		@AvpPostFilter(action = "ViewPhoto")
		public Collection<Photo> albumCollection(Collection<Photo> photos) {
			return photos;
		}

		@AvpPostFilter(action = "ViewPhoto")
		public <T extends Collection<Photo>> T genericAlbum(T photos) {
			return photos;
		}

		@AvpPreAuthorize(resourceType = "Album", resourceId = "#albumId", context = "{'query': #query}")
		public void search(String albumId, String query) {
		}

		@AvpPostAuthorize(action = "ViewPhoto")
		public Photo find(String id) {
			return new Photo(id, "bob");
		}

		@AvpPostAuthorize(action = "ViewPhoto")
		public CompletableFuture<Photo> findAsync(String id) {
			return CompletableFuture.completedFuture(new Photo(id, "bob"));
		}

		@AvpPostAuthorize(query = "@photoAuthorization.returnedPhotoQuery(returnObject)")
		public Photo findWithQuery(String id) {
			return new Photo(id, "bob");
		}

		@AvpPostAuthorize(action = "ViewPhoto")
		public Photo findNothing() {
			return null;
		}

		@AvpPostAuthorize(action = "ViewPhoto", resourceType = "Photo", resourceId = "returnObject?.id")
		public Photo findNothingById() {
			return null;
		}

		@AvpPostFilter(action = "ViewPhoto")
		public List<Photo> album(List<Photo> photos) {
			return photos;
		}

		@AvpPostFilter(query = "@photoAuthorization.filterQuery(filterObject)")
		public List<Photo> albumWithQuery(List<Photo> photos) {
			return photos;
		}

		@AvpPostFilter(query = "@photoAuthorization.sharedAlbumQuery(filterObject)")
		public List<Photo> albumWithSharedAlbum(List<Photo> photos) {
			return photos;
		}

		@AvpPostFilter(query = "@photoAuthorization.commonResourceQuery()")
		public List<Photo> albumWithCommonResource(List<Photo> photos) {
			return photos;
		}

		@AvpPostFilter(action = "ViewPhoto")
		public Photo[] albumArray(Photo[] photos) {
			return photos;
		}

		@AvpPostFilter(action = "ViewPhoto")
		public Set<Photo> albumSet(Set<Photo> photos) {
			return photos;
		}

		@AvpPostFilter(action = "ViewPhoto")
		public Stream<Photo> albumStream(Stream<Photo> photos) {
			return photos;
		}

		@AvpPostFilter(action = "ViewPhoto")
		public Map<String, Photo> albumMap(Map<String, Photo> photos) {
			return photos;
		}

		@AvpPostFilter(action = "ViewPhoto")
		public Optional<Photo> optionalPhoto(Photo photo) {
			return Optional.ofNullable(photo);
		}

		@AvpPostFilter(action = "ViewPhoto")
		public String unsupported() {
			this.unsupportedCalled = true;
			return "unsupported";
		}

		@AvpPostFilter(action = "ViewPhoto")
		public Iterable<Photo> unsupportedIterable() {
			this.unsupportedCalled = true;
			return () -> List.of(new Photo("1", "alice")).iterator();
		}

		@AvpPostFilter(action = "ViewPhoto")
		public PhotoStream unsupportedStreamSubtype() {
			this.unsupportedCalled = true;
			return null;
		}

		@AvpPostFilter(action = "ViewPhoto")
		public AutoCloseable unsupportedStreamSupertype() {
			this.unsupportedCalled = true;
			return Stream.of(new Photo("1", "alice"));
		}

		@PreAuthorize("@avp.authorize('ViewPhoto', 'Photo', #id)")
		public String viewWithSpel(String id) {
			return "viewed " + id;
		}

		@AvpPreAuthorize(action = "ViewPhoto", resourceType = "Photo", resourceId = "#id", context = "#context")
		public void viewWithContext(String id, Object context) {
		}

		@AvpPostFilter(action = "ViewPhoto", context = "#context")
		public List<Photo> albumWithContext(List<Photo> photos, Object context) {
			return photos;
		}
	}
}
