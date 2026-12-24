/*
 * Copyright (c) 2023-2026 Mariano Barcia
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.pipelineframework.persistence.document;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Zero-reflection array element receiver paired with {@link DocumentSink} (ADR-0104).
 */
public interface DocumentArraySink {

    void addNull();

    void addString(String value);

    void addBoolean(Boolean value);

    void addInt(Integer value);

    void addLong(Long value);

    void addDouble(Double value);

    void addDecimal(BigDecimal value);

    void addInstant(Instant value);

    void addLocalDate(LocalDate value);

    void addLocalDateTime(LocalDateTime value);

    void addOffsetDateTime(OffsetDateTime value);

    void addUuid(UUID value);

    void addBytes(byte[] value);

    void addDocument(Consumer<DocumentSink> writer);

    void addArray(Consumer<DocumentArraySink> writer);

    /**
     * Appends a dynamically typed wire scalar produced by a custom {@link DocumentCodec}.
     *
     * <p>Accepts the same wire scalar types defined by {@link DocumentSink#putValue(String, Object)};
     * providers reject unsupported runtime types with {@link IllegalArgumentException}.</p>
     *
     * @param value nullable wire value using a supported scalar type
     * @throws IllegalArgumentException if {@code value} is not a supported wire scalar type
     */
    void addValue(Object value);
}
