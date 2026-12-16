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

import io.awspring.cloud.verifiedpermissions.EntityRef;
import org.aopalliance.intercept.MethodInvocation;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.Authentication;
import org.springframework.util.Assert;

/**
 * Metadata available while resolving one authorization call.
 *
 * @param authentication the caller's authentication, if any
 * @param action the action id
 * @param resource the resource identifier
 * @param methodInvocation the secured method invocation, if any
 * @param returnObject the method return value, if any
 * @param tokenModeOverride token mode override supplied by the annotation
 * @param actionType the action type, if one was supplied
 * @param maxDepth related-entity traversal depth for this call, or {@link #DEFAULT_MAX_DEPTH} to use the configured
 * {@code entity-loading.max-depth}
 * @author Matej Nedic
 * @since 4.3.0
 */
public record AuthorizationCall(@Nullable Authentication authentication, String action, EntityRef resource,
		@Nullable MethodInvocation methodInvocation, @Nullable Object returnObject,
		TokenModeOverride tokenModeOverride, @Nullable String actionType, int maxDepth) {

	/**
	 * Marker for "use the configured {@code entity-loading.max-depth}".
	 */
	public static final int DEFAULT_MAX_DEPTH = -1;

	public AuthorizationCall {
		Assert.isTrue(maxDepth >= DEFAULT_MAX_DEPTH, "maxDepth must be -1 (configured default) or not negative");
	}

	public AuthorizationCall(@Nullable Authentication authentication, String action, EntityRef resource,
			@Nullable MethodInvocation methodInvocation, @Nullable Object returnObject,
			TokenModeOverride tokenModeOverride, @Nullable String actionType) {
		this(authentication, action, resource, methodInvocation, returnObject, tokenModeOverride, actionType,
				DEFAULT_MAX_DEPTH);
	}

	public AuthorizationCall(@Nullable Authentication authentication, String action, EntityRef resource,
			@Nullable MethodInvocation methodInvocation, @Nullable Object returnObject,
			TokenModeOverride tokenModeOverride) {
		this(authentication, action, resource, methodInvocation, returnObject, tokenModeOverride, null);
	}
}
