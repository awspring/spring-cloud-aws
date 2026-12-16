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

import io.awspring.cloud.verifiedpermissions.AuthorizationRequest;
import io.awspring.cloud.verifiedpermissions.EntityRef;
import io.awspring.cloud.verifiedpermissions.PolicyStoreTarget;
import io.awspring.cloud.verifiedpermissions.PrincipalSource;
import io.awspring.cloud.verifiedpermissions.VerifiedPermissionsRequestFactory;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.util.Assert;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.SdkField;
import software.amazon.awssdk.core.SdkPojo;
import software.amazon.awssdk.core.util.SdkAutoConstructList;
import software.amazon.awssdk.core.util.SdkAutoConstructMap;

/**
 * Identity of one authorization decision: the cache partition plus a SHA-256 digest of the Verified Permissions request
 * ({@code IsAuthorized} or {@code IsAuthorizedWithToken}) that answers it. Two keys are equal only when the requests
 * sent to Verified Permissions carry the same values.
 * <p>
 * The request, including any raw token, context and entity attributes, is not retained; only its digest is. The digest
 * is still derived from the token, so a cached decision stays linked to the token that produced it.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
public final class DecisionCacheKey {

	private final String cachePartition;
	private final String policyStoreId;
	private final String action;
	private final EntityRef resource;
	private final String requestDigest;

	DecisionCacheKey(String cachePartition, String policyStoreId, String action, EntityRef resource,
			String requestDigest) {
		this.cachePartition = cachePartition;
		this.policyStoreId = policyStoreId;
		this.action = action;
		this.resource = resource;
		this.requestDigest = requestDigest;
	}

	/**
	 * Creates the key of one authorization decision from the request the given factory would send for it.
	 * @param target the policy store target
	 * @param request the authorization request
	 * @param requestFactory the factory that translates the request for Verified Permissions
	 * @return the key
	 */
	public static DecisionCacheKey of(PolicyStoreTarget target, AuthorizationRequest request,
			VerifiedPermissionsRequestFactory requestFactory) {
		Assert.notNull(target, "target must not be null");
		Assert.notNull(request, "request must not be null");
		Assert.notNull(requestFactory, "requestFactory must not be null");
		SdkPojo sdkRequest = request.principal() instanceof PrincipalSource.EntityPrincipal
				? requestFactory.isAuthorized(target, request)
				: requestFactory.isAuthorizedWithToken(target, request);
		return new DecisionCacheKey(target.cachePartition(), target.policyStoreId(), request.action(),
				request.resource(), digest(sdkRequest));
	}

	/**
	 * The application-controlled partition, used by {@link DecisionCache#evictPartition(String)}.
	 */
	public String cachePartition() {
		return cachePartition;
	}

	public String policyStoreId() {
		return policyStoreId;
	}

	public String action() {
		return action;
	}

	public EntityRef resource() {
		return resource;
	}

	@Override
	public boolean equals(@Nullable Object other) {
		return this == other || other instanceof DecisionCacheKey key && cachePartition.equals(key.cachePartition)
				&& requestDigest.equals(key.requestDigest);
	}

	@Override
	public int hashCode() {
		return Objects.hash(cachePartition, requestDigest);
	}

	@Override
	public String toString() {
		return "DecisionCacheKey[partition=" + cachePartition + ", policyStore=" + policyStoreId + ", action=" + action
				+ ", resource=" + resource + "]";
	}

	static String digest(SdkPojo request) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(utf16(canonical(request))));
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	/**
	 * Returns the UTF-16 code units of the text. Unlike a charset encoder, this never replaces a lone surrogate, so
	 * distinct strings always produce distinct bytes.
	 */
	private static byte[] utf16(String text) {
		ByteBuffer bytes = ByteBuffer.allocate(text.length() * 2);
		bytes.asCharBuffer().put(text);
		return bytes.array();
	}

	/**
	 * Walks the SDK request through its {@link SdkPojo#sdkFields()} and writes a prefix-free text: every value starts
	 * with a type tag, every string is length-prefixed and every composite carries its element count, so distinct
	 * requests never produce the same text. Values are read from the fields directly, never through {@code toString()},
	 * which redacts sensitive fields.
	 * <p>
	 * List elements and map entries are sorted. No list in an {@code IsAuthorized} or {@code IsAuthorizedWithToken}
	 * request is ordered (entities, parents and Cedar sets), so sorting only lets equal requests share a key.
	 */
	static String canonical(@Nullable Object value) {
		StringBuilder out = new StringBuilder();
		encode(value, out);
		return out.toString();
	}

	private static void encode(@Nullable Object value, StringBuilder out) {
		if (value == null) {
			out.append('n');
		}
		else if (value instanceof SdkAutoConstructList<?> || value instanceof SdkAutoConstructMap<?, ?>) {
			// the SDK fills unset list and map members with these placeholders; an unset member must not encode
			// like an explicitly empty one, or an empty Cedar set and an empty Cedar record would share a key
			out.append('n');
		}
		else if (value instanceof SdkPojo pojo) {
			text('o', pojo.getClass().getName(), out);
			List<SdkField<?>> fields = pojo.sdkFields();
			out.append(fields.size()).append(':');
			for (SdkField<?> field : fields) {
				text('s', field.memberName(), out);
				encode(field.getValueOrDefault(pojo), out);
			}
		}
		else if (value instanceof String text) {
			text('s', text, out);
		}
		else if (value instanceof Boolean bool) {
			out.append(bool ? "b1" : "b0");
		}
		else if (value instanceof Long || value instanceof Integer || value instanceof Short) {
			text('l', value.toString(), out);
		}
		else if (value instanceof BigDecimal || value instanceof Double || value instanceof Float) {
			text('d', value.toString(), out);
		}
		else if (value instanceof Instant instant) {
			text('t', instant.toString(), out);
		}
		else if (value instanceof SdkBytes bytes) {
			text('y', bytes.asString(StandardCharsets.ISO_8859_1), out);
		}
		else if (value instanceof List<?> list) {
			composite('c', list.stream().map(DecisionCacheKey::canonical).toList(), out);
		}
		else if (value instanceof Map<?, ?> map) {
			List<String> entries = new ArrayList<>(map.size());
			map.forEach((key, element) -> entries.add(canonical(key) + canonical(element)));
			composite('m', entries, out);
		}
		else {
			throw new IllegalStateException(
					"Cannot build a decision cache key for request value of type " + value.getClass().getName());
		}
	}

	private static void text(char tag, String value, StringBuilder out) {
		out.append(tag).append(value.length()).append(':').append(value);
	}

	private static void composite(char tag, List<String> elements, StringBuilder out) {
		List<String> sorted = new ArrayList<>(elements);
		Collections.sort(sorted);
		out.append(tag).append(sorted.size()).append(':');
		sorted.forEach(out::append);
	}
}
