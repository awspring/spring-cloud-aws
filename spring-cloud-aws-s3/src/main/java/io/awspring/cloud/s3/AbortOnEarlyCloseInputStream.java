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

import java.io.FilterInputStream;
import java.io.IOException;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.http.Abortable;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;

/**
 * Aborts the S3 response when it is closed long before its end. With the Apache HTTP clients, closing the SDK stream
 * downloads everything that was not read, so that the connection can be reused. That is only worth it for a short
 * remainder. When the length of the response is not known, the SDK stream is closed as usual.
 *
 * @author Hexay
 * @since 4.3.0
 */
class AbortOnEarlyCloseInputStream extends FilterInputStream implements Abortable {

	static final int MAX_REMAINDER = 64 * 1024;

	private final ResponseInputStream<GetObjectResponse> response;

	private long remaining;

	AbortOnEarlyCloseInputStream(ResponseInputStream<GetObjectResponse> response) {
		super(response);
		this.response = response;
		Long contentLength = response.response().contentLength();
		this.remaining = contentLength != null ? contentLength : 0;
	}

	@Override
	public int read() throws IOException {
		int value = response.read();
		remaining = value == -1 ? 0 : remaining - 1;
		return value;
	}

	@Override
	public int read(byte[] buffer, int offset, int length) throws IOException {
		int count = response.read(buffer, offset, length);
		remaining = count == -1 ? 0 : remaining - count;
		return count;
	}

	@Override
	public long skip(long count) throws IOException {
		long skipped = response.skip(count);
		remaining -= skipped;
		return skipped;
	}

	@Override
	public void close() throws IOException {
		if (remaining > MAX_REMAINDER) {
			try {
				abort();
				return;
			}
			catch (RuntimeException e) {
				// A failed abort can leave the connection open, so close it the usual way
			}
		}
		response.close();
	}

	@Override
	public void abort() {
		remaining = 0;
		response.abort();
	}

}
