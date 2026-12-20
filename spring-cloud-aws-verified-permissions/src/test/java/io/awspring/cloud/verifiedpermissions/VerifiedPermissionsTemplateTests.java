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
package io.awspring.cloud.verifiedpermissions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.verifiedpermissions.VerifiedPermissionsClient;
import software.amazon.awssdk.services.verifiedpermissions.model.BatchIsAuthorizedOutputItem;
import software.amazon.awssdk.services.verifiedpermissions.model.BatchIsAuthorizedRequest;
import software.amazon.awssdk.services.verifiedpermissions.model.BatchIsAuthorizedResponse;
import software.amazon.awssdk.services.verifiedpermissions.model.BatchIsAuthorizedWithTokenOutputItem;
import software.amazon.awssdk.services.verifiedpermissions.model.BatchIsAuthorizedWithTokenRequest;
import software.amazon.awssdk.services.verifiedpermissions.model.BatchIsAuthorizedWithTokenResponse;
import software.amazon.awssdk.services.verifiedpermissions.model.Decision;
import software.amazon.awssdk.services.verifiedpermissions.model.IsAuthorizedRequest;
import software.amazon.awssdk.services.verifiedpermissions.model.IsAuthorizedResponse;
import software.amazon.awssdk.services.verifiedpermissions.model.IsAuthorizedWithTokenRequest;
import software.amazon.awssdk.services.verifiedpermissions.model.IsAuthorizedWithTokenResponse;
import software.amazon.awssdk.services.verifiedpermissions.model.ThrottlingException;

class VerifiedPermissionsTemplateTests {

	private final PolicyStoreTarget target = new PolicyStoreTarget("ps", null);

	private final PrincipalSource.EntityPrincipal alice = PrincipalSource.entity(new EntityRef("User", "alice"));

	private final AuthorizationRequest viewPhoto = AuthorizationRequest.of(alice, "ViewPhoto",
			new EntityRef("Photo", "42"));

	@Test
	void usesIsAuthorizedForEntityPrincipal() {
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		when(client.isAuthorized(any(IsAuthorizedRequest.class)))
				.thenReturn(IsAuthorizedResponse.builder().decision(Decision.ALLOW).build());

		assertThat(new VerifiedPermissionsTemplate(client).authorize(target, viewPhoto).allowed()).isTrue();
	}

	@Test
	void usesIsAuthorizedWithTokenForTokenPrincipal() {
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		when(client.isAuthorizedWithToken(any(IsAuthorizedWithTokenRequest.class)))
				.thenReturn(IsAuthorizedWithTokenResponse.builder().decision(Decision.DENY).build());

		AuthorizationOutcome outcome = new VerifiedPermissionsTemplate(client).authorize(target, AuthorizationRequest
				.of(PrincipalSource.identityToken("jwt"), "ViewPhoto", new EntityRef("Photo", "1")));

		assertThat(outcome.allowed()).isFalse();
		ArgumentCaptor<IsAuthorizedWithTokenRequest> captor = ArgumentCaptor
				.forClass(IsAuthorizedWithTokenRequest.class);
		verify(client).isAuthorizedWithToken(captor.capture());
		assertThat(captor.getValue().identityToken()).isEqualTo("jwt");
	}

	@Test
	void wrapsSdkErrors() {
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		when(client.isAuthorized(any(IsAuthorizedRequest.class)))
				.thenThrow(ThrottlingException.builder().message("slow down").build());

		assertThatThrownBy(() -> new VerifiedPermissionsTemplate(client).authorize(target, viewPhoto))
				.isInstanceOf(VerifiedPermissionsException.class).hasMessageContaining("IsAuthorized")
				.hasCauseInstanceOf(ThrottlingException.class);
	}

	@Test
	void sendsOneBatchCallPerThirtyItems() {
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		when(client.batchIsAuthorized(any(BatchIsAuthorizedRequest.class)))
				.thenAnswer(invocation -> allow(invocation.getArgument(0)));
		BatchAuthorizationRequest request = new BatchAuthorizationRequest(alice,
				IntStream.range(0, 31).mapToObj(
						i -> BatchAuthorizationRequest.Item.of("ViewPhoto", new EntityRef("Photo", String.valueOf(i))))
						.toList(),
				List.of());

		List<AuthorizationOutcome> outcomes = new VerifiedPermissionsTemplate(client).authorizeAll(target, request);

		assertThat(outcomes).hasSize(31).allMatch(AuthorizationOutcome::allowed);
		verify(client, times(2)).batchIsAuthorized(any(BatchIsAuthorizedRequest.class));
	}

