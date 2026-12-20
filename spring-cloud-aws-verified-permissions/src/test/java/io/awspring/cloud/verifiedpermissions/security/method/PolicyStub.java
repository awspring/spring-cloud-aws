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

import io.awspring.cloud.verifiedpermissions.AuthorizationOutcome;
import io.awspring.cloud.verifiedpermissions.AuthorizationRequest;
import io.awspring.cloud.verifiedpermissions.BatchAuthorizationRequest;
import io.awspring.cloud.verifiedpermissions.PolicyStoreTarget;
import io.awspring.cloud.verifiedpermissions.VerifiedPermissionsOperations;
import io.awspring.cloud.verifiedpermissions.VerifiedPermissionsRequestFactory;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import software.amazon.awssdk.services.verifiedpermissions.model.BatchIsAuthorizedRequest;

/**
 * In-memory policy store for tests: allows exactly the {@code "<action> <resource>"} pairs it was given, for example
 * {@code "ViewPhoto Photo::\"1\""}. Like {@code VerifiedPermissionsTemplate}, it converts every request with the
 * default {@link VerifiedPermissionsRequestFactory} first, so requests the factory rejects fail here too.
 */
public class PolicyStub {

	private final Set<String> allowed;

	private final VerifiedPermissionsRequestFactory requestFactory = new VerifiedPermissionsRequestFactory();

	/**
	 * Requests sent one at a time with {@code authorize}.
	 */
	final List<AuthorizationRequest> requests = new CopyOnWriteArrayList<>();

	/**
	 * Requests sent with {@code authorizeAll}, as the operations received them.
	 */
	final List<BatchAuthorizationRequest> batchRequests = new CopyOnWriteArrayList<>();

	/**
	 * Every authorization question in the order it was asked: single requests and batch items, each batch item with the
	 * principal of its batch.
	 */
	final List<AuthorizationRequest> questions = new CopyOnWriteArrayList<>();

	/**
	 * The SDK batch requests the request factory built from {@link #batchRequests}, at most 30 items each.
	 */
	final List<BatchIsAuthorizedRequest> sdkBatches = new CopyOnWriteArrayList<>();

	final AtomicInteger singleCalls = new AtomicInteger();

	final AtomicInteger batchCalls = new AtomicInteger();

	public PolicyStub(String... allowed) {
		this.allowed = Set.of(allowed);
	}

	AuthorizationOutcome decide(String action, Object resource) {
		return allowed.contains(action + " " + resource) ? AuthorizationOutcome.allow("policy-1")
				: AuthorizationOutcome.deny();
	}

	VerifiedPermissionsOperations blocking() {
		return new VerifiedPermissionsOperations() {
			@Override
			public VerifiedPermissionsRequestFactory requestFactory() {
				return requestFactory;
			}

			@Override
			public AuthorizationOutcome authorize(PolicyStoreTarget target, AuthorizationRequest request) {
				requestFactory.isAuthorized(target, request);
				singleCalls.incrementAndGet();
				requests.add(request);
				questions.add(request);
				return decide(request.action(), request.resource());
			}

			@Override
			public List<AuthorizationOutcome> authorizeAll(PolicyStoreTarget target,
					BatchAuthorizationRequest request) {
				List<BatchIsAuthorizedRequest> sdkRequests = requestFactory.batchIsAuthorized(target, request);
				batchCalls.incrementAndGet();
				batchRequests.add(request);
				sdkBatches.addAll(sdkRequests);
				request.items().forEach(item -> questions.add(new AuthorizationRequest(request.principal(),
						item.action(), item.resource(), item.context(), item.entities(), item.actionType())));
				return request.items().stream().map(item -> decide(item.action(), item.resource())).toList();
			}
		};
	}
}
