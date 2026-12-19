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
package io.awspring.cloud.autoconfigure.scheduler;

import io.awspring.cloud.autoconfigure.AwsClientProperties;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Properties related to Amazon EventBridge Scheduler.
 *
 * @author Dominik Kovács
 * @since 4.3.0
 */
@ConfigurationProperties(prefix = SchedulerProperties.PREFIX)
public class SchedulerProperties extends AwsClientProperties {

	/**
	 * The prefix used for EventBridge Scheduler related properties.
	 */
	public static final String PREFIX = "spring.cloud.aws.scheduler";

	/**
	 * ARN of the IAM role EventBridge Scheduler assumes to invoke a target, used when a schedule sets none.
	 */
	@Nullable
	private String roleArn;

	/**
	 * Schedule group used when a call sets none.
	 */
	private String groupName = "default";

	/**
	 * Records SchedulerTemplate operations as Micrometer observations when an ObservationRegistry bean is present.
	 */
	private boolean observationEnabled = false;

	@Nullable
	public String getRoleArn() {
		return this.roleArn;
	}

	public void setRoleArn(@Nullable String roleArn) {
		this.roleArn = roleArn;
	}

	public String getGroupName() {
		return this.groupName;
	}

	public void setGroupName(String groupName) {
		this.groupName = groupName;
	}

	public boolean isObservationEnabled() {
		return this.observationEnabled;
	}

	public void setObservationEnabled(boolean observationEnabled) {
		this.observationEnabled = observationEnabled;
	}

}
