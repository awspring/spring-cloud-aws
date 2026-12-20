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

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.InetAddress;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.util.Assert;
import software.amazon.awssdk.services.verifiedpermissions.model.ActionIdentifier;
import software.amazon.awssdk.services.verifiedpermissions.model.AttributeValue;
import software.amazon.awssdk.services.verifiedpermissions.model.BatchIsAuthorizedInputItem;
import software.amazon.awssdk.services.verifiedpermissions.model.BatchIsAuthorizedRequest;
import software.amazon.awssdk.services.verifiedpermissions.model.BatchIsAuthorizedResponse;
import software.amazon.awssdk.services.verifiedpermissions.model.BatchIsAuthorizedWithTokenInputItem;
import software.amazon.awssdk.services.verifiedpermissions.model.BatchIsAuthorizedWithTokenRequest;
import software.amazon.awssdk.services.verifiedpermissions.model.BatchIsAuthorizedWithTokenResponse;
import software.amazon.awssdk.services.verifiedpermissions.model.ContextDefinition;
import software.amazon.awssdk.services.verifiedpermissions.model.Decision;
import software.amazon.awssdk.services.verifiedpermissions.model.DeterminingPolicyItem;
import software.amazon.awssdk.services.verifiedpermissions.model.EntitiesDefinition;
import software.amazon.awssdk.services.verifiedpermissions.model.EntityIdentifier;
import software.amazon.awssdk.services.verifiedpermissions.model.EntityItem;
import software.amazon.awssdk.services.verifiedpermissions.model.EvaluationErrorItem;
import software.amazon.awssdk.services.verifiedpermissions.model.IsAuthorizedRequest;
import software.amazon.awssdk.services.verifiedpermissions.model.IsAuthorizedResponse;
import software.amazon.awssdk.services.verifiedpermissions.model.IsAuthorizedWithTokenRequest;
import software.amazon.awssdk.services.verifiedpermissions.model.IsAuthorizedWithTokenResponse;

