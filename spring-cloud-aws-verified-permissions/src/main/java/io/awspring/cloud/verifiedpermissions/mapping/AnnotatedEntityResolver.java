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
import java.beans.PropertyDescriptor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.BeanUtils;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.CollectionUtils;
import org.springframework.util.ObjectUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.util.StringUtils;

/**
 * {@link EntityResolver} for classes annotated with {@link AvpEntity}. Field metadata is read once per class and
 * cached.
 * <p>
 * An annotated field is read through its JavaBean getter ({@code getName()} or {@code isName()}) when the class has
 * one, so lazy-loading proxies, such as JPA entity proxies, return their loaded values. Without a getter, for example
 * for a record component, the field itself is read.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
public class AnnotatedEntityResolver implements EntityResolver {

	private final Map<Class<?>, Optional<Metadata>> metadataCache = new ConcurrentHashMap<>();

	@Override
	@Nullable
	public Entity resolve(Object domainObject) {
		Metadata metadata = metadataCache.computeIfAbsent(domainObject.getClass(), AnnotatedEntityResolver::metadata)
				.orElse(null);
		if (metadata == null) {
			return null;
		}
		Object id = metadata.id().read(domainObject);
		if (id == null) {
			throw new IllegalArgumentException("@AvpEntityId field '" + metadata.id().field().getName() + "' of "
					+ domainObject.getClass().getName() + " is null");
		}
		Map<String, @Nullable Object> attributes = new LinkedHashMap<>();
		for (AttributeField attribute : metadata.attributes()) {
			Object value = attribute.property().read(domainObject);
			attributes.put(attribute.name(),
					attribute.entityType() == null ? value : references(attribute.entityType(), value));
		}
		Set<EntityRef> parents = new LinkedHashSet<>();
		for (ParentField parent : metadata.parents()) {
			Object value = parent.property().read(domainObject);
			if (value != null) {
				ids(value).forEach(parentId -> parents.add(EntityRef.of(parent.type(), parentId)));
			}
		}
		return new Entity(EntityRef.of(metadata.type(), id), attributes, parents);
	}

	@Nullable
	private static Object references(String type, @Nullable Object value) {
		if (value == null) {
			return null;
		}
		if (value instanceof Collection<?> || ObjectUtils.isArray(value)) {
			return ids(value).stream().map(id -> EntityRef.of(type, id)).toList();
		}
		return EntityRef.of(type, value);
	}

	/**
	 * Returns the non-null elements of a collection or array of ids, or the value itself when it is a single id.
	 */
	private static List<?> ids(Object value) {
		Collection<?> ids = value instanceof Collection<?> collection ? collection
				: ObjectUtils.isArray(value) ? CollectionUtils.arrayToList(value) : List.of(value);
		return ids.stream().filter(Objects::nonNull).toList();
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
			PropertyDescriptor descriptor = BeanUtils.getPropertyDescriptor(type, field.getName());
			Method getter = descriptor != null ? descriptor.getReadMethod() : null;
			if (getter != null) {
				ReflectionUtils.makeAccessible(getter);
			}
			else {
				ReflectionUtils.makeAccessible(field);
			}
			return new Property(field, getter);
		}

		@Nullable
		Object read(Object target) {
			return getter != null ? ReflectionUtils.invokeMethod(getter, target) : ReflectionUtils.getField(field, target);
		}
	}
}
