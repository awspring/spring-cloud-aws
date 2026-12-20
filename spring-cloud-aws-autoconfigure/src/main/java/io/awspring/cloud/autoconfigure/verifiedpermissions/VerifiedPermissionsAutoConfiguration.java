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
package io.awspring.cloud.autoconfigure.verifiedpermissions;

import io.awspring.cloud.autoconfigure.AwsSyncClientCustomizer;
import io.awspring.cloud.autoconfigure.core.AwsClientBuilderConfigurer;
import io.awspring.cloud.autoconfigure.core.AwsConnectionDetails;
import io.awspring.cloud.autoconfigure.core.CredentialsProviderAutoConfiguration;
import io.awspring.cloud.autoconfigure.core.RegionProviderAutoConfiguration;
import io.awspring.cloud.verifiedpermissions.VerifiedPermissionsOperations;
import io.awspring.cloud.verifiedpermissions.VerifiedPermissionsRequestFactory;
import io.awspring.cloud.verifiedpermissions.VerifiedPermissionsTemplate;
import io.awspring.cloud.verifiedpermissions.mapping.AnnotatedEntityResolver;
import java.time.format.DateTimeFormatter;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import software.amazon.awssdk.services.verifiedpermissions.VerifiedPermissionsClient;

/**
 * Auto-configuration for the Amazon Verified Permissions client and the low-level {@link VerifiedPermissionsOperations}
 * API. This class deliberately has no Spring Security dependencies so trusted non-web and backend callers can use the
 * operations API directly; the Spring Security integration is auto-configured separately.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
@AutoConfiguration(after = { CredentialsProviderAutoConfiguration.class, RegionProviderAutoConfiguration.class })
@EnableConfigurationProperties(VerifiedPermissionsProperties.class)
@ConditionalOnClass({ VerifiedPermissionsClient.class, VerifiedPermissionsTemplate.class })
@ConditionalOnBooleanProperty(prefix = VerifiedPermissionsProperties.PREFIX, name = "enabled", matchIfMissing = true)
public class VerifiedPermissionsAutoConfiguration {

	@Bean
	@ConditionalOnMissingBean
	public VerifiedPermissionsClient verifiedPermissionsClient(VerifiedPermissionsProperties properties,
			AwsClientBuilderConfigurer configurer, ObjectProvider<AwsConnectionDetails> connectionDetails,
			ObjectProvider<VerifiedPermissionsClientCustomizer> clientCustomizers,
			ObjectProvider<AwsSyncClientCustomizer> awsCustomizers) {
		return configurer.configureSyncClient(VerifiedPermissionsClient.builder(), properties,
				connectionDetails.getIfAvailable(), clientCustomizers.orderedStream(), awsCustomizers.orderedStream())
				.build();
	}

	@Bean
	@ConditionalOnMissingBean
	public VerifiedPermissionsRequestFactory verifiedPermissionsRequestFactory(
			VerifiedPermissionsProperties properties) {
		VerifiedPermissionsRequestFactory requestFactory = new VerifiedPermissionsRequestFactory();
		requestFactory.setMaxBatchSize(properties.getMaxBatchSize());
		requestFactory.setDatetimeFormatter(DateTimeFormatter.ofPattern(properties.getDatetimePattern()));
		return requestFactory;
	}

	@Bean
	@ConditionalOnMissingBean(VerifiedPermissionsOperations.class)
	public VerifiedPermissionsTemplate verifiedPermissionsTemplate(VerifiedPermissionsClient client,
			VerifiedPermissionsRequestFactory requestFactory) {
		return new VerifiedPermissionsTemplate(client, requestFactory);
	}

	@Bean
	@ConditionalOnMissingBean
	public AnnotatedEntityResolver annotatedEntityResolver() {
		return new AnnotatedEntityResolver();
	}
}
