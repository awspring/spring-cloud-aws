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
package io.awspring.cloud.ses;

import software.amazon.awssdk.services.ses.model.SendRawEmailRequest;

/**
 * Callback interface that customizes a {@link SendRawEmailRequest.Builder} before
 * {@link SimpleEmailServiceJavaMailSender} sends it. All values derived from the
 * {@link jakarta.mail.internet.MimeMessage} and the sender configuration are already set on the builder when
 * customizers run, so a customizer can override them or add other request fields for each message, for example a
 * configuration set or tags. When several customizers are registered, they are applied in order.
 *
 * @author Rho
 * @since 4.3.0
 */
@FunctionalInterface
public interface SesSendRawEmailRequestCustomizer {

	/**
	 * Customize the request builder for the message being sent.
	 * @param requestBuilder the request builder with message and sender configuration applied
	 */
	void customize(SendRawEmailRequest.Builder requestBuilder);

}