	@Test
	void sendsTheTokenWithEveryTokenBatch() {
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		when(client.batchIsAuthorizedWithToken(any(BatchIsAuthorizedWithTokenRequest.class))).thenAnswer(invocation -> {
			BatchIsAuthorizedWithTokenRequest batch = invocation.getArgument(0);
			return BatchIsAuthorizedWithTokenResponse.builder()
					.results(batch.requests().stream().map(item -> BatchIsAuthorizedWithTokenOutputItem.builder()
							.request(item).decision(Decision.ALLOW).build()).toList())
					.build();
		});
		BatchAuthorizationRequest request = new BatchAuthorizationRequest(PrincipalSource.accessToken("jwt"),
				IntStream.range(0, 31).mapToObj(
						i -> BatchAuthorizationRequest.Item.of("ViewPhoto", new EntityRef("Photo", String.valueOf(i))))
						.toList(),
				List.of());

		List<AuthorizationOutcome> outcomes = new VerifiedPermissionsTemplate(client).authorizeAll(target, request);

		assertThat(outcomes).hasSize(31).allMatch(AuthorizationOutcome::allowed);
		ArgumentCaptor<BatchIsAuthorizedWithTokenRequest> captor = ArgumentCaptor
				.forClass(BatchIsAuthorizedWithTokenRequest.class);
		verify(client, times(2)).batchIsAuthorizedWithToken(captor.capture());
		assertThat(captor.getAllValues()).extracting(BatchIsAuthorizedWithTokenRequest::accessToken)
				.containsExactly("jwt", "jwt");
	}

	@Test
	void wrapsBatchSdkErrorsWithThePolicyStoreAndBatch() {
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		when(client.batchIsAuthorized(any(BatchIsAuthorizedRequest.class)))
				.thenAnswer(invocation -> allow(invocation.getArgument(0)))
				.thenThrow(ThrottlingException.builder().message("slow down").build());
		BatchAuthorizationRequest request = new BatchAuthorizationRequest(alice,
				IntStream.range(0, 31).mapToObj(
						i -> BatchAuthorizationRequest.Item.of("ViewPhoto", new EntityRef("Photo", String.valueOf(i))))
						.toList(),
				List.of());

		assertThatThrownBy(() -> new VerifiedPermissionsTemplate(client).authorizeAll(target, request))
				.isInstanceOf(VerifiedPermissionsException.class)
				.hasMessage("Verified Permissions BatchIsAuthorized (batch 2 of 2) call for policy store ps failed")
				.hasCauseInstanceOf(ThrottlingException.class);
	}

	@Test
	void sendsResourceBatchesWithOneBatchCallPerChunkAndKeepsItemOrder() {
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		// Allow even-numbered users only, so the outcome order is visible.
		when(client.batchIsAuthorized(any(BatchIsAuthorizedRequest.class))).thenAnswer(invocation -> {
			BatchIsAuthorizedRequest batch = invocation.getArgument(0);
			return BatchIsAuthorizedResponse.builder()
					.results(batch.requests().stream()
							.map(item -> BatchIsAuthorizedOutputItem.builder().request(item)
									.decision(Integer.parseInt(item.principal().entityId().substring(1)) % 2 == 0
											? Decision.ALLOW
											: Decision.DENY)
									.build())
							.toList())
					.build();
		});
		ResourceBatchAuthorizationRequest request = new ResourceBatchAuthorizationRequest(new EntityRef("Photo", "42"),
				IntStream.range(0, 31)
						.mapToObj(i -> ResourceBatchAuthorizationRequest.Item
								.of(PrincipalSource.entity(new EntityRef("User", "u" + i)), "EditPhoto"))
						.toList(),
				List.of());

		List<AuthorizationOutcome> outcomes = new VerifiedPermissionsTemplate(client).authorizeAll(target, request);

		assertThat(outcomes).hasSize(31);
		assertThat(IntStream.range(0, 31).filter(i -> outcomes.get(i).allowed()).boxed().toList())
				.containsExactlyElementsOf(IntStream.range(0, 31).filter(i -> i % 2 == 0).boxed().toList());
		ArgumentCaptor<BatchIsAuthorizedRequest> captor = ArgumentCaptor.forClass(BatchIsAuthorizedRequest.class);
		verify(client, times(2)).batchIsAuthorized(captor.capture());
		assertThat(captor.getAllValues()).flatExtracting(BatchIsAuthorizedRequest::requests)
				.extracting(item -> item.resource().entityId()).containsOnly("42");
	}

	@Test
	void wrapsResourceBatchSdkErrorsWithThePolicyStoreAndBatch() {
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		when(client.batchIsAuthorized(any(BatchIsAuthorizedRequest.class)))
				.thenAnswer(invocation -> allow(invocation.getArgument(0)))
				.thenThrow(ThrottlingException.builder().message("slow down").build());
		ResourceBatchAuthorizationRequest request = new ResourceBatchAuthorizationRequest(new EntityRef("Photo", "42"),
				IntStream.range(0, 31)
						.mapToObj(i -> ResourceBatchAuthorizationRequest.Item
								.of(PrincipalSource.entity(new EntityRef("User", "u" + i)), "EditPhoto"))
						.toList(),
				List.of());

		assertThatThrownBy(() -> new VerifiedPermissionsTemplate(client).authorizeAll(target, request))
				.isInstanceOf(VerifiedPermissionsException.class)
				.hasMessage("Verified Permissions BatchIsAuthorized (batch 2 of 2) call for policy store ps failed")
				.hasCauseInstanceOf(ThrottlingException.class);
	}

