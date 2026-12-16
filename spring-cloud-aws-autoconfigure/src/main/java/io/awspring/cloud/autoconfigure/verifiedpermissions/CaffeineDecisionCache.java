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
package io.awspring.cloud.autoconfigure.verifiedpermissions;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import com.github.benmanes.caffeine.cache.Ticker;
import io.awspring.cloud.verifiedpermissions.AuthorizationOutcome;
import io.awspring.cloud.verifiedpermissions.cache.DecisionCache;
import io.awspring.cloud.verifiedpermissions.cache.DecisionCacheKey;
import java.time.Duration;
import org.jspecify.annotations.Nullable;

/**
 * Caffeine-backed {@link DecisionCache}. Each entry expires after its own TTL, measured with Caffeine's monotonic
 * {@link Ticker}.
 */
final class CaffeineDecisionCache implements DecisionCache {

	private final Cache<DecisionCacheKey, Entry> cache;

	CaffeineDecisionCache(long maxSize) {
		this(maxSize, Ticker.systemTicker());
	}

	CaffeineDecisionCache(long maxSize, Ticker ticker) {
		this.cache = Caffeine.newBuilder().maximumSize(maxSize).ticker(ticker)
				.expireAfter(Expiry.writing((DecisionCacheKey key, Entry entry) -> entry.ttl())).build();
	}

	@Override
	@Nullable
	public AuthorizationOutcome get(DecisionCacheKey key) {
		Entry entry = cache.getIfPresent(key);
		return entry == null ? null : entry.outcome();
	}

	@Override
	public void put(DecisionCacheKey key, AuthorizationOutcome outcome, Duration ttl) {
		if (!ttl.isZero() && !ttl.isNegative()) {
			cache.put(key, new Entry(outcome, ttl));
		}
	}

	@Override
	public void evictPartition(String cachePartition) {
		cache.asMap().keySet().removeIf(key -> key.cachePartition().equals(cachePartition));
	}

	private record Entry(AuthorizationOutcome outcome, Duration ttl) {
	}
}
