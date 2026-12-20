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

import java.util.ArrayList;
import java.util.List;
import org.springframework.util.Assert;

/**
 * Blocking operations against an Amazon Verified Permissions policy store.
 * <p>
 * This low-level API supports trusted backend and non-web authorization checks. It does not authenticate the supplied
 * principal; callers are responsible for establishing it. For authenticated web and application calls, use the Spring
 * Security authorizer instead.
 * <p>
 * This integration is experimental. Its APIs and behavior may change before it is declared stable.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
public interface VerifiedPermissionsOperations {

	/**
	 * Returns the request factory this implementation uses to build Verified Permissions requests.
	 * {@code VerifiedPermissionsAuthorizer} uses it to compare entity identifiers with the requests that are actually
	 * sent, so that request data cannot redefine the authenticated principal. An implementation must return the factory
	 * it builds its requests with; an implementation that does not use one returns a
	 * {@code new VerifiedPermissionsRequestFactory()}.
	 * @return the factory used to build requests
	 */
	VerifiedPermissionsRequestFactory requestFactory();

	/**
	 * Answers one authorization question with {@code IsAuthorized}, or {@code IsAuthorizedWithToken} when the principal
	 * is a token.
	 * @throws VerifiedPermissionsException when the call fails or its response cannot be read
	 * @throws IllegalArgumentException when the request cannot be converted, before any call is made
	 */
	AuthorizationOutcome authorize(PolicyStoreTarget target, AuthorizationRequest request);

	/**
	 * Answers several questions for one principal with {@code BatchIsAuthorized} or {@code BatchIsAuthorizedWithToken},
	 * split into calls of the request factory's maximum batch size.
	 * @return one outcome per item, in item order
	 * @throws VerifiedPermissionsException when a call fails or its response cannot be read
	 * @throws IllegalArgumentException when the request cannot be converted, before any call is made
	 */
	List<AuthorizationOutcome> authorizeAll(PolicyStoreTarget target, BatchAuthorizationRequest request);

	/**
	 * Answers questions about one resource for several principals, for example which of several users may edit a
	 * document. Principals are entity principals, so this uses {@code BatchIsAuthorized}.
	 * <p>
	 * The default implementation asks one {@link #authorize} question per item, with the shared entities and the
	 * entities of that item. {@link VerifiedPermissionsTemplate} sends {@code BatchIsAuthorized} calls instead, split
	 * into calls of the request factory's maximum batch size.
	 * @return one outcome per item, in item order
	 * @throws VerifiedPermissionsException when a call fails or its response cannot be read
	 * @throws IllegalArgumentException when the request cannot be converted, before any call is made
	 */
	default List<AuthorizationOutcome> authorizeAll(PolicyStoreTarget target,
			ResourceBatchAuthorizationRequest request) {
		Assert.notNull(target, "target must not be null");
		Assert.notNull(request, "request must not be null");
		List<AuthorizationOutcome> outcomes = new ArrayList<>(request.items().size());
		for (ResourceBatchAuthorizationRequest.Item item : request.items()) {
			List<Entity> entities = new ArrayList<>(request.sharedEntities());
			entities.addAll(item.entities());
			outcomes.add(authorize(target, new AuthorizationRequest(item.principal(), item.action(), request.resource(),
					item.context(), entities, item.actionType())));
		}
		return outcomes;
	}
}