	@Test
	void defaultResourceBatchAsksOneQuestionPerItemWithSharedAndItemEntities() {
		List<AuthorizationRequest> asked = new ArrayList<>();
		VerifiedPermissionsOperations operations = new VerifiedPermissionsOperations() {
			@Override
			public VerifiedPermissionsRequestFactory requestFactory() {
				return new VerifiedPermissionsRequestFactory();
			}

			@Override
			public AuthorizationOutcome authorize(PolicyStoreTarget target, AuthorizationRequest request) {
				asked.add(request);
				return request.principal().equals(alice) ? AuthorizationOutcome.allow("p1")
						: AuthorizationOutcome.deny();
			}

			@Override
			public List<AuthorizationOutcome> authorizeAll(PolicyStoreTarget target,
					BatchAuthorizationRequest request) {
				throw new UnsupportedOperationException();
			}
		};
		Entity photo = Entity.of(new EntityRef("Photo", "42"));
		Entity team = Entity.of(new EntityRef("Team", "t1"));
		PrincipalSource.EntityPrincipal bob = PrincipalSource.entity(new EntityRef("User", "bob"));
		ResourceBatchAuthorizationRequest request = ResourceBatchAuthorizationRequest.builder(photo.ref())
				.addItem(alice, "EditPhoto").addItem(ResourceBatchAuthorizationRequest.Item.builder(bob, "EditPhoto")
						.context(Map.of("mfa", true)).entities(team).actionType("Action").build())
				.sharedEntities(photo).build();

		List<AuthorizationOutcome> outcomes = operations.authorizeAll(target, request);

		assertThat(outcomes).extracting(AuthorizationOutcome::allowed).containsExactly(true, false);
		assertThat(asked).containsExactly(
				new AuthorizationRequest(alice, "EditPhoto", photo.ref(), Map.of(), List.of(photo)),
				new AuthorizationRequest(bob, "EditPhoto", photo.ref(), Map.of("mfa", true), List.of(photo, team),
						"Action"));
	}

	@Test
	void exposesTheRequestFactoryItUses() {
		VerifiedPermissionsRequestFactory factory = new VerifiedPermissionsRequestFactory();

		assertThat(new VerifiedPermissionsTemplate(mock(VerifiedPermissionsClient.class), factory).requestFactory())
				.isSameAs(factory);
	}

	@Test
	void rejectsMissingTarget() {
		VerifiedPermissionsTemplate template = new VerifiedPermissionsTemplate(mock(VerifiedPermissionsClient.class));

		assertThatThrownBy(() -> template.authorize(null, viewPhoto)).isInstanceOf(IllegalArgumentException.class)
				.hasMessage("target must not be null");
	}

	@Test
	void wrapsAResponseThatCannotBeReadButNotARequestThatCannotBeConverted() {
		VerifiedPermissionsClient client = mock(VerifiedPermissionsClient.class);
		when(client.batchIsAuthorized(any(BatchIsAuthorizedRequest.class)))
				.thenReturn(BatchIsAuthorizedResponse.builder().results(List.of()).build());
		VerifiedPermissionsTemplate template = new VerifiedPermissionsTemplate(client);
		BatchAuthorizationRequest batch = BatchAuthorizationRequest.builder(alice)
				.items(BatchAuthorizationRequest.Item.of("ViewPhoto", new EntityRef("Photo", "1"))).build();
		AuthorizationRequest unconvertible = AuthorizationRequest
				.builder(alice, "ViewPhoto", new EntityRef("Photo", "1")).context(Map.of("value", new Object()))
				.build();

		assertThatThrownBy(() -> template.authorizeAll(target, batch)).isInstanceOf(VerifiedPermissionsException.class)
				.hasMessage("Verified Permissions BatchIsAuthorized call for policy store ps failed")
				.hasCauseInstanceOf(IllegalStateException.class);
		assertThatThrownBy(() -> template.authorize(target, unconvertible)).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("Cannot convert");
	}

	private static BatchIsAuthorizedResponse allow(BatchIsAuthorizedRequest request) {
		return BatchIsAuthorizedResponse.builder()
				.results(request.requests().stream().map(
						item -> BatchIsAuthorizedOutputItem.builder().request(item).decision(Decision.ALLOW).build())
						.toList())
				.build();
	}
}
