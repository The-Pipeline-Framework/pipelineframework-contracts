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
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Zero-reflection, store-neutral document receiver populated by compiler-generated
 * {@link SnapshotDocumentAdapter} beans (ADR-0104).
 *
 * <p>Implementations translate typed scalar, nested document, and array entries directly into the
 * target document store's native representation (for example BSON {@code org.bson.Document} in
 * {@code persistence-mongodb-plugin}) without coupling {@code pipelineframework-runtime-spi} to
 * any driver library.</p>
 */
public interface DocumentSink {

    /**
     * Writes an explicit {@code null} value for {@code name}.
     *
     * @param name non-null field name
     */
    void putNull(String name);

    /**
     * Writes a string field (or {@code null} when {@code value} is {@code null}).
     *
     * @param name non-null field name
     * @param value nullable string value
     */
    void putString(String name, String value);

    /**
     * Writes a boolean field (or {@code null} when {@code value} is {@code null}).
     *
     * @param name non-null field name
     * @param value nullable boolean value
     */
    void putBoolean(String name, Boolean value);

    /**
     * Writes a 32-bit integer field (or {@code null} when {@code value} is {@code null}).
     *
     * @param name non-null field name
     * @param value nullable integer value
     */
    void putInt(String name, Integer value);

    /**
     * Writes a 64-bit integer field (or {@code null} when {@code value} is {@code null}).
     *
     * @param name non-null field name
     * @param value nullable long value
     */
    void putLong(String name, Long value);

    /**
     * Writes a 64-bit floating-point field (or {@code null} when {@code value} is {@code null}).
     *
     * @param name non-null field name
     * @param value nullable double value
     */
    void putDouble(String name, Double value);

    /**
     * Writes an exact decimal field (or {@code null} when {@code value} is {@code null}).
     *
     * @param name non-null field name
     * @param value nullable decimal value
     */
    void putDecimal(String name, BigDecimal value);

    /**
     * Writes an instant timestamp field (or {@code null} when {@code value} is {@code null}).
     *
     * @param name non-null field name
     * @param value nullable instant
     */
    void putInstant(String name, Instant value);

    /**
     * Writes a calendar date field (or {@code null} when {@code value} is {@code null}).
     *
     * @param name non-null field name
     * @param value nullable local date
     */
    void putLocalDate(String name, LocalDate value);

    /**
     * Writes a local date-time field (or {@code null} when {@code value} is {@code null}).
     *
     * @param name non-null field name
     * @param value nullable local date-time
     */
    void putLocalDateTime(String name, LocalDateTime value);

    /**
     * Writes an offset date-time field (or {@code null} when {@code value} is {@code null}).
     *
     * @param name non-null field name
     * @param value nullable offset date-time
     */
    void putOffsetDateTime(String name, OffsetDateTime value);

    /**
     * Writes a UUID field (or {@code null} when {@code value} is {@code null}).
     *
     * @param name non-null field name
     * @param value nullable UUID
     */
    void putUuid(String name, UUID value);

    /**
     * Writes a binary byte-array field (or {@code null} when {@code value} is {@code null}).
     *
     * @param name non-null field name
     * @param value nullable byte array
     */
    void putBytes(String name, byte[] value);

    /**
     * Writes an embedded child document under {@code name}.
     *
     * @param name non-null field name
     * @param writer callback populating the child document sink
     */
    void putDocument(String name, Consumer<DocumentSink> writer);

    /**
     * Writes an embedded array under {@code name}.
     *
     * @param name non-null field name
     * @param writer callback populating the array sink
     */
    void putArray(String name, Consumer<DocumentArraySink> writer);

    /**
     * Writes a dynamically typed wire scalar produced by a custom {@link DocumentCodec}.
     *
     * <p>Every provider accepts {@code null}, {@link String}, {@link Boolean}, {@link Integer},
     * {@link Long}, {@link Double}, {@link BigDecimal}, {@link Instant}, {@link LocalDate},
     * {@link LocalDateTime}, {@link OffsetDateTime}, {@link UUID}, and {@code byte[]}. Providers
     * reject unsupported runtime types with {@link IllegalArgumentException}.</p>
     *
     * @param name non-null field name
     * @param value nullable wire value using one of the supported scalar types listed above
     * @throws IllegalArgumentException if {@code value} is not a supported wire scalar type
     */
    void putValue(String name, Object value);

    /**
     * Writes a TTL expiration timestamp in Unix epoch seconds for {@code name} (ADR-0105).
     *
     * <p>When {@code epochSeconds} is {@code null}, the attribute is omitted so stores with native
     * TTL (such as Amazon DynamoDB) treat the item as non-expiring. Providers that configure a
     * store-level TTL attribute name may also materialize {@code epochSeconds} under that attribute.</p>
     *
     * @param name non-null declared snapshot field name
     * @param epochSeconds nullable Unix epoch seconds (omitted when {@code null})
     */
    default void putTtlEpochSeconds(String name, Long epochSeconds) {
        Objects.requireNonNull(name, "name must not be null");
        if (epochSeconds != null) {
            putLong(name, epochSeconds);
        }
    }
}
