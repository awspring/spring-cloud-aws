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
import io.awspring.cloud.verifiedpermissions.Entity;
import io.awspring.cloud.verifiedpermissions.EntityRef;
import io.awspring.cloud.verifiedpermissions.PrincipalSource;
import io.awspring.cloud.verifiedpermissions.mapping.AnnotatedEntityResolver;
import io.awspring.cloud.verifiedpermissions.security.AuthorizationQuery;
import io.awspring.cloud.verifiedpermissions.security.AvpAuthorizationResult;
import io.awspring.cloud.verifiedpermissions.security.DefaultPrincipalResolver;
import io.awspring.cloud.verifiedpermissions.security.VerifiedPermissionsAuthorizer;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.Advisor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Role;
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

	private AnnotationConfigApplicationContext context;

	private PhotoService service;

	@BeforeEach
	void setUp() {
		authorizationEvents.clear();
		observations.clear();
		observationScopes.clear();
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
	void postAuthorizeChecksReturnedObject() {
		assertThat(service.find("1").id()).isEqualTo("1");
		assertThatThrownBy(() -> service.find("2")).isInstanceOf(AuthorizationDeniedException.class);
		assertThatThrownBy(service::findNothing).isInstanceOf(AuthorizationDeniedException.class);
	}

	@Test
	void postAuthorizeQueryCanUseReturnedObject() {
		assertThat(service.findWithQuery("1").id()).isEqualTo("1");
		assertThatThrownBy(() -> service.findWithQuery("2")).isInstanceOf(AuthorizationDeniedException.class);
	}

	@Test
	void postFilterUsesBatchCalls() {
		List<Photo> photos = IntStream.rangeClosed(1, 40).mapToObj(i -> new Photo(String.valueOf(i), "bob")).toList();

		assertThat(service.album(photos)).extracting(Photo::id).containsExactly("1", "3");
		assertThat(service.albumArray(photos.toArray(Photo[]::new))).extracting(Photo::id).containsExactly("1", "3");
		assertThat(service.albumSet(Set.copyOf(photos))).extracting(Photo::id).containsExactlyInAnyOrder("1", "3");
		assertThat(policies.batchCalls).hasValue(120);
	}

	@Test
	void postFilterQueryCanUseElementAndAdditionalEntities() {
		List<Photo> photos = List.of(new Photo("1", "alice"), new Photo("2", "bob"));

		assertThat(service.albumWithQuery(photos)).extracting(Photo::id).containsExactly("1");
		assertThat(policies.batchRequests).hasSize(2);
		assertThat(policies.batchRequests).allSatisfy(request -> {
			assertThat(request.items()).hasSize(1);
			assertThat(request.items().get(0).entities()).extracting(Entity::ref).contains(EntityRef.of("Album", "a1"));
		});
	}

	@Test
	void postFilterQueryCanUseCommonResource() {
		List<Photo> photos = List.of(new Photo("1", "alice"), new Photo("2", "bob"));

		assertThat(service.albumWithCommonResource(photos)).hasSize(2);
		assertThat(policies.batchRequests.get(0).items()).extracting(item -> item.resource())
				.containsOnly(EntityRef.of("Album", "a1"));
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
	void postFilterRejectsUnsupportedReturnTypeBeforeInvokingMethod() {
		assertThatThrownBy(() -> service.unsupported()).isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("Collection, array, Map, Optional and Stream");
		assertThatThrownBy(() -> service.unsupportedIterable()).isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("Collection, array, Map, Optional and Stream");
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
	void postFilterOnStreamAuthorizesElementsIndependentlyAndClosesTheSource() {
		AtomicBoolean closed = new AtomicBoolean();
		Stream<Photo> unbounded = Stream.iterate(1, i -> i + 1).map(i -> new Photo(String.valueOf(i), "bob"))
				.onClose(() -> closed.set(true));

		try (Stream<Photo> filtered = service.albumStream(unbounded)) {
			assertThat(filtered.limit(2)).extracting(Photo::id).containsExactly("1", "3");
		}

		assertThat(policies.batchCalls).hasValue(30);
		assertThat(closed).isTrue();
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
	}

	@Configuration
	@EnableMethodSecurity
	static class Config {

		@Bean
		VerifiedPermissionsAuthorizer avp(PolicyStub policies) {
			return new VerifiedPermissionsAuthorizer(policies.blocking(), new DefaultPrincipalResolver(),
					List.of(new AnnotatedEntityResolver()));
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
			DefaultMethodSecurityExpressionHandler handler = new DefaultMethodSecurityExpressionHandler();
			handler.setApplicationContext(context);
			return handler;
		}
	}

	@Target({ ElementType.METHOD, ElementType.TYPE })
	@Retention(RetentionPolicy.RUNTIME)
	@AvpPreAuthorize(action = "DeletePhoto", resourceType = "Photo", resourceId = "#id")
	@interface CanDeletePhoto {
	}

	public static class PhotoAuthorization {

		public AuthorizationQuery viewQuery(String id) {
			return new AuthorizationQuery("ViewPhoto", EntityRef.of("Photo", id), Map.of("source", "query"), null, List
					.of(new Entity(EntityRef.of("Photo", id), Map.of("owner", EntityRef.of("User", "bob")), Set.of())),
					null);
		}

		public AuthorizationRequest viewRequest(String id) {
			return new AuthorizationRequest(PrincipalSource.entity(EntityRef.of("User", "bob")), "ViewPhoto",
					EntityRef.of("Photo", id), Map.of(), List.of());
		}

		public AuthorizationQuery shareQuery(String id) {
			return new AuthorizationQuery("SharePhoto", EntityRef.of("Photo", id), Map.of(), null, List.of(),
					"Custom::Action");
		}

		public AuthorizationQuery returnedPhotoQuery(Photo photo) {
			return new AuthorizationQuery("ViewPhoto", photo, Map.of(), null);
		}

		public AuthorizationQuery filterQuery(Photo photo) {
			return new AuthorizationQuery("ViewPhoto", photo, Map.of(), null,
					List.of(Entity.of(EntityRef.of("Album", "a1"))), null);
		}

		public AuthorizationQuery commonResourceQuery() {
			return new AuthorizationQuery("ViewPhoto", EntityRef.of("Album", "a1"), Map.of(), null);
		}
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

		@AvpPreAuthorize(resourceType = "Album", resourceId = "#albumId", context = "{'query': #query}")
		public void search(String albumId, String query) {
		}

		@AvpPostAuthorize(action = "ViewPhoto")
		public Photo find(String id) {
			return new Photo(id, "bob");
		}

		@AvpPostAuthorize(query = "@photoAuthorization.returnedPhotoQuery(returnObject)")
		public Photo findWithQuery(String id) {
			return new Photo(id, "bob");
		}

		@AvpPostAuthorize(action = "ViewPhoto")
		public Photo findNothing() {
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

		@PreAuthorize("@avp.authorize('ViewPhoto', 'Photo', #id)")
		public String viewWithSpel(String id) {
			return "viewed " + id;
		}
	}
}
