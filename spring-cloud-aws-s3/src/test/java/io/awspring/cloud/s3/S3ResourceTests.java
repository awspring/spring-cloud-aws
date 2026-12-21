/*
 * Copyright 2013-2023 the original author or authors.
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
package io.awspring.cloud.s3;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Utilities;

/**
 * Unit tests for {@link S3Resource}.
 *
 * @author Maciej Walkowiak
 * @author Matej Nedic
 */
class S3ResourceTests {

	@Test
	void createsRelativeResourceWhenObjectIsSet() {
		S3Resource resource = new S3Resource("bucket", "object", mock(S3Client.class),
				mock(S3OutputStreamProvider.class));
		S3Resource result = resource.createRelative("foo");
		assertThat(result.getLocation()).isEqualTo(Location.of("bucket", "object/foo"));
	}

	@Test
	void createsRelativeResourceWhenObjectIsNotSet() {
		S3Resource resource = new S3Resource("bucket", "", mock(S3Client.class), mock(S3OutputStreamProvider.class));
		S3Resource result = resource.createRelative("foo");
		assertThat(result.getLocation()).isEqualTo(Location.of("bucket", "foo"));
	}

	@Test
	void getFileNameDoesNotThrowException() {
		S3Resource resourceOne = new S3Resource("bucket", "objectOne", mock(S3Client.class),
				mock(S3OutputStreamProvider.class));
		S3Resource resourceTwo = new S3Resource("bucket", "objectTwo", mock(S3Client.class),
				mock(S3OutputStreamProvider.class));
		assertThat(resourceOne.getFilename()).isEqualTo("objectOne");
		assertThat(resourceTwo.getFilename()).isEqualTo("objectTwo");
		assertThatNoException().isThrownBy(() -> resourceOne.getFilename().compareTo(resourceTwo.getFilename()));
	}

	@Test
	void getUrlRetainsTrailingSlashForPrefixLocation() throws Exception {
		S3Client s3Client = mock(S3Client.class);
		when(s3Client.utilities()).thenReturn(S3Utilities.builder().region(Region.US_EAST_1).build());

		S3Resource resource = new S3Resource("s3://bucket/path/", s3Client, mock(S3OutputStreamProvider.class));

		assertThat(resource.getLocation().getObject()).isEqualTo("path/");
		assertThat(resource.getURL().getPath()).endsWith("/");
	}

	@Test
	void getS3UrlReturnsS3Location() {
		S3Resource resource = new S3Resource("bucket", "path/to/object.parquet", mock(S3Client.class),
				mock(S3OutputStreamProvider.class));

		assertThat(resource.getS3Url()).isEqualTo("s3://bucket/path/to/object.parquet");
	}

	@Test
	void getS3UrlIncludesVersion() {
		S3Resource resource = new S3Resource("s3://bucket/object^version-1", mock(S3Client.class),
				mock(S3OutputStreamProvider.class));

		assertThat(resource.getS3Url()).isEqualTo("s3://bucket/object^version-1");
	}

	@Test
	void getS3UrlRetainsTrailingSlashForPrefixLocation() {
		S3Resource resource = new S3Resource("s3://bucket/path/", mock(S3Client.class),
				mock(S3OutputStreamProvider.class));

		assertThat(resource.getS3Url()).isEqualTo("s3://bucket/path/");
	}

	@Test
	void getS3UrlForBucketOnly() {
		S3Resource resource = new S3Resource("bucket", "", mock(S3Client.class), mock(S3OutputStreamProvider.class));

		assertThat(resource.getS3Url()).isEqualTo("s3://bucket/");
	}

	@Test
	void getS3UrlDoesNotEncodeKey() {
		S3Resource resource = new S3Resource("bucket", "my folder/file name.txt", mock(S3Client.class),
				mock(S3OutputStreamProvider.class));

		assertThat(resource.getS3Url()).isEqualTo("s3://bucket/my folder/file name.txt");
	}

	@ParameterizedTest
	@ValueSource(strings = { "s3://bucket/object", "s3://bucket/path/to/object", "s3://bucket/object^version-1",
			"s3://bucket/" })
	void getS3UrlCanBeUsedToCreateTheSameResource(String location) {
		S3Resource resource = new S3Resource(location, mock(S3Client.class), mock(S3OutputStreamProvider.class));

		S3Resource recreated = S3Resource.create(resource.getS3Url(), mock(S3Client.class),
				mock(S3OutputStreamProvider.class));

		assertThat(recreated).isNotNull();
		assertThat(recreated.getLocation()).isEqualTo(resource.getLocation());
	}

}
