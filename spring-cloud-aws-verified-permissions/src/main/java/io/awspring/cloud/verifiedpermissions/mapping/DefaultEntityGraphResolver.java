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
import io.awspring.cloud.verifiedpermissions.PolicyStoreTarget;
import io.awspring.cloud.verifiedpermissions.VerifiedPermissionsRequestFactory;
import io.awspring.cloud.verifiedpermissions.security.AuthorizationCall;
import java.lang.reflect.Array;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.util.Assert;

/**
 * Batch-first {@link EntityGraphResolver} that follows related entities up to a maximum depth. The depth of a call
 * ({@code AuthorizationCall#maxDepth()}, set from an annotation or an {@code AuthorizationQuery}) takes precedence over
 * the default depth given to the constructor.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
public class DefaultEntityGraphResolver implements EntityGraphResolver {

	private final List<EntityLoader> loaders;

	private final int maxDepth;

	private final VerifiedPermissionsRequestFactory requestFactory;

	public DefaultEntityGraphResolver(List<EntityLoader> loaders, int maxDepth) {
		this(loaders, maxDepth, new VerifiedPermissionsRequestFactory());
	}

	/**
	 * Creates a resolver that detects conflicting entity definitions with the given request factory, so attribute
	 * values are compared the same way they are sent.
	 * @param loaders the entity loaders, in order
	 * @param maxDepth the default traversal depth
	 * @param requestFactory the request factory that converts attribute values
	 */
	public DefaultEntityGraphResolver(List<EntityLoader> loaders, int maxDepth,
			VerifiedPermissionsRequestFactory requestFactory) {
		Assert.notNull(requestFactory, "requestFactory must not be null");
		this.loaders = List.copyOf(loaders);
		Assert.isTrue(maxDepth >= 0, "maxDepth must not be negative");
		this.maxDepth = maxDepth;
		this.requestFactory = requestFactory;
	}

	@Override
	public EntityGraph resolve(Collection<Entity> roots, EntityLoadContext context) {
		PolicyStoreTarget target = context.target();
		int depthLimit = context.call().maxDepth() == AuthorizationCall.DEFAULT_MAX_DEPTH ? this.maxDepth
				: context.call().maxDepth();
		Map<EntityRef, Entity> entities = new LinkedHashMap<>();
		roots.forEach(entity -> merge(entities, target, entity));
		Set<EntityRef> visited = new LinkedHashSet<>(entities.keySet());
		Set<EntityRef> unresolved = new LinkedHashSet<>();
		Map<EntityRef, EntityRef> frontier = references(entities.values(), target);
		for (int depth = 0; depth < depthLimit && !frontier.isEmpty(); depth++) {
			frontier.keySet().removeIf(visited::contains);
			if (frontier.isEmpty()) {
				break;
			}
			visited.addAll(frontier.keySet());
			Map<EntityRef, Entity> loaded = load(new LinkedHashSet<>(frontier.values()), context, unresolved);
			loaded.values().forEach(entity -> merge(entities, target, entity));
			frontier = references(loaded.values(), target);
		}
		Map<EntityRef, EntityRef> remaining = references(entities.values(), target);
		remaining.keySet().removeAll(entities.keySet());
		unresolved.addAll(remaining.values());
		Map<EntityRef, Entity> result = new LinkedHashMap<>();
		entities.values().forEach(entity -> result.put(entity.ref(), entity));
		return new EntityGraph(result, unresolved);
	}

	private Map<EntityRef, Entity> load(Set<EntityRef> refs, EntityLoadContext context, Set<EntityRef> unresolved) {
		Map<EntityLoader, Set<EntityRef>> groups = new LinkedHashMap<>();
		for (EntityRef ref : refs) {
			LoaderSelection selection = loaderFor(context.target(), ref);
			if (selection == null) {
				unresolved.add(ref);
			}
			else {
				groups.computeIfAbsent(selection.loader(), ignored -> new LinkedHashSet<>()).add(selection.ref());
			}
		}
		Map<EntityRef, Entity> loaded = new LinkedHashMap<>();
		groups.forEach((loader, supported) -> {
			Map<EntityRef, Entity> result = loader.loadAll(Set.copyOf(supported), context);
			result.forEach((ref, entity) -> {
				if (!ref.equals(entity.ref()) || !supported.contains(ref)) {
					throw new IllegalStateException("EntityLoader returned unexpected entity " + ref);
				}
				loaded.merge(context.target().qualify(ref), entity,
						(first, second) -> requestFactory.mergeEntities(context.target(), first, second));
			});
			for (EntityRef ref : supported) {
				if (!result.containsKey(ref)) {
					unresolved.add(ref);
				}
			}
		});
		return loaded;
	}

	@Nullable
	private LoaderSelection loaderFor(PolicyStoreTarget target, EntityRef ref) {
		EntityRef unqualified = target.unqualify(ref);
		for (EntityLoader loader : loaders) {
			if (loader.supports(unqualified)) {
				return new LoaderSelection(loader, unqualified);
			}
		}
		return null;
	}

	private static Map<EntityRef, EntityRef> references(Collection<Entity> entities, PolicyStoreTarget target) {
		Map<EntityRef, EntityRef> result = new LinkedHashMap<>();
		IdentityHashMap<Object, String> active = new IdentityHashMap<>();
		for (Entity entity : entities) {
			entity.parents().forEach(ref -> addReference(result, target, ref));
			entity.attributes().forEach(
					(name, value) -> collect(value, result, target, "entity " + entity.ref() + "." + name, active));
		}
		return result;
	}

	private static void collect(@Nullable Object value, Map<EntityRef, EntityRef> refs, PolicyStoreTarget target,
			String path, IdentityHashMap<Object, String> active) {
		if (value instanceof EntityRef ref) {
			addReference(refs, target, ref);
		}
		else if (value instanceof Entity entity) {
			addReference(refs, target, entity.ref());
		}
		else if (value instanceof Optional<?> optional) {
			optional.ifPresent(element -> collect(element, refs, target, path, active));
		}
		else if (value instanceof Map<?, ?> map) {
			enter(map, path, active);
			try {
				map.forEach((key, element) -> collect(element, refs, target, path + "." + key, active));
			}
			finally {
				active.remove(map);
			}
		}
		else if (value instanceof Collection<?> collection) {
			enter(collection, path, active);
			try {
				int index = 0;
				for (Object element : collection) {
					collect(element, refs, target, path + "[" + index++ + "]", active);
				}
			}
			finally {
				active.remove(collection);
			}
		}
		else if (value != null && value.getClass().isArray()) {
			enter(value, path, active);
			try {
				for (int i = 0; i < Array.getLength(value); i++) {
					collect(Array.get(value, i), refs, target, path + "[" + i + "]", active);
				}
			}
			finally {
				active.remove(value);
			}
		}
	}

	private static void addReference(Map<EntityRef, EntityRef> refs, PolicyStoreTarget target, EntityRef ref) {
		refs.putIfAbsent(target.qualify(ref), ref);
	}

	private static void enter(Object container, String path, IdentityHashMap<Object, String> active) {
		String firstPath = active.get(container);
		if (firstPath != null) {
			throw new IllegalArgumentException(
					"Cyclic Cedar value at " + path + " (already visiting " + firstPath + ")");
		}
		active.put(container, path);
	}

	private void merge(Map<EntityRef, Entity> entities, PolicyStoreTarget target, Entity entity) {
		entities.merge(target.qualify(entity.ref()), entity,
				(first, second) -> requestFactory.mergeEntities(target, first, second));
	}

	private record LoaderSelection(EntityLoader loader, EntityRef ref) {
	}
}
