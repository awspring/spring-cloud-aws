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

import static org.assertj.core.api.Assertions.assertThat;

import io.awspring.cloud.verifiedpermissions.AuthorizationOutcome;
import io.awspring.cloud.verifiedpermissions.EntityRef;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.authorization.AuthorizationDeniedException;

class AvpAuthorizationResultTests {

	@Test
	void survivesSerializationInsideAnAuthorizationDeniedException() throws Exception {
		AvpAuthorizationResult result = AvpAuthorizationResult.of("ViewPhoto", EntityRef.of("PhotoFlash::Photo", 42),
				new AuthorizationOutcome(false, List.of("policy-1"), List.of("error-1")));

		AuthorizationDeniedException copy = roundTrip(new AuthorizationDeniedException("denied", result));

		assertThat(copy.getAuthorizationResult()).isInstanceOfSatisfying(AvpAuthorizationResult.class, decision -> {
			assertThat(decision.isGranted()).isFalse();
			assertThat(decision.getAction()).isEqualTo("ViewPhoto");
			assertThat(decision.getResource()).isEqualTo(new EntityRef("PhotoFlash::Photo", "42"));
			assertThat(decision.getDeterminingPolicies()).containsExactly("policy-1");
			assertThat(decision.getErrors()).containsExactly("error-1");
			assertThat(decision.getReason()).isNull();
			assertThat(decision.isUnauthenticated()).isFalse();
		});
	}

	@Test
	void keepsTheUnauthenticatedFlagAcrossSerialization() throws Exception {
		AvpAuthorizationResult copy = roundTrip(
				AvpAuthorizationResult.unauthenticated("ViewPhoto", EntityRef.of("Photo", "1")));

		assertThat(copy.isUnauthenticated()).isTrue();
		assertThat(copy.getReason()).isEqualTo("no authenticated principal");
		assertThat(copy.getResource()).isEqualTo(EntityRef.of("Photo", "1"));
	}

	@SuppressWarnings("unchecked")
	private static <T> T roundTrip(T value) throws Exception {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
			out.writeObject(value);
		}
		try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
			return (T) in.readObject();
		}
	}
}
