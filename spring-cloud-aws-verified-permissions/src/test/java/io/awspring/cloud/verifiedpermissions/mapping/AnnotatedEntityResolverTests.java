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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.awspring.cloud.verifiedpermissions.Entity;
import io.awspring.cloud.verifiedpermissions.EntityRef;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AnnotatedEntityResolverTests {

	private final AnnotatedEntityResolver resolver = new AnnotatedEntityResolver();

	@Test
	void mapsAnnotatedRecord() {
		Entity entity = resolver.resolve(new Photo("42", "alice", true, "a1", List.of("t1", "t2"), "not sent"));

		assertThat(entity).isNotNull();
		assertThat(entity.ref()).isEqualTo(new EntityRef("Photo", "42"));
		assertThat(entity.attributes()).containsEntry("owner", new EntityRef("User", "alice"))
				.containsEntry("private", true).containsEntry("tags", List.of("t1", "t2"))
				.doesNotContainKey("internalNote");
		assertThat(entity.parents()).containsExactly(new EntityRef("Album", "a1"));
	}

	@Test
	void mapsAnnotatedClass() {
		Entity entity = resolver.resolve(new Album(7L, List.of("u1", "u2")));

		assertThat(entity.ref()).isEqualTo(new EntityRef("Album", "7"));
		assertThat(entity.attributes()).containsEntry("members",
				List.of(new EntityRef("User", "u1"), new EntityRef("User", "u2")));
	}

	@Test
	void mapsArraysOfIdsLikeCollections() {
		Entity entity = resolver.resolve(new Document("d1", new String[] { "f1", null, "f2" }, new long[] { 7L },
				new String[] { "alice", "bob" }));

		assertThat(entity.parents()).containsExactly(new EntityRef("Folder", "f1"), new EntityRef("Folder", "f2"),
				new EntityRef("Team", "7"));
		assertThat(entity.attributes()).containsEntry("editors",
				List.of(new EntityRef("User", "alice"), new EntityRef("User", "bob")));
	}

	@Test
	void readsAnnotatedFieldsThroughGettersSoLazyProxiesReturnLoadedValues() {
		Entity entity = resolver.resolve(new LazyFolderProxy(new Folder("f1", "Reports", "team-1")));

		assertThat(entity.ref()).isEqualTo(new EntityRef("Folder", "f1"));
		assertThat(entity.attributes()).containsEntry("name", "Reports");
		assertThat(entity.parents()).containsExactly(new EntityRef("Team", "team-1"));
	}

	@Test
	void ignoresUnannotatedTypes() {
		assertThat(resolver.resolve("plain string")).isNull();
	}

	@Test
	void readsABooleanIsFieldThroughItsIsGetterSoALazyProxyIsNotReadAsFalse() {
		Entity entity = resolver.resolve(new LazyPrivatePhotoProxy());

		assertThat(entity.ref()).isEqualTo(new EntityRef("Photo", "p1"));
		assertThat(entity.attributes()).containsEntry("isPrivate", true);
	}

	@Test
	void readsRecordComponentsThroughTheirAccessor() {
		Entity entity = resolver.resolve(new NormalizedTag("t1", " Cats "));

		assertThat(entity.attributes()).containsEntry("label", "cats");
	}

	// Finding: ids are built with String.valueOf, so a non-scalar value becomes its toString().

	@Test
	void sendsTheIdOfAnEntityRefOrOptionalInsteadOfItsToString() {
		Entity entity = resolver.resolve(
				new LinkedPhoto("p1", EntityRef.of("Album", "a1"), Optional.of("a2"), EntityRef.of("User", "alice")));

		assertThat(entity.parents()).containsExactly(EntityRef.of("Album", "a1"), EntityRef.of("Album", "a2"));
		assertThat(entity.attributes()).containsEntry("owner", EntityRef.of("User", "alice"));
	}

	@Test
	void rejectsANonScalarIdInsteadOfSendingItsToString() {
		AlbumObject album = new AlbumObject("secret");

		assertThatThrownBy(() -> resolver.resolve(new PhotoInAlbumObject("p1", album)))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("album");
		assertThatThrownBy(() -> resolver.resolve(new ObjectIdPhoto(album)))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("id");
		assertThatThrownBy(() -> resolver.resolve(new SharedPhoto("p1", List.of(album))))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("sharedWith");
	}

	@Test
	void keepsAcceptingStringsNumbersUuidsAndEnumsAsIds() {
		UUID id = UUID.fromString("00000000-0000-0000-0000-000000000042");

		Entity entity = resolver.resolve(new ScalarIdPhoto(id, 7L, Visibility.PUBLIC));

		assertThat(entity.ref()).isEqualTo(EntityRef.of("Photo", id));
		assertThat(entity.parents()).containsExactly(EntityRef.of("Team", "7"), EntityRef.of("Visibility", "PUBLIC"));
	}

	@AvpEntity("Photo")
	record LinkedPhoto(@AvpEntityId String id, @AvpParent("Album") EntityRef album,
			@AvpParent("Album") Optional<String> backupAlbum, @AvpAttribute(entityType = "User") EntityRef owner) {
	}

	record AlbumObject(String id) {
	}

	@AvpEntity("Photo")
	record PhotoInAlbumObject(@AvpEntityId String id, @AvpParent("Album") AlbumObject album) {
	}

	@AvpEntity("Photo")
	record ObjectIdPhoto(@AvpEntityId AlbumObject id) {
	}

	@AvpEntity("Photo")
	record SharedPhoto(@AvpEntityId String id, @AvpAttribute(entityType = "Album") List<AlbumObject> sharedWith) {
	}

	enum Visibility {

		PUBLIC

	}

	@AvpEntity("Photo")
	record ScalarIdPhoto(@AvpEntityId UUID id, @AvpParent("Team") long team,
			@AvpParent("Visibility") Visibility visibility) {
	}

	@AvpEntity("Photo")
	static class PrivatePhoto {

		@AvpEntityId
		private final String id;

		@AvpAttribute
		private final boolean isPrivate;

		PrivatePhoto(String id, boolean isPrivate) {
			this.id = id;
			this.isPrivate = isPrivate;
		}

		public String getId() {
			return id;
		}

		public boolean isPrivate() {
			return isPrivate;
		}
	}

	/**
	 * Like an uninitialized JPA proxy: its own fields hold defaults, and only the getters return loaded values.
	 */
	static class LazyPrivatePhotoProxy extends PrivatePhoto {

		LazyPrivatePhotoProxy() {
			super(null, false);
		}

		@Override
		public String getId() {
			return "p1";
		}

		@Override
		public boolean isPrivate() {
			return true;
		}
	}

	@AvpEntity("Tag")
	record NormalizedTag(@AvpEntityId String id, @AvpAttribute String label) {

		@Override
		public String label() {
			return label.trim().toLowerCase(Locale.ROOT);
		}
	}

	@Test
	void rejectsNullId() {
		assertThatThrownBy(() -> resolver.resolve(new Photo(null, "a", false, null, List.of(), "")))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("id");
	}

	@Test
	void rejectsDuplicateEffectiveAttributeNamesOnTheSameClass() {
		assertThatThrownBy(() -> resolver.resolve(new DuplicateAttributes("1", "alice", "bob")))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("duplicate @AvpAttribute name 'owner'")
				.hasMessageContaining("first").hasMessageContaining("owner");
	}

	@Test
	void rejectsDuplicateEffectiveAttributeNamesAcrossInheritance() {
		assertThatThrownBy(() -> resolver.resolve(new HiddenAttribute("1", "base", "child")))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("duplicate @AvpAttribute name 'label'")
				.hasMessageContaining(AttributeBase.class.getName())
				.hasMessageContaining(HiddenAttribute.class.getName());
	}

	@AvpEntity("Photo")
	record Photo(@AvpEntityId String id, @AvpAttribute(entityType = "User") String owner,
			@AvpAttribute("private") boolean isPrivate, @AvpParent("Album") String albumId,
			@AvpAttribute List<String> tags, String internalNote) {
	}

	@AvpEntity("Album")
	static class Album {

		@AvpEntityId
		private final Long id;

		@AvpAttribute(entityType = "User")
		private final List<String> members;

		Album(Long id, List<String> members) {
			this.id = id;
			this.members = members;
		}
	}

	@AvpEntity("Folder")
	static class Folder {

		@AvpEntityId
		private final String id;

		@AvpAttribute
		private final String name;

		@AvpParent("Team")
		private final String teamId;

		Folder(String id, String name, String teamId) {
			this.id = id;
			this.name = name;
			this.teamId = teamId;
		}

		public String getId() {
			return id;
		}

		public String getName() {
			return name;
		}

		public String getTeamId() {
			return teamId;
		}
	}

	/**
	 * Mimics a lazy-loading proxy, such as a JPA entity proxy: its own fields are empty and its getters delegate to the
	 * loaded entity.
	 */
	static class LazyFolderProxy extends Folder {

		private final Folder target;

		LazyFolderProxy(Folder target) {
			super(null, null, null);
			this.target = target;
		}

		@Override
		public String getId() {
			return target.getId();
		}

		@Override
		public String getName() {
			return target.getName();
		}

		@Override
		public String getTeamId() {
			return target.getTeamId();
		}
	}

	@AvpEntity("Duplicate")
	record DuplicateAttributes(@AvpEntityId String id, @AvpAttribute("owner") String first,
			@AvpAttribute String owner) {
	}

	@AvpEntity("Document")
	record Document(@AvpEntityId String id, @AvpParent("Folder") String[] folders, @AvpParent("Team") long[] teams,
			@AvpAttribute(entityType = "User") String[] editors) {
	}

	@AvpEntity("Inherited")
	static class AttributeBase {

		@AvpEntityId
		private final String id;

		@AvpAttribute
		private final String label;

		AttributeBase(String id, String label) {
			this.id = id;
			this.label = label;
		}
	}

	static class HiddenAttribute extends AttributeBase {

		@AvpAttribute
		private final String label;

		HiddenAttribute(String id, String baseLabel, String label) {
			super(id, baseLabel);
			this.label = label;
		}
	}
}
