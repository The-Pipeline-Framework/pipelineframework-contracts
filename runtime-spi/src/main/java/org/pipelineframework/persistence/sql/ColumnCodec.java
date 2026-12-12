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

import java.util.Optional;

/**
 * Explicit, reflection-free value codec converting a domain component type into a SQL-bindable wire
 * value (replacing JPA {@code @Convert} in ORM-free TPF persistence).
 *
 * @param <T> domain component type
 * @param <S> SQL-bindable wire type (for example {@code String}, {@code UUID}, {@code BigDecimal}, {@code byte[]})
 */
public interface ColumnCodec<T, S> {

    /**
     * Returns the domain component type encoded by this codec.
     *
     * @return non-null domain type
     */
    Class<T> domainType();

    /**
     * Returns the logical SQL column type emitted for encoded values.
     *
     * @return non-null SQL column type
     */
    SqlColumnType sqlType();

    /**
     * Encodes a non-null domain value into its SQL wire representation.
     *
     * @param value non-null domain value
     * @return encoded wire value, or {@link Optional#empty()} to bind SQL {@code NULL}
     */
    Optional<S> encode(T value);
}
