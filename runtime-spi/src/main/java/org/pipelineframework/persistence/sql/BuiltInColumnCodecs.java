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

package org.pipelineframework.persistence.sql;

import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.Objects;
import java.util.Optional;

/**
 * Built-in, reflection-free value encoders invoked by compiler-generated {@link SnapshotSqlAdapter}
 * implementations for standard JDK value types.
 */
public final class BuiltInColumnCodecs {

    private BuiltInColumnCodecs() {
    }

    /**
     * Binds a {@link Currency} as its ISO-4217 currency code string.
     *
     * @param sink target parameter sink
     * @param value nullable currency value
     * @param sqlType target logical SQL type
     */
    public static void bindCurrency(SqlParameterSink sink, Currency value, SqlColumnType sqlType) {
        Objects.requireNonNull(sink, "sink must not be null");
        if (value == null) {
            sink.addNull(sqlType);
        } else {
            sink.addValue(value.getCurrencyCode(), sqlType);
        }
    }

    /**
     * Binds a {@link Path} as its string representation.
     *
     * @param sink target parameter sink
     * @param value nullable path value
     * @param sqlType target logical SQL type
     */
    public static void bindPath(SqlParameterSink sink, Path value, SqlColumnType sqlType) {
        Objects.requireNonNull(sink, "sink must not be null");
        if (value == null) {
            sink.addNull(sqlType);
        } else {
            sink.addValue(value.toString(), sqlType);
        }
    }

    /**
     * Binds an {@link Enum} as its constant {@link Enum#name()}.
     *
     * @param sink target parameter sink
     * @param value nullable enum constant
     * @param sqlType target logical SQL type
     */
    public static void bindEnum(SqlParameterSink sink, Enum<?> value, SqlColumnType sqlType) {
        Objects.requireNonNull(sink, "sink must not be null");
        if (value == null) {
            sink.addNull(sqlType);
        } else {
            sink.addValue(value.name(), sqlType);
        }
    }

    /**
     * Binds an {@link Instant} as a UTC {@link OffsetDateTime} compatible with both Vert.x reactive
     * SQL clients and JDBC {@code TIMESTAMP WITH TIME ZONE} bindings.
     *
     * @param sink target parameter sink
     * @param value nullable instant
     * @param sqlType target logical SQL type
     */
    public static void bindInstant(SqlParameterSink sink, Instant value, SqlColumnType sqlType) {
        Objects.requireNonNull(sink, "sink must not be null");
        if (value == null) {
            sink.addNull(sqlType);
        } else {
            sink.addValue(value.atOffset(ZoneOffset.UTC), sqlType);
        }
    }

    /**
     * Binds a value through an explicit application {@link ColumnCodec}.
     *
     * @param sink target parameter sink
     * @param codec non-null column codec
     * @param value nullable domain value
     * @param <T> domain type
     * @param <S> wire type
     */
    public static <T, S> void bindWithCodec(SqlParameterSink sink, ColumnCodec<T, S> codec, T value) {
        Objects.requireNonNull(sink, "sink must not be null");
        Objects.requireNonNull(codec, "codec must not be null");
        SqlColumnType sqlType = codec.sqlType();
        if (value == null) {
            sink.addNull(sqlType);
            return;
        }
        Optional<S> encoded = codec.encode(value);
        if (encoded == null || encoded.isEmpty()) {
            sink.addNull(sqlType);
        } else {
            sink.addValue(encoded.get(), sqlType);
        }
    }
}
