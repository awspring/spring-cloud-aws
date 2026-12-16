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
package io.awspring.cloud.verifiedpermissions.cache;

import io.awspring.cloud.verifiedpermissions.AuthorizationOutcome;
import java.time.Duration;
import org.jspecify.annotations.Nullable;

/**
 * Strategy for optional cross-request authorization decision caching.
 * <p>
 * Expiry is relative: {@link #put(DecisionCacheKey, AuthorizationOutcome, Duration)} receives how long the decision may
 * be reused, so implementations can measure it with a monotonic time source such as {@link System#nanoTime()} instead
 * of the wall clock.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
public interface DecisionCache {
	@Nullable
	AuthorizationOutcome get(DecisionCacheKey key);

	/**
	 * Stores a decision.
	 * @param key the decision key
	 * @param outcome the decision
	 * @param ttl how long the decision may be reused, measured from this call; always positive
	 */
	void put(DecisionCacheKey key, AuthorizationOutcome outcome, Duration ttl);

	void evictPartition(String cachePartition);
}
