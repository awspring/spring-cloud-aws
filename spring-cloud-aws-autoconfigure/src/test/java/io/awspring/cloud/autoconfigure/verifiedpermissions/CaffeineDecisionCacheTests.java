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

import static org.assertj.core.api.Assertions.assertThat;

import io.awspring.cloud.verifiedpermissions.AuthorizationOutcome;
import io.awspring.cloud.verifiedpermissions.AuthorizationRequest;
import io.awspring.cloud.verifiedpermissions.EntityRef;
import io.awspring.cloud.verifiedpermissions.PolicyStoreTarget;
import io.awspring.cloud.verifiedpermissions.PrincipalSource;
import io.awspring.cloud.verifiedpermissions.VerifiedPermissionsRequestFactory;
import io.awspring.cloud.verifiedpermissions.cache.DecisionCacheKey;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class CaffeineDecisionCacheTests {

	private final AtomicLong nanos = new AtomicLong();

	private final CaffeineDecisionCache cache = new CaffeineDecisionCache(100, nanos::get);

	@Test
	void entryIsReturnedUntilItsTtlElapses() {
		DecisionCacheKey key = key("partition", "1");
		cache.put(key, AuthorizationOutcome.allow("policy"), Duration.ofSeconds(10));

		advance(Duration.ofSeconds(10).minusNanos(1));
		assertThat(cache.get(key)).isEqualTo(AuthorizationOutcome.allow("policy"));

		advance(Duration.ofNanos(1));
		assertThat(cache.get(key)).isNull();
	}

	@Test
	void eachEntryExpiresAfterItsOwnTtl() {
		DecisionCacheKey shortLived = key("partition", "1");
		DecisionCacheKey longLived = key("partition", "2");
		cache.put(shortLived, AuthorizationOutcome.allow("policy"), Duration.ofSeconds(1));
		cache.put(longLived, AuthorizationOutcome.allow("policy"), Duration.ofSeconds(10));

		advance(Duration.ofSeconds(2));

		assertThat(cache.get(shortLived)).isNull();
		assertThat(cache.get(longLived)).isEqualTo(AuthorizationOutcome.allow("policy"));
	}

	@Test
	void ignoresNonPositiveTtl() {
		cache.put(key("partition", "zero"), AuthorizationOutcome.allow("policy"), Duration.ZERO);
		cache.put(key("partition", "negative"), AuthorizationOutcome.allow("policy"), Duration.ofSeconds(-1));

		assertThat(cache.get(key("partition", "zero"))).isNull();
		assertThat(cache.get(key("partition", "negative"))).isNull();
	}

	@Test
	void evictsOnlyTheGivenPartition() {
		DecisionCacheKey evicted = key("epoch-1", "1");
		DecisionCacheKey retained = key("epoch-2", "1");
		cache.put(evicted, AuthorizationOutcome.allow("policy"), Duration.ofSeconds(10));
		cache.put(retained, AuthorizationOutcome.allow("policy"), Duration.ofSeconds(10));

		cache.evictPartition("epoch-1");

		assertThat(cache.get(evicted)).isNull();
		assertThat(cache.get(retained)).isEqualTo(AuthorizationOutcome.allow("policy"));
	}

	private void advance(Duration duration) {
		nanos.addAndGet(duration.toNanos());
	}

	private static DecisionCacheKey key(String partition, String photoId) {
		return DecisionCacheKey.of(new PolicyStoreTarget("store", null, Set.of(), partition), AuthorizationRequest
				.of(PrincipalSource.entity(EntityRef.of("User", "alice")), "ViewPhoto", EntityRef.of("Photo", photoId)),
				new VerifiedPermissionsRequestFactory());
	}
}
