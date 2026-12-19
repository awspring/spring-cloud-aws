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
package io.awspring.cloud.verifiedpermissions.mapping;

import io.awspring.cloud.verifiedpermissions.Entity;
import io.awspring.cloud.verifiedpermissions.EntityRef;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.ClassUtils;
import org.springframework.util.CollectionUtils;
import org.springframework.util.ConcurrentReferenceHashMap;
import org.springframework.util.ObjectUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.util.StringUtils;

/**
 * {@link EntityResolver} for classes annotated with {@link AvpEntity}. Field metadata is read once per class and
 * cached; the cache does not keep classes from being unloaded.
 * <p>
 * An annotated field is read through its accessor when the class has one: a record accessor, {@code getName()}, or for
 * a boolean field {@code isName()} (or {@code isPrivate()} for a field named {@code isPrivate}). Lazy-loading proxies,
 * such as JPA entity proxies, then return their loaded values. Without an accessor, the field itself is read.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
public class AnnotatedEntityResolver implements EntityResolver {

	private final Map<Class<?>, Optional<Metadata>> metadataCache = new ConcurrentReferenceHashMap<>();

	@Override
	@Nullable
	public Entity resolve(Object domainObject) {
		Metadata metadata = metadataCache.computeIfAbsent(domainObject.getClass(), AnnotatedEntityResolver::metadata)
				.orElse(null);
		if (metadata == null) {
			return null;
		}
		Object id = metadata.id().read(domainObject);
		String entityId = id != null ? id(id, metadata.type(), metadata.id(), domainObject) : null;
		if (entityId == null) {
			throw new IllegalArgumentException("@AvpEntityId field '" + metadata.id().field().getName() + "' of "
					+ domainObject.getClass().getName() + " is null");
		}
		Map<String, @Nullable Object> attributes = new LinkedHashMap<>();
		for (AttributeField attribute : metadata.attributes()) {
			Object value = attribute.property().read(domainObject);
			attributes.put(attribute.name(), attribute.entityType() == null ? value
					: references(attribute.entityType(), value, attribute.property(), domainObject));
		}
		Set<EntityRef> parents = new LinkedHashSet<>();
		for (ParentField parent : metadata.parents()) {
			Object value = parent.property().read(domainObject);
			if (value != null) {
				ids(value, parent.type(), parent.property(), domainObject)
						.forEach(parentId -> parents.add(new EntityRef(parent.type(), parentId)));
			}
		}
		return new Entity(new EntityRef(metadata.type(), entityId), attributes, parents);
	}

	@Nullable
	private static Object references(String type, @Nullable Object value, Property property, Object domainObject) {
		if (value == null) {
			return null;
		}
		if (value instanceof Collection<?> || ObjectUtils.isArray(value)) {
			return ids(value, type, property, domainObject).stream().map(id -> new EntityRef(type, id)).toList();
		}
		String id = id(value, type, property, domainObject);
		return id != null ? new EntityRef(type, id) : null;
	}

	/**
	 * Returns the ids of a collection or array of ids, or of a single id, leaving out {@code null} and empty
	 * {@code Optional} elements.
	 */
	private static List<String> ids(Object value, String type, Property property, Object domainObject) {
		Collection<?> ids = value instanceof Collection<?> collection ? collection
				: ObjectUtils.isArray(value) ? CollectionUtils.arrayToList(value) : List.of(value);
		List<String> result = new ArrayList<>(ids.size());
		for (Object element : ids) {
			String id = element != null ? id(element, type, property, domainObject) : null;
			if (id != null) {
				result.add(id);
			}
		}
		return result;
	}

	/**
	 * Converts one id value to an entity id. Only values with an unambiguous text form are accepted: strings,
	 * characters, numbers, UUIDs and enums (by name). An {@link EntityRef} of the expected type gives its id, and an
	 * {@link Optional} its value ({@code null} when empty). Anything else is rejected, because its {@code toString()}
	 * would silently become an id that no policy matches.
	 */
	@Nullable
	private static String id(Object value, String type, Property property, Object domainObject) {
		if (value instanceof Optional<?> optional) {
			return optional.isPresent() ? id(optional.get(), type, property, domainObject) : null;
		}
		if (value instanceof CharSequence || value instanceof Character || value instanceof UUID) {
			return value.toString();
		}
		if (value instanceof BigDecimal decimal) {
			return decimal.toPlainString();
		}
		if (value instanceof Number) {
			return value.toString();
		}
		if (value instanceof Enum<?> enumValue) {
			return enumValue.name();
		}
		if (value instanceof EntityRef ref && ref.type().equals(type)) {
			return ref.id();
		}
		String received = value instanceof EntityRef ref ? "EntityRef of type " + ref.type()
				: value.getClass().getName();
		throw new IllegalArgumentException("Field '" + property.field().getName() + "' of "
				+ domainObject.getClass().getName() + " holds a " + received + ", which cannot be used as a " + type
				+ " id. Use a String, number, UUID, enum or an EntityRef of type " + type + ".");
	}

	private static Optional<Metadata> metadata(Class<?> type) {
		AvpEntity entity = AnnotatedElementUtils.findMergedAnnotation(type, AvpEntity.class);
		if (entity == null) {
			return Optional.empty();
		}
		List<Field> idFields = new ArrayList<>();
		List<AttributeField> attributes = new ArrayList<>();
		Map<String, Field> attributeFields = new LinkedHashMap<>();
		List<ParentField> parents = new ArrayList<>();
		ReflectionUtils.doWithFields(type, field -> {
			if (field.isAnnotationPresent(AvpEntityId.class)) {
				idFields.add(field);
			}
			AvpAttribute attribute = field.getAnnotation(AvpAttribute.class);
			if (attribute != null) {
				String name = StringUtils.hasText(attribute.value()) ? attribute.value() : field.getName();
				Field existing = attributeFields.putIfAbsent(name, field);
				if (existing != null) {
					throw new IllegalStateException(type.getName() + " has duplicate @AvpAttribute name '" + name
							+ "' on " + existing.getDeclaringClass().getName() + "." + existing.getName() + " and "
							+ field.getDeclaringClass().getName() + "." + field.getName());
				}
				attributes.add(new AttributeField(Property.of(type, field), name,
						StringUtils.hasText(attribute.entityType()) ? attribute.entityType() : null));
			}
			AvpParent parent = field.getAnnotation(AvpParent.class);
			if (parent != null) {
				parents.add(new ParentField(Property.of(type, field), parent.value()));
			}
		});
		if (idFields.size() != 1) {
			throw new IllegalStateException(type.getName() + " is annotated with @AvpEntity and needs exactly one"
					+ " @AvpEntityId field, found " + idFields.size());
		}
		return Optional.of(new Metadata(entity.value(), Property.of(type, idFields.get(0)), attributes, parents));
	}

	private record Metadata(String type, Property id, List<AttributeField> attributes, List<ParentField> parents) {
	}

	private record AttributeField(Property property, String name, @Nullable String entityType) {
	}

	private record ParentField(Property property, String type) {
	}

	/**
	 * An annotated field, read through its getter when the class has one.
	 */
	private record Property(Field field, @Nullable Method getter) {

		static Property of(Class<?> type, Field field) {
			Method getter = getter(type, field);
			if (getter != null) {
				ReflectionUtils.makeAccessible(getter);
			}
			else {
				ReflectionUtils.makeAccessible(field);
			}
			return new Property(field, getter);
		}

		/**
		 * Finds the accessor of a field: a record accessor, {@code getName()}, or for a boolean field {@code isName()},
		 * or the field name itself when it already starts with {@code is} ({@code boolean isPrivate} read through
		 * {@code isPrivate()}, the getter Lombok and IDEs generate). The method is looked up on the runtime class, so a
		 * lazy-loading proxy that overrides it returns the loaded value.
		 */
		@Nullable
		private static Method getter(Class<?> type, Field field) {
			String name = field.getName();
			String capitalized = StringUtils.capitalize(name);
			List<String> candidates = new ArrayList<>();
			if (type.isRecord()) {
				candidates.add(name);
			}
			candidates.add("get" + capitalized);
			if (field.getType() == boolean.class || field.getType() == Boolean.class) {
				candidates.add("is" + capitalized);
				if (name.length() > 2 && name.startsWith("is") && Character.isUpperCase(name.charAt(2))) {
					candidates.add(name);
				}
			}
			for (String candidate : candidates) {
				Method method = ReflectionUtils.findMethod(type, candidate);
				if (method != null && !Modifier.isStatic(method.getModifiers())
						&& ClassUtils.isAssignable(field.getType(), method.getReturnType())) {
					return method;
				}
			}
			return null;
		}

		@Nullable
		Object read(Object target) {
			return getter != null ? ReflectionUtils.invokeMethod(getter, target) : ReflectionUtils.getField(field, target);
		}
	}
}
