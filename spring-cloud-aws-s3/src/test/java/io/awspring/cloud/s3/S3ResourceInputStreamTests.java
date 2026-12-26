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
package io.awspring.cloud.s3;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.http.Abortable;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;

/**
 * Unit tests for the stream returned by {@link S3Resource#getInputStream()}.
 *
 * @author Hexay
 */
class S3ResourceInputStreamTests {

	private static final int LIMIT = AbortOnEarlyCloseInputStream.MAX_REMAINDER;

	private static final int LARGE = 1024 * 1024;

	@Test
	void abortsWhenClosedLongBeforeTheEnd() throws IOException {
		HttpBody body = new HttpBody(LARGE);

		try (InputStream inputStream = open(body)) {
			inputStream.readNBytes(2);
		}

		assertThat(body.aborted).isTrue();
	}

	@Test
	void closesWhenRemainderIsAtTheLimit() throws IOException {
		HttpBody body = new HttpBody(LIMIT + 3);

		try (InputStream inputStream = open(body)) {
			inputStream.read();
			inputStream.skip(1);
			inputStream.read(new byte[1]);
		}

		assertClosedWithoutAbort(body);
	}

	@Test
	void abortsWhenRemainderIsJustOverTheLimit() throws IOException {
		HttpBody body = new HttpBody(LIMIT + 3);

		try (InputStream inputStream = open(body)) {
			inputStream.read();
			inputStream.skip(1);
		}

		assertThat(body.aborted).isTrue();
	}

	@Test
	void closesWhenReadToTheEnd() throws IOException {
		HttpBody body = new HttpBody(LARGE);

		try (InputStream inputStream = open(body)) {
			assertThat(inputStream.transferTo(OutputStream.nullOutputStream())).isEqualTo(LARGE);
		}

		assertClosedWithoutAbort(body);
	}

	@Test
	void closesWhenExactLengthIsReadWithoutSeeingTheEnd() throws IOException {
		HttpBody body = new HttpBody(LARGE);

		try (InputStream inputStream = open(body)) {
			inputStream.readNBytes(LARGE);
		}

		assertClosedWithoutAbort(body);
	}

	@Test
	void closesWhenEndIsReachedBeforeTheReportedLength() throws IOException {
		HttpBody body = new HttpBody(10);

		try (InputStream inputStream = open(body, (long) LARGE)) {
			inputStream.readAllBytes();
		}

		assertClosedWithoutAbort(body);
	}

	@Test
	void closesWhenLengthIsUnknown() throws IOException {
		HttpBody body = new HttpBody(LARGE);

		try (InputStream inputStream = open(body, null)) {
			inputStream.read();
		}

		assertClosedWithoutAbort(body);
	}

	@Test
	void closesWhenObjectIsEmpty() throws IOException {
		HttpBody body = new HttpBody(0);

		open(body).close();

		assertClosedWithoutAbort(body);
	}

	@Test
	void doesNotWaitForDataOnClose() throws IOException {
		for (int size : new int[] { LIMIT, LARGE }) {
			HttpBody body = new HttpBody(size);
			InputStream inputStream = open(body);
			inputStream.read();
			body.stalled = true;

			inputStream.close();

			assertThat(body.closed).isTrue();
		}
	}

	@Test
	void closesTheUsualWayWhenAbortFails() throws IOException {
		HttpBody body = new HttpBody(LARGE);
		body.abortFailure = new IllegalStateException("Cannot abort");

		open(body).close();

		assertThat(body.closed).isTrue();
	}

	@Test
	void canBeClosedTwice() throws IOException {
		HttpBody body = new HttpBody(LARGE);
		InputStream inputStream = open(body);

		inputStream.close();
		inputStream.close();

		assertThat(body.aborted).isTrue();
	}

	@Test
	void exposesResponseAndCanBeAborted() throws IOException {
		HttpBody body = new HttpBody(10);

		assertThat(open(body)).isInstanceOfSatisfying(ResponseInputStream.class, response -> {
			assertThat(response.response()).isEqualTo(GetObjectResponse.builder().contentLength(10L).build());
			response.abort();
		});

		assertThat(body.aborted).isTrue();
	}

	private static void assertClosedWithoutAbort(HttpBody body) {
		assertThat(body.aborted).isFalse();
		assertThat(body.closed).isTrue();
	}

	private static InputStream open(HttpBody body) throws IOException {
		return open(body, (long) body.available());
	}

	private static InputStream open(HttpBody body, Long contentLength) throws IOException {
		S3Client s3Client = mock(S3Client.class);
		when(s3Client.getObject(ArgumentMatchers.<Consumer<GetObjectRequest.Builder>> any())).thenReturn(
				new ResponseInputStream<>(GetObjectResponse.builder().contentLength(contentLength).build(), body));
		return new S3Resource("bucket", "key", s3Client, mock(S3OutputStreamProvider.class)).getInputStream();
	}

	private static class HttpBody extends FilterInputStream implements Abortable {

		private boolean stalled;

		private boolean closed;

		private boolean aborted;

		private RuntimeException abortFailure;

		HttpBody(int size) {
			super(new ByteArrayInputStream(new byte[size]));
		}

		@Override
		public int read() throws IOException {
			failIfStalled();
			return super.read();
		}

		@Override
		public int read(byte[] buffer, int offset, int length) throws IOException {
			failIfStalled();
			return super.read(buffer, offset, length);
		}

		@Override
		public void close() {
			closed = true;
		}

		@Override
		public void abort() {
			if (abortFailure != null) {
				throw abortFailure;
			}
			aborted = true;
		}

		private void failIfStalled() {
			if (stalled) {
				throw new AssertionError("A real connection would block here");
			}
		}

	}

}
