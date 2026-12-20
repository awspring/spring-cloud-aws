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
import java.util.function.Supplier;
import org.springframework.util.Assert;
import software.amazon.awssdk.services.verifiedpermissions.VerifiedPermissionsClient;
import software.amazon.awssdk.services.verifiedpermissions.model.BatchIsAuthorizedRequest;
import software.amazon.awssdk.services.verifiedpermissions.model.BatchIsAuthorizedWithTokenRequest;
import software.amazon.awssdk.services.verifiedpermissions.model.IsAuthorizedRequest;
import software.amazon.awssdk.services.verifiedpermissions.model.IsAuthorizedWithTokenRequest;

/**
 * {@link VerifiedPermissionsOperations} backed by the blocking {@link VerifiedPermissionsClient}.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
public class VerifiedPermissionsTemplate implements VerifiedPermissionsOperations {

	private final VerifiedPermissionsClient client;

	private final VerifiedPermissionsRequestFactory requestFactory;

	public VerifiedPermissionsTemplate(VerifiedPermissionsClient client) {
		this(client, new VerifiedPermissionsRequestFactory());
	}

	/**
	 * @param client the Verified Permissions client
	 * @param requestFactory the factory that builds every request; {@link #requestFactory()} returns it so that the
	 *     authorizer uses the same conversion for principal checks
	 */
	public VerifiedPermissionsTemplate(VerifiedPermissionsClient client,
			VerifiedPermissionsRequestFactory requestFactory) {
		Assert.notNull(client, "client must not be null");
		Assert.notNull(requestFactory, "requestFactory must not be null");
		this.client = client;
		this.requestFactory = requestFactory;
	}

	@Override
	public VerifiedPermissionsRequestFactory requestFactory() {
		return this.requestFactory;
	}

	@Override
	public AuthorizationOutcome authorize(PolicyStoreTarget target, AuthorizationRequest request) {
		Assert.notNull(target, "target must not be null");
		Assert.notNull(request, "request must not be null");
		if (request.principal() instanceof PrincipalSource.EntityPrincipal) {
			IsAuthorizedRequest sdkRequest = requestFactory.isAuthorized(target, request);
			return call("IsAuthorized", target, () -> requestFactory.outcome(client.isAuthorized(sdkRequest)));
		}
		IsAuthorizedWithTokenRequest sdkRequest = requestFactory.isAuthorizedWithToken(target, request);
		return call("IsAuthorizedWithToken", target,
				() -> requestFactory.outcome(client.isAuthorizedWithToken(sdkRequest)));
	}

	@Override
	public List<AuthorizationOutcome> authorizeAll(PolicyStoreTarget target, BatchAuthorizationRequest request) {
		Assert.notNull(target, "target must not be null");
		Assert.notNull(request, "request must not be null");
		List<AuthorizationOutcome> outcomes = new ArrayList<>(request.items().size());
		if (request.principal() instanceof PrincipalSource.EntityPrincipal) {
			List<BatchIsAuthorizedRequest> batches = requestFactory.batchIsAuthorized(target, request);
			for (int i = 0; i < batches.size(); i++) {
				BatchIsAuthorizedRequest batch = batches.get(i);
				outcomes.addAll(call(chunk("BatchIsAuthorized", i, batches.size()), target,
						() -> requestFactory.outcomes(batch, client.batchIsAuthorized(batch))));
			}
		}
		else {
			List<BatchIsAuthorizedWithTokenRequest> batches = requestFactory.batchIsAuthorizedWithToken(target,
					request);
			for (int i = 0; i < batches.size(); i++) {
				BatchIsAuthorizedWithTokenRequest batch = batches.get(i);
				outcomes.addAll(call(chunk("BatchIsAuthorizedWithToken", i, batches.size()), target,
						() -> requestFactory.outcomes(batch, client.batchIsAuthorizedWithToken(batch))));
			}
		}
		return outcomes;
	}

	@Override
	public List<AuthorizationOutcome> authorizeAll(PolicyStoreTarget target,
			ResourceBatchAuthorizationRequest request) {
		Assert.notNull(target, "target must not be null");
		Assert.notNull(request, "request must not be null");
		List<AuthorizationOutcome> outcomes = new ArrayList<>(request.items().size());
		List<BatchIsAuthorizedRequest> batches = requestFactory.batchIsAuthorized(target, request);
		for (int i = 0; i < batches.size(); i++) {
			BatchIsAuthorizedRequest batch = batches.get(i);
			outcomes.addAll(call(chunk("BatchIsAuthorized", i, batches.size()), target,
					() -> requestFactory.outcomes(batch, client.batchIsAuthorized(batch))));
		}
		return outcomes;
	}

	private static String chunk(String operation, int index, int count) {
		return count == 1 ? operation : operation + " (batch " + (index + 1) + " of " + count + ")";
	}

	/**
	 * Sends a request and reads its response. Request conversion errors are thrown before this method is called, so
	 * every failure here is a failed call: an SDK error, or a response that cannot be read, such as a wrong number of
	 * batch results.
	 */
	private static <T> T call(String operation, PolicyStoreTarget target, Supplier<T> call) {
		try {
			return call.get();
		}
		catch (RuntimeException e) {
			throw new VerifiedPermissionsException("Verified Permissions " + operation + " call for policy store "
					+ target.policyStoreId() + " failed", e);
		}
	}
}