/**
 * Customizable translator between this module's request types ({@link AuthorizationRequest},
 * {@link BatchAuthorizationRequest}, {@link ResourceBatchAuthorizationRequest}) and the AWS SDK Verified Permissions
 * requests and responses.
 * <p>
 * Single and batch request assembly is final, so both forms use the same conversion. Batch requests are split into
 * chunks of {@link #setMaxBatchSize(int) maxBatchSize} items, {@value #DEFAULT_MAX_BATCH_SIZE} by default. Applications
 * can override the protected hooks {@link #action}, {@link #identifier} and {@link #customAttributeValue} to customize
 * action identifiers, entity identifiers and Cedar value conversion.
 * <p>
 * Values that Verified Permissions limits, such as the range of a Cedar {@code decimal} or {@code datetime}, are not
 * checked locally: the service rejects a request that exceeds them. The factory is thread-safe once configured.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
public class VerifiedPermissionsRequestFactory {

	/**
	 * Default maximum number of items in one batch request, the Verified Permissions limit at the time of writing.
	 */
	public static final int DEFAULT_MAX_BATCH_SIZE = 30;

	/**
	 * Default pattern of Cedar {@code datetime} values. The proleptic year ({@code uuuu}) keeps years before year 1
	 * instead of using their year of era.
	 */
	public static final String DEFAULT_DATETIME_PATTERN = "uuuu-MM-dd'T'HH:mm:ss.SSS'Z'";

	private static final DateTimeFormatter DEFAULT_DATETIME_FORMATTER = DateTimeFormatter
			.ofPattern(DEFAULT_DATETIME_PATTERN);

	private int maxBatchSize = DEFAULT_MAX_BATCH_SIZE;

	private DateTimeFormatter datetimeFormatter = DEFAULT_DATETIME_FORMATTER;

	/**
	 * Sets the maximum number of items in one {@code BatchIsAuthorized} or {@code BatchIsAuthorizedWithToken} request.
	 * Larger batches are split into several requests. The default is {@value #DEFAULT_MAX_BATCH_SIZE}.
	 * @param maxBatchSize the maximum number of items per request, greater than zero
	 */
	public void setMaxBatchSize(int maxBatchSize) {
		Assert.isTrue(maxBatchSize > 0, "maxBatchSize must be greater than zero");
		this.maxBatchSize = maxBatchSize;
	}

	public int getMaxBatchSize() {
		return maxBatchSize;
	}

	/**
	 * Sets the formatter of Cedar {@code datetime} values. {@code Instant}, {@code OffsetDateTime},
	 * {@code ZonedDateTime} and {@code LocalDateTime} values are converted to an {@code OffsetDateTime} in UTC and
	 * formatted with it. The default uses the pattern {@value #DEFAULT_DATETIME_PATTERN}.
	 * @param datetimeFormatter the formatter
	 */
	public void setDatetimeFormatter(DateTimeFormatter datetimeFormatter) {
		Assert.notNull(datetimeFormatter, "datetimeFormatter must not be null");
		this.datetimeFormatter = datetimeFormatter;
	}

	public DateTimeFormatter getDatetimeFormatter() {
		return datetimeFormatter;
	}

	public final IsAuthorizedRequest isAuthorized(PolicyStoreTarget target, AuthorizationRequest request) {
		if (!(request.principal() instanceof PrincipalSource.EntityPrincipal principal)) {
			throw new IllegalArgumentException("IsAuthorized needs an entity principal, got " + request.principal());
		}
		List<Entity> all = new ArrayList<>();
		all.add(principal.principal());
		all.addAll(principal.relatedEntities());
		all.addAll(request.entities());
		return IsAuthorizedRequest.builder().policyStoreId(target.policyStoreId())
				.principal(identifier(target, principal.principal().ref()))
				.action(action(target, request.action(), request.actionType()))
				.resource(identifier(target, request.resource())).context(context(target, request.context()))
				.entities(entities(target, all)).build();
	}

	public final IsAuthorizedWithTokenRequest isAuthorizedWithToken(PolicyStoreTarget target,
			AuthorizationRequest request) {
		IsAuthorizedWithTokenRequest.Builder builder = IsAuthorizedWithTokenRequest.builder()
				.policyStoreId(target.policyStoreId()).action(action(target, request.action(), request.actionType()))
				.resource(identifier(target, request.resource())).context(context(target, request.context()))
				.entities(entities(target, request.entities()));
		applyToken(request.principal(), builder::identityToken, builder::accessToken, "IsAuthorizedWithToken");
		return builder.build();
	}

	public final List<BatchIsAuthorizedRequest> batchIsAuthorized(PolicyStoreTarget target,
			BatchAuthorizationRequest request) {
		if (!(request.principal() instanceof PrincipalSource.EntityPrincipal principal)) {
			throw new IllegalArgumentException(
					"BatchIsAuthorized needs an entity principal, got " + request.principal());
		}
		EntityIdentifier principalId = identifier(target, principal.principal().ref());
		List<BatchIsAuthorizedRequest> requests = new ArrayList<>();
		for (List<BatchAuthorizationRequest.Item> chunk : chunks(request.items())) {
			List<Entity> all = new ArrayList<>();
			all.add(principal.principal());
			all.addAll(principal.relatedEntities());
			all.addAll(request.sharedEntities());
			chunk.forEach(item -> all.addAll(item.entities()));
			List<BatchIsAuthorizedInputItem> items = chunk.stream()
					.map(item -> BatchIsAuthorizedInputItem.builder().principal(principalId)
							.action(action(target, item.action(), item.actionType()))
							.resource(identifier(target, item.resource())).context(context(target, item.context()))
							.build())
					.toList();
			requests.add(BatchIsAuthorizedRequest.builder().policyStoreId(target.policyStoreId())
					.entities(entities(target, all)).requests(items).build());
		}
		return requests;
	}

	public final List<BatchIsAuthorizedWithTokenRequest> batchIsAuthorizedWithToken(PolicyStoreTarget target,
			BatchAuthorizationRequest request) {
		List<BatchIsAuthorizedWithTokenRequest> requests = new ArrayList<>();
		for (List<BatchAuthorizationRequest.Item> chunk : chunks(request.items())) {
			List<Entity> all = new ArrayList<>(request.sharedEntities());
			chunk.forEach(item -> all.addAll(item.entities()));
			List<BatchIsAuthorizedWithTokenInputItem> items = chunk.stream()
					.map(item -> BatchIsAuthorizedWithTokenInputItem.builder()
							.action(action(target, item.action(), item.actionType()))
							.resource(identifier(target, item.resource())).context(context(target, item.context()))
							.build())
					.toList();
			BatchIsAuthorizedWithTokenRequest.Builder builder = BatchIsAuthorizedWithTokenRequest.builder()
					.policyStoreId(target.policyStoreId()).entities(entities(target, all)).requests(items);
			applyToken(request.principal(), builder::identityToken, builder::accessToken, "BatchIsAuthorizedWithToken");
			requests.add(builder.build());
		}
		return requests;
	}

	/**
	 * Builds {@code BatchIsAuthorized} requests that ask about one resource for several principals. The items are split
	 * into requests of {@link #getMaxBatchSize() maxBatchSize} items. Each request contains the shared entities, then
	 * the principal, related entities and entities of each of its items.
	 * @param target policy store target
	 * @param request the questions about one resource
	 * @return one SDK request per chunk, in item order
	 */
	public final List<BatchIsAuthorizedRequest> batchIsAuthorized(PolicyStoreTarget target,
			ResourceBatchAuthorizationRequest request) {
		EntityIdentifier resourceId = identifier(target, request.resource());
		List<BatchIsAuthorizedRequest> requests = new ArrayList<>();
		for (List<ResourceBatchAuthorizationRequest.Item> chunk : chunks(request.items())) {
			List<Entity> all = new ArrayList<>(request.sharedEntities());
			for (ResourceBatchAuthorizationRequest.Item item : chunk) {
				all.add(item.principal().principal());
				all.addAll(item.principal().relatedEntities());
				all.addAll(item.entities());
			}
			List<BatchIsAuthorizedInputItem> items = chunk.stream()
					.map(item -> BatchIsAuthorizedInputItem.builder()
							.principal(identifier(target, item.principal().principal().ref()))
							.action(action(target, item.action(), item.actionType())).resource(resourceId)
							.context(context(target, item.context())).build())
					.toList();
			requests.add(BatchIsAuthorizedRequest.builder().policyStoreId(target.policyStoreId())
					.entities(entities(target, all)).requests(items).build());
		}
		return requests;
	}

	public AuthorizationOutcome outcome(IsAuthorizedResponse response) {
		return outcome(response.decision(), response.determiningPolicies(), response.errors());
	}

	public AuthorizationOutcome outcome(IsAuthorizedWithTokenResponse response) {
		return outcome(response.decision(), response.determiningPolicies(), response.errors());
	}

	public List<AuthorizationOutcome> outcomes(BatchIsAuthorizedRequest request, BatchIsAuthorizedResponse response) {
		return inRequestOrder(request.requests().size(), response.results(),
				item -> outcome(item.decision(), item.determiningPolicies(), item.errors()));
	}

	public List<AuthorizationOutcome> outcomes(BatchIsAuthorizedWithTokenRequest request,
			BatchIsAuthorizedWithTokenResponse response) {
		return inRequestOrder(request.requests().size(), response.results(),
				item -> outcome(item.decision(), item.determiningPolicies(), item.errors()));
	}

	/**
	 * Creates an action identifier for both single and batch requests.
	 */
	protected ActionIdentifier action(PolicyStoreTarget target, String action, @Nullable String actionType) {
		String type = actionType != null ? actionType
				: target.namespace() == null ? "Action" : target.namespace() + "::Action";
		return ActionIdentifier.builder().actionType(type).actionId(action).build();
	}

	/**
	 * Creates an entity identifier for both single and batch requests.
	 */
	protected EntityIdentifier identifier(PolicyStoreTarget target, EntityRef ref) {
		return EntityIdentifier.builder().entityType(target.qualifyType(ref.type())).entityId(ref.id()).build();
	}

	/**
	 * Passes the token of a token principal to the matching builder method.
	 */
	private static void applyToken(PrincipalSource principal, Consumer<String> identityToken,
			Consumer<String> accessToken, String operation) {
		if (principal instanceof PrincipalSource.IdentityToken token) {
			identityToken.accept(token.token());
		}
		else if (principal instanceof PrincipalSource.AccessToken token) {
			accessToken.accept(token.token());
		}
		else {
			throw new IllegalArgumentException(operation + " needs a token principal");
		}
	}

	private <T> List<List<T>> chunks(List<T> items) {
		List<List<T>> chunks = new ArrayList<>();
		for (int i = 0; i < items.size(); i += maxBatchSize) {
			chunks.add(items.subList(i, Math.min(i + maxBatchSize, items.size())));
		}
		return chunks;
	}

	private static <O> List<AuthorizationOutcome> inRequestOrder(int requestCount, List<O> results,
			Function<O, AuthorizationOutcome> outcome) {
		if (results.size() != requestCount) {
			throw new IllegalStateException(
					"Verified Permissions returned " + results.size() + " results for " + requestCount + " requests");
		}
		return results.stream().map(outcome).toList();
	}

	private static AuthorizationOutcome outcome(@Nullable Decision decision, List<DeterminingPolicyItem> policies,
			List<EvaluationErrorItem> errors) {
		return new AuthorizationOutcome(decision == Decision.ALLOW,
				policies.stream().map(DeterminingPolicyItem::policyId).toList(),
				errors.stream().map(EvaluationErrorItem::errorDescription).toList());
	}

	/**
	 * Converts one entity to the exact wire representation used by single and batch requests. Security checks use this
	 * method so custom identifier and value conversion cannot diverge from request construction.
	 * @param target policy store target
	 * @param entity source entity
	 * @return SDK entity item
	 */
	public final EntityItem entityItem(PolicyStoreTarget target, Entity entity) {
		return EntityItem.builder().identifier(identifier(target, entity.ref()))
				.attributes(attributes(target, entity.attributes(), "entity " + entity.ref()))
				.parents(entity.parents().stream().map(parent -> identifier(target, parent)).toList()).build();
	}

	/**
	 * Converts the entities of one request, in first-occurrence order. Entities are compared by their wire form: an
	 * entity repeated with the same identifier, attributes and parents is sent once, and two different definitions with
	 * the same identifier are rejected. Cedar sets and parents are compared without regard to order.
	 */
	private EntitiesDefinition entities(PolicyStoreTarget target, Collection<Entity> source) {
		Map<EntityIdentifier, EntityItem> unique = new LinkedHashMap<>();
		for (Entity entity : source) {
			EntityItem item = entityItem(target, entity);
			EntityItem existing = unique.putIfAbsent(item.identifier(), item);
			if (existing != null && !comparable(existing).equals(comparable(item))) {
				throw new IllegalArgumentException("Entity " + item.identifier().entityType() + "::\""
						+ item.identifier().entityId()
						+ "\" is defined more than once with different attributes or parents. Define each entity once.");
			}
		}
		return EntitiesDefinition.builder().entityList(new ArrayList<>(unique.values())).build();
	}

	private static Object comparable(EntityItem item) {
		return List.of(comparable(AttributeValue.fromRecord(item.attributes())), Set.copyOf(item.parents()));
	}

	private static Object comparable(AttributeValue value) {
		return switch (value.type()) {
		case SET -> value.set().stream().map(VerifiedPermissionsRequestFactory::comparable).collect(Collectors.toSet());
		case RECORD -> value.record().entrySet().stream()
				.collect(Collectors.toMap(Map.Entry::getKey, entry -> comparable(entry.getValue())));
		default -> value;
		};
	}

	private ContextDefinition context(PolicyStoreTarget target, Map<String, @Nullable Object> source) {
		return ContextDefinition.builder().contextMap(attributes(target, source, "context")).build();
	}

	private Map<String, AttributeValue> attributes(PolicyStoreTarget target, Map<?, ?> values, String path) {
		return attributes(target, values, path, new IdentityHashMap<>());
	}

	private Map<String, AttributeValue> attributes(PolicyStoreTarget target, Map<?, ?> values, String path,
			IdentityHashMap<Object, String> activeContainers) {
		enterContainer(values, path, activeContainers);
		try {
			Map<String, AttributeValue> result = new LinkedHashMap<>();
			for (Map.Entry<?, ?> entry : values.entrySet()) {
				if (!(entry.getKey() instanceof String key)) {
					throw new IllegalArgumentException(path + " keys must be Strings, got " + entry.getKey());
				}
				AttributeValue converted = convert(target, entry.getValue(), path + "." + key, activeContainers);
				if (converted != null) {
					result.put(key, converted);
				}
			}
			return result;
		}
		finally {
			activeContainers.remove(values);
		}
	}

	/**
	 * Converts a Java value to its Cedar representation.
	 * @param target policy store target used to qualify entity identifiers
	 * @param value value to convert
	 * @param path diagnostic path used in conversion errors
	 * @return the Cedar value, or {@code null} when the source value is absent
	 */
	@Nullable
	public final AttributeValue attributeValue(PolicyStoreTarget target, @Nullable Object value, String path) {
		return convert(target, value, path, new IdentityHashMap<>());
	}

	/**
	 * Converts a value of a type this factory does not support, or overrides the built-in conversion of a type. It is
	 * called for every non-null value before the built-in conversion, including the elements of collections, arrays and
	 * maps. The default returns {@code null}.
	 * @param target policy store target used to qualify entity identifiers
	 * @param value value to convert
	 * @param path diagnostic path of the value, for error messages
	 * @return the Cedar value, or {@code null} to use the built-in conversion
	 */
	@Nullable
	protected AttributeValue customAttributeValue(PolicyStoreTarget target, Object value, String path) {
		return null;
	}

	@Nullable
	private AttributeValue convert(PolicyStoreTarget target, @Nullable Object value, String path,
			IdentityHashMap<Object, String> activeContainers) {
		if (value == null) {
			return null;
		}
		AttributeValue custom = customAttributeValue(target, value, path);
		if (custom != null) {
			return custom;
		}
		if (value instanceof Optional<?> optional) {
			return convert(target, optional.orElse(null), path, activeContainers);
		}
		if (value instanceof AttributeValue attributeValue) {
			return attributeValue;
		}
		if (value instanceof CharSequence || value instanceof Character) {
			return AttributeValue.fromString(value.toString());
		}
		if (value instanceof Enum<?> enumValue) {
			return AttributeValue.fromString(enumValue.name());
		}
		if (value instanceof Boolean bool) {
			return AttributeValue.fromBooleanValue(bool);
		}
		if (value instanceof Long || value instanceof Integer || value instanceof Short || value instanceof Byte) {
			return AttributeValue.fromLongValue(((Number) value).longValue());
		}
		if (value instanceof BigInteger integer) {
			if (integer.bitLength() > 63) {
				throw new IllegalArgumentException("Cedar long at " + path + " is outside the supported range");
			}
			return AttributeValue.fromLongValue(integer.longValue());
		}
		if (value instanceof BigDecimal || value instanceof Double || value instanceof Float) {
			return AttributeValue.fromDecimal(decimal(value, path));
		}
		if (value instanceof EntityRef ref) {
			return AttributeValue.fromEntityIdentifier(identifier(target, ref));
		}
		if (value instanceof Entity) {
			// Only a reference could be sent here: the attributes and parents would be lost without an error.
			throw new IllegalArgumentException("Cannot send an Entity as the value at " + path
					+ ". Use its EntityRef and add the Entity to the entities of the request.");
		}
		if (value instanceof ExtensionValue extension) {
			return switch (extension.kind()) {
			case IPADDR -> AttributeValue.fromIpaddr(extension.value());
			case DECIMAL -> AttributeValue.fromDecimal(extension.value());
			case DATETIME -> AttributeValue.fromDatetime(extension.value());
			case DURATION -> AttributeValue.fromDuration(extension.value());
			};
		}
		if (value instanceof InetAddress address) {
			// A scope id (fe80::1%en0) names a local network interface and is not part of a Cedar ipaddr.
			String host = address.getHostAddress();
			int scope = host.indexOf('%');
			return AttributeValue.fromIpaddr(scope >= 0 ? host.substring(0, scope) : host);
		}
		if (value instanceof Instant instant) {
			try {
				return AttributeValue.fromDatetime(datetimeFormatter.format(instant.atOffset(ZoneOffset.UTC)));
			}
			catch (DateTimeException ex) {
				// The message names the path and type but not the value, which can be sensitive and end up in logs.
				throw new IllegalArgumentException(
						"Cannot format the " + value.getClass().getName() + " at " + path + " as a Cedar datetime", ex);
			}
		}
		if (value instanceof OffsetDateTime dateTime) {
			return convert(target, dateTime.toInstant(), path, activeContainers);
		}
		if (value instanceof ZonedDateTime dateTime) {
			return convert(target, dateTime.toInstant(), path, activeContainers);
		}
		if (value instanceof LocalDateTime dateTime) {
			// A LocalDateTime has no offset; it is read as UTC, as documented.
			return convert(target, dateTime.toInstant(ZoneOffset.UTC), path, activeContainers);
		}
		if (value instanceof LocalDate date) {
			return AttributeValue.fromDatetime(date.toString());
		}
		if (value instanceof Duration duration) {
			try {
				// Cedar durations are sent in milliseconds; finer precision is dropped, as for datetimes.
				return AttributeValue.fromDuration(duration.toMillis() + "ms");
			}
			catch (ArithmeticException ex) {
				throw new IllegalArgumentException("Cedar duration at " + path + " is outside the supported range", ex);
			}
		}
		if (value instanceof Map<?, ?> map) {
			return AttributeValue.fromRecord(attributes(target, map, path, activeContainers));
		}
		if (value instanceof Collection<?> collection) {
			enterContainer(collection, path, activeContainers);
			try {
				List<AttributeValue> elements = new ArrayList<>();
				int index = 0;
				for (Object element : collection) {
					AttributeValue converted = convert(target, element, path + "[" + index + "]", activeContainers);
					if (converted != null) {
						elements.add(converted);
					}
					index++;
				}
				return AttributeValue.fromSet(elements);
			}
			finally {
				activeContainers.remove(collection);
			}
		}
		if (value.getClass().isArray()) {
			enterContainer(value, path, activeContainers);
			try {
				List<AttributeValue> elements = new ArrayList<>();
				for (int i = 0; i < Array.getLength(value); i++) {
					AttributeValue converted = convert(target, Array.get(value, i), path + "[" + i + "]",
							activeContainers);
					if (converted != null) {
						elements.add(converted);
					}
				}
				return AttributeValue.fromSet(elements);
			}
			finally {
				activeContainers.remove(value);
			}
		}
		throw new IllegalArgumentException("Cannot convert " + value.getClass().getName() + " at " + path
				+ " to a Cedar value. Use a supported type, an EntityRef or an ExtensionValue.");
	}

	private static void enterContainer(Object container, String path,
			IdentityHashMap<Object, String> activeContainers) {
		String previousPath = activeContainers.get(container);
		if (previousPath != null) {
			throw new IllegalArgumentException("Cyclic Cedar value at " + path + " refers back to " + previousPath);
		}
		activeContainers.put(container, path);
	}

	/**
	 * Formats a number for Cedar's decimal extension. Values are never rounded: insignificant trailing zeros are
	 * removed, and values with more than four significant fractional digits fail. The range is checked by Verified
	 * Permissions.
	 */
	private static String decimal(Object value, String path) {
		BigDecimal number;
		try {
			number = value instanceof BigDecimal decimal ? decimal
					: value instanceof Float floatValue ? new BigDecimal(Float.toString(floatValue))
							: BigDecimal.valueOf((Double) value);
		}
		catch (NumberFormatException ex) {
			throw new IllegalArgumentException("Cannot convert the non-finite " + value.getClass().getName() + " at "
					+ path + " to a Cedar decimal", ex);
		}
		BigDecimal normalized = number.stripTrailingZeros();
		if (normalized.scale() > 4) {
			throw new IllegalArgumentException("Cannot convert the " + value.getClass().getName() + " at " + path
					+ " to a Cedar decimal without rounding; Cedar supports at most four fractional digits");
		}
		String decimal = normalized.toPlainString();
		return normalized.scale() <= 0 ? decimal + ".0" : decimal;
	}
}
