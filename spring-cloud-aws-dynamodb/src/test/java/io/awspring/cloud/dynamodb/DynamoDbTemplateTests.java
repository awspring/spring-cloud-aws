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
package io.awspring.cloud.dynamodb;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Key;

class DynamoDbTemplateTests {

	@Test
	@SuppressWarnings("unchecked")
	void usesOverriddenTablesForEntityAndClassOperations() {
		DynamoDbTable<String> writes = mock(DynamoDbTable.class);
		DynamoDbTable<String> reads = mock(DynamoDbTable.class);
		DynamoDbTemplate template = new DynamoDbTemplate(mock(DynamoDbEnhancedClient.class)) {
			@Override
			protected <T> DynamoDbTable<T> prepareTable(T entity) {
				return (DynamoDbTable<T>) writes;
			}

			@Override
			protected <T> DynamoDbTable<T> prepareTable(Class<T> clazz) {
				return (DynamoDbTable<T>) reads;
			}
		};
		Key key = Key.builder().partitionValue("order").build();

		template.save("order");
		template.load(key, String.class);

		verify(writes).putItem("order");
		verify(reads).getItem(key);
	}

}
