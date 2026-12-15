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
package io.awspring.cloud.sqs.support.filter;

import java.util.Collection;
import org.springframework.messaging.Message;

/**
 * Filters messages before they reach the listener. Messages not returned by {@link #filter(Collection)} are
 * acknowledged and never delivered to the listener.
 * <p>
 * The filter receives the messages of a poll together, so it can check them with a single batch call (e.g. one database
 * query) instead of one call per message. For {@code FIFO} queues, it is called once per message group. It runs on the
 * container's components {@code TaskExecutor}, so a blocking implementation does not block the polling thread.
 * <p>
 * The returned collection should contain instances from the given collection. Other instances are ignored, and the
 * accepted messages keep their original order.
 * <p>
 * If the filter throws an exception, none of the messages are processed or acknowledged; they become visible again in
 * the queue once their visibility timeout expires.
 *
 * @param <T> the message payload type.
 * @author Dongha Kim
 * @since 4.3.0
 */
@FunctionalInterface
public interface MessageFilter<T> {

	/**
	 * Return the messages that should be delivered to the listener.
	 * @param messages the messages received in a poll.
	 * @return the messages to process, never {@code null}. Messages left out are acknowledged without being processed.
	 */
	Collection<Message<T>> filter(Collection<Message<T>> messages);

}
