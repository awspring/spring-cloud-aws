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
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Deep, unmodifiable copies of context and attribute values, so a request or entity does not change when the caller
 * later changes a nested map, collection or array.
 * <p>
 * Maps are copied into maps and sets into sets, keeping their iteration order; other collections and arrays, including
 * primitive arrays, become lists. Arrays thus compare by content, as Cedar sets do. Other values, such as strings,
 * {@link EntityRef}s or SDK attribute values, are kept as they are.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
final class NestedValues {

	private NestedValues() {
	}

	/**
	 * Copies a context or attribute map and every map, collection and array inside it.
	 * @param values the values to copy
	 * @param path the path used in error messages, for example {@code context}
	 * @return an unmodifiable deep copy
	 * @throws IllegalArgumentException when a map, collection or array contains itself
	 */
	@SuppressWarnings("unchecked")
	static Map<String, @Nullable Object> copy(Map<String, ? extends @Nullable Object> values, String path) {
		return (Map<String, @Nullable Object>) copyValue(values, path, new IdentityHashMap<>());
	}

	@Nullable
	private static Object copyValue(@Nullable Object value, String path, IdentityHashMap<Object, String> active) {
		if (value instanceof Map<?, ?> map) {
			enter(map, path, active);
			try {
				Map<Object, @Nullable Object> copy = new LinkedHashMap<>();
				for (Map.Entry<?, ?> entry : map.entrySet()) {
					copy.put(entry.getKey(), copyValue(entry.getValue(), path + "." + entry.getKey(), active));
				}
				return Collections.unmodifiableMap(copy);
			}
			finally {
				active.remove(map);
			}
		}
		if (value instanceof Collection<?> collection) {
			enter(collection, path, active);
			try {
				List<@Nullable Object> elements = new ArrayList<>(collection.size());
				int index = 0;
				for (Object element : collection) {
					elements.add(copyValue(element, path + "[" + index++ + "]", active));
				}
				return collection instanceof Set ? Collections.unmodifiableSet(new LinkedHashSet<>(elements))
						: Collections.unmodifiableList(elements);
			}
			finally {
				active.remove(collection);
			}
		}
		if (value != null && value.getClass().isArray()) {
			enter(value, path, active);
			try {
				int length = Array.getLength(value);
				List<@Nullable Object> elements = new ArrayList<>(length);
				for (int i = 0; i < length; i++) {
					elements.add(copyValue(Array.get(value, i), path + "[" + i + "]", active));
				}
				return Collections.unmodifiableList(elements);
			}
			finally {
				active.remove(value);
			}
		}
		if (value instanceof Optional<?> optional && optional.isPresent()) {
			return Optional.ofNullable(copyValue(optional.get(), path, active));
		}
		return value;
	}

	private static void enter(Object container, String path, IdentityHashMap<Object, String> active) {
		String previousPath = active.putIfAbsent(container, path);
		if (previousPath != null) {
			throw new IllegalArgumentException("Cyclic Cedar value at " + path + " refers back to " + previousPath);
		}
	}
}
