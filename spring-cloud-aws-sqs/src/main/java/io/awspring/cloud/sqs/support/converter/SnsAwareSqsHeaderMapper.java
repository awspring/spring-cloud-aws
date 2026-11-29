/*
 * Copyright 2013-2022 the original author or authors.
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
package io.awspring.cloud.sqs.support.converter;

import io.awspring.cloud.sqs.support.converter.SnsNotification.MessageAttribute;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.MessageHeaders;
import org.springframework.util.Assert;
import org.springframework.util.NumberUtils;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.sqs.model.Message;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Opt-in {@link SqsHeaderMapper} that maps attributes from SNS notification envelopes. Native SQS message attributes
 * and additional headers take precedence over SNS attributes with the same name. Configure this mapper through
 * {@link AbstractMessagingMessageConverter#setHeaderMapper(HeaderMapper)} for queues receiving SNS notifications
 * without raw message delivery. Requires Jackson 3.
 *
 * @author WooSeong Kim
 * @since 4.3.0
 */
public class SnsAwareSqsHeaderMapper extends SqsHeaderMapper {

	private static final Logger logger = LoggerFactory.getLogger(SnsAwareSqsHeaderMapper.class);

	private static final Map<String, Class<? extends Number>> NUMBER_TYPES = createNumberTypes();

	private final JsonMapper jsonMapper;

	/**
	 * Create a mapper using the application's configured JSON mapper.
	 * @param jsonMapper the mapper used for message conversion; must not be null.
	 */
	public SnsAwareSqsHeaderMapper(JsonMapper jsonMapper) {
		Assert.notNull(jsonMapper, "jsonMapper cannot be null");
		this.jsonMapper = jsonMapper;
	}

	@Override
	public MessageHeaders toHeaders(Message source) {
		MessageHeaders headers = super.toHeaders(source);
		Map<String, Object> attributes = getSnsMessageAttributesAsHeaders(source);
		if (attributes.isEmpty()) {
			return headers;
		}
		Map<String, Object> result = new HashMap<>(headers);
		attributes.forEach(result::putIfAbsent);
		return new MessagingMessageHeaders(result, headers.getId(), headers.getTimestamp());
	}

	private Map<String, Object> getSnsMessageAttributesAsHeaders(Message source) {
		String body = source.body();
		if (body == null || !body.contains("\"MessageAttributes\"")) {
			return Map.of();
		}
		JsonNode jsonNode;
		try {
			jsonNode = jsonMapper.readTree(body);
		}
		catch (JacksonException | IllegalArgumentException e) {
			logger.trace("Could not map SNS message attributes for message " + source.messageId(), e);
			return Map.of();
		}
		if (!isSnsNotification(jsonNode)) {
			return Map.of();
		}
		JsonNode messageAttributes = jsonNode.get("MessageAttributes");
		if (messageAttributes == null || !messageAttributes.isObject()) {
			return Map.of();
		}
		Map<String, Object> headers = new HashMap<>();
		for (Map.Entry<String, JsonNode> entry : messageAttributes.properties()) {
			try {
				MessageAttribute attribute = jsonMapper.convertValue(entry.getValue(), MessageAttribute.class);
				headers.put(entry.getKey(), getValue(attribute));
			}
			catch (JacksonException | IllegalArgumentException e) {
				logger.warn("Skipping invalid SNS message attribute '{}' for message {} ({})", entry.getKey(),
						source.messageId(), e.getClass().getSimpleName());
			}
		}
		return headers;
	}

	private boolean isSnsNotification(JsonNode jsonNode) {
		JsonNode type = jsonNode.get("Type");
		return type != null && type.isString() && "Notification".equals(type.asString()) && jsonNode.has("Message");
	}

	private Object getValue(@Nullable MessageAttribute attribute) {
		Assert.notNull(attribute, "attribute must not be null");
		String dataType = attribute.getType();
		Assert.notNull(dataType, "dataType must not be null");
		String value = attribute.getValue();
		Assert.notNull(value, "attribute value must not be null");
		String baseDataType = dataType.contains(".") ? dataType.substring(0, dataType.indexOf('.')) : dataType;

		return switch (baseDataType) {
		case MessageAttributeDataTypes.NUMBER -> parseNumber(value, dataType);
		case MessageAttributeDataTypes.BINARY -> SdkBytes.fromByteArray(Base64.getDecoder().decode(value));
		default -> value;
		};
	}

	private Number parseNumber(String value, String dataType) {
		if (MessageAttributeDataTypes.NUMBER.equals(dataType)) {
			return NumberUtils.parseNumber(value, Number.class);
		}
		String javaType = dataType.substring(MessageAttributeDataTypes.NUMBER.length() + 1);
		Class<? extends Number> numberType = NUMBER_TYPES.getOrDefault(javaType,
				NUMBER_TYPES.get(javaType.toLowerCase(Locale.ROOT)));
		Assert.isTrue(numberType != null, () -> "Unsupported number type: " + javaType);
		return NumberUtils.parseNumber(value, numberType);
	}

	private static Map<String, Class<? extends Number>> createNumberTypes() {
		Map<String, Class<? extends Number>> numberTypes = new HashMap<>();
		NumberUtils.STANDARD_NUMBER_TYPES
				.forEach(type -> numberTypes.put(type.getName(), type.asSubclass(Number.class)));
		numberTypes.put(Number.class.getName(), Number.class);
		numberTypes.put(byte.class.getName(), Byte.class);
		numberTypes.put(short.class.getName(), Short.class);
		numberTypes.put(int.class.getName(), Integer.class);
		numberTypes.put(long.class.getName(), Long.class);
		numberTypes.put(float.class.getName(), Float.class);
		numberTypes.put(double.class.getName(), Double.class);
		return Map.copyOf(numberTypes);
	}

}
