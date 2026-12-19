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

import io.awspring.cloud.verifiedpermissions.AuthorizationOutcome;
import io.awspring.cloud.verifiedpermissions.EntityRef;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.util.Assert;

/**
 * A Spring Security {@link org.springframework.security.authorization.AuthorizationResult} carrying the Verified
 * Permissions diagnostics. It reaches {@code AuthorizationDeniedException#getAuthorizationResult()}, authorization
 * events and observations.
 * <p>
 * {@link #toString()} prints the action, resource and policy ids only, never entity attributes or tokens.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
public class AvpAuthorizationResult extends AuthorizationDecision {

	private static final long serialVersionUID = 1L;

	private static final String UNAUTHENTICATED_REASON = "no authenticated principal";

	@Nullable
	private final String action;

	@Nullable
	private final EntityRef resource;

	private final List<String> determiningPolicies;

	private final List<String> errors;

	@Nullable
	private final String reason;

	private final boolean unauthenticated;

	AvpAuthorizationResult(boolean granted, @Nullable String action, @Nullable EntityRef resource,
			List<String> determiningPolicies, List<String> errors, @Nullable String reason, boolean unauthenticated) {
		super(granted);
		this.action = action;
		this.resource = resource;
		this.determiningPolicies = List.copyOf(determiningPolicies);
		this.errors = List.copyOf(errors);
		this.reason = reason;
		this.unauthenticated = unauthenticated;
	}

	public static AvpAuthorizationResult of(String action, EntityRef resource, AuthorizationOutcome outcome) {
		Assert.notNull(action, "action must not be null");
		Assert.notNull(resource, "resource must not be null");
		Assert.notNull(outcome, "outcome must not be null");
		return new AvpAuthorizationResult(outcome.allowed(), action, resource, outcome.determiningPolicies(),
				outcome.errors(), null, false);
	}

	/**
	 * Creates a denial for a caller that is not authenticated.
	 * @param action the action, or {@code null} when it is not known, for example for a post-filter query
	 * @param resource the resource, or {@code null} when it is not known
	 * @return the result
	 */
	public static AvpAuthorizationResult unauthenticated(@Nullable String action, @Nullable EntityRef resource) {
		return new AvpAuthorizationResult(false, action, resource, List.of(), List.of(), UNAUTHENTICATED_REASON, true);
	}

	/**
	 * Creates a denial made without calling Verified Permissions.
	 * @param action the action
	 * @param resource the resource, or {@code null} when it could not be determined
	 * @param reason why the call was denied
	 * @return the result
	 */
	public static AvpAuthorizationResult denied(String action, @Nullable EntityRef resource, String reason) {
		Assert.notNull(action, "action must not be null");
		Assert.notNull(reason, "reason must not be null");
		return new AvpAuthorizationResult(false, action, resource, List.of(), List.of(), reason, false);
	}

	/**
	 * @return the action, or {@code null} when it is not known
	 */
	@Nullable
	public String getAction() {
		return action;
	}

	/**
	 * @return the resource, or {@code null} when it could not be determined, for example because the resource
	 * expression evaluated to {@code null}
	 */
	@Nullable
	public EntityRef getResource() {
		return resource;
	}

	/**
	 * @return ids of the policies that produced the decision
	 */
	public List<String> getDeterminingPolicies() {
		return determiningPolicies;
	}

	/**
	 * @return evaluation errors reported by Verified Permissions
	 */
	public List<String> getErrors() {
		return errors;
	}

	/**
	 * @return why the decision was made without calling Verified Permissions, or {@code null}
	 */
	@Nullable
	public String getReason() {
		return reason;
	}

	/**
	 * Returns whether this result represents a missing authenticated principal.
	 * @return {@code true} when no authenticated principal was available
	 */
	public boolean isUnauthenticated() {
		return unauthenticated;
	}

	@Override
	public String toString() {
		return "AvpAuthorizationResult[granted=" + isGranted() + ", action=" + action + ", resource=" + resource
				+ ", determiningPolicies=" + determiningPolicies + (errors.isEmpty() ? "" : ", errors=" + errors.size())
				+ (reason == null ? "" : ", reason=" + reason) + "]";
	}
}
