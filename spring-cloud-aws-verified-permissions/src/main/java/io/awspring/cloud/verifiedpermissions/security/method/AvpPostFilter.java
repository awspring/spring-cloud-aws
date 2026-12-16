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

import io.awspring.cloud.verifiedpermissions.security.TokenModeOverride;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Removes the returned elements the current user may not perform the action on. Elements with identical effective
 * entity graphs are checked with {@code BatchIsAuthorized}, up to 30 per call. Elements with different graphs are
 * evaluated separately so that one element's entities cannot influence another element's decision. Order is preserved
 * and a new collection is returned. A {@code Set} stays a set of the same kind; any other collection keeps its
 * duplicates, and the result is of the declared return type.
 * <p>
 * Supported return types: {@link java.util.Collection}, arrays, {@link java.util.Map}, {@link java.util.Optional} and
 * {@link java.util.stream.Stream}. For a map, the entry value is used as the resource when {@link #action()} is set and
 * {@code filterObject} is the {@link java.util.Map.Entry}. For an {@code Optional}, a denied value becomes
 * {@link java.util.Optional#empty()}.
 *
 * <pre class="code">
 * &#64;AvpPostFilter(action = "ViewPhoto")
 * List&lt;Photo&gt; album(String albumId);
 * </pre>
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
@Target({ ElementType.METHOD, ElementType.TYPE, ElementType.ANNOTATION_TYPE })
@Retention(RetentionPolicy.RUNTIME)
@Inherited
@Documented
public @interface AvpPostFilter {

	/**
	 * SpEL expression for a complete per-element authorization query. The expression must evaluate to an
	 * {@link io.awspring.cloud.verifiedpermissions.security.AuthorizationQuery}. The current element is available as
	 * {@code filterObject}. Mutually exclusive with {@link #action()} and {@link #context()}.
	 */
	String query() default "";

	/**
	 * The action id checked for every element. Required unless {@link #query()} is set.
	 */
	String action() default "";

	/**
	 * Per-item SpEL expression for Cedar context. The current element is {@code filterObject}.
	 */
	String context() default "";

	/**
	 * Principal mode for this call, or {@link TokenModeOverride#DEFAULT}.
	 */
	TokenModeOverride tokenMode() default TokenModeOverride.DEFAULT;

	/**
	 * Related-entity traversal depth for every element. The default, {@code -1}, uses
	 * {@code spring.cloud.aws.verified-permissions.entity-loading.max-depth}. A depth set on the {@link #query()}
	 * result takes precedence.
	 */
	int maxDepth() default -1;
}
