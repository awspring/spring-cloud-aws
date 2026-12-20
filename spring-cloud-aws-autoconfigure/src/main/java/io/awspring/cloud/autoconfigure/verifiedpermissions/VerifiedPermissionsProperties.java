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

import io.awspring.cloud.autoconfigure.AwsClientProperties;
import io.awspring.cloud.verifiedpermissions.security.TokenMode;
import java.time.format.DateTimeFormatter;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;

/**
 * Properties for the experimental Amazon Verified Permissions integration. APIs, configuration, and behavior may change
 * before the integration is declared stable.
 *
 * @author Matej Nedic
 * @since 4.3.0
 */
@ConfigurationProperties(prefix = VerifiedPermissionsProperties.PREFIX)
public class VerifiedPermissionsProperties extends AwsClientProperties implements Validator {

	public static final String PREFIX = "spring.cloud.aws.verified-permissions";

	/**
	 * Policy store id or alias. Required by the default authorizer unless the application declares its own
	 * VerifiedPermissionsAuthorizer bean.
	 */
	@Nullable
	private String policyStoreId;
	/** Cedar namespace added to unqualified types. */
	@Nullable
	private String namespace;
	/** Default principal mode. */
	private TokenMode tokenMode = TokenMode.ENTITY;
	/** Entity type used for entity principals. */
	private String principalEntityType = "User";
	/** Parent type used for mapped authorities. */
	private String groupEntityType = "Role";
	/** Prefix removed from authorities mapped to groups. */
	private String rolePrefix = "ROLE_";
	/**
	 * Maximum number of items in one BatchIsAuthorized or BatchIsAuthorizedWithToken request. Larger batches are split
	 * into several requests.
	 */
	private int maxBatchSize = 30;
	/**
	 * DateTimeFormatter pattern of Cedar datetime values. Date-time values are converted to UTC before they are
	 * formatted.
	 */
	private String datetimePattern = "uuuu-MM-dd'T'HH:mm:ss.SSS'Z'";
	private final MethodSecurity methodSecurity = new MethodSecurity();

	@Nullable
	public String getPolicyStoreId() {
		return policyStoreId;
	}

	public void setPolicyStoreId(@Nullable String policyStoreId) {
		this.policyStoreId = policyStoreId;
	}

	@Nullable
	public String getNamespace() {
		return namespace;
	}

	public void setNamespace(@Nullable String namespace) {
		this.namespace = namespace;
	}

	public TokenMode getTokenMode() {
		return tokenMode;
	}

	public void setTokenMode(TokenMode tokenMode) {
		this.tokenMode = tokenMode;
	}

	public String getPrincipalEntityType() {
		return principalEntityType;
	}

	public void setPrincipalEntityType(String principalEntityType) {
		this.principalEntityType = principalEntityType;
	}

	public String getGroupEntityType() {
		return groupEntityType;
	}

	public void setGroupEntityType(String groupEntityType) {
		this.groupEntityType = groupEntityType;
	}

	public String getRolePrefix() {
		return rolePrefix;
	}

	public void setRolePrefix(String rolePrefix) {
		this.rolePrefix = rolePrefix;
	}

	public int getMaxBatchSize() {
		return maxBatchSize;
	}

	public void setMaxBatchSize(int maxBatchSize) {
		this.maxBatchSize = maxBatchSize;
	}

	public String getDatetimePattern() {
		return datetimePattern;
	}

	public void setDatetimePattern(String datetimePattern) {
		this.datetimePattern = datetimePattern;
	}

	public MethodSecurity getMethodSecurity() {
		return methodSecurity;
	}

	@Override
	public boolean supports(Class<?> clazz) {
		return VerifiedPermissionsProperties.class.isAssignableFrom(clazz);
	}

	@Override
	public void validate(Object target, Errors errors) {
		VerifiedPermissionsProperties properties = (VerifiedPermissionsProperties) target;
		if (properties.getTokenMode() == null) {
			errors.rejectValue("tokenMode", "required", "Token mode must be provided");
		}
		if (properties.getRolePrefix() == null) {
			errors.rejectValue("rolePrefix", "required", "Role prefix must not be null");
		}
		if (properties.getPolicyStoreId() != null && !StringUtils.hasText(properties.getPolicyStoreId())) {
			errors.rejectValue("policyStoreId", "blank", "Policy store id must not be blank");
		}
		if (properties.getNamespace() != null && !StringUtils.hasText(properties.getNamespace())) {
			errors.rejectValue("namespace", "blank", "Namespace must not be blank; leave it unset for no namespace");
		}
		if (properties.getMaxBatchSize() <= 0) {
			errors.rejectValue("maxBatchSize", "positive", "Max batch size must be greater than zero");
		}
		if (!StringUtils.hasText(properties.getDatetimePattern())) {
			errors.rejectValue("datetimePattern", "blank", "Datetime pattern must not be blank");
		}
		else {
			try {
				DateTimeFormatter.ofPattern(properties.getDatetimePattern());
			}
			catch (IllegalArgumentException ex) {
				errors.rejectValue("datetimePattern", "invalid",
						"Datetime pattern is not a valid DateTimeFormatter pattern: " + ex.getMessage());
			}
		}
	}

	public static class MethodSecurity {
		/** Whether AVP method-security advisors are registered. */
		private boolean enabled = true;
		/** Whether a null post-authorization resource is denied instead of skipped. */
		private boolean denyNullPostResource = true;

		public boolean isEnabled() {
			return enabled;
		}

		public void setEnabled(boolean enabled) {
			this.enabled = enabled;
		}

		public boolean isDenyNullPostResource() {
			return denyNullPostResource;
		}

		public void setDenyNullPostResource(boolean denyNullPostResource) {
			this.denyNullPostResource = denyNullPostResource;
		}
	}
}
