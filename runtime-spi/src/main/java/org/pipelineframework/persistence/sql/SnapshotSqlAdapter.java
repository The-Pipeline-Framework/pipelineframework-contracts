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

/**
 * Compile-time-generated, reflection-free SQL snapshot adapter binding a persisted TPF value type
 * to its target {@link SqlTableSpec} and ordered {@link SqlParameterSink}.
 *
 * <p>Runtime SQL persistence providers ({@code ReactiveSqlPersistenceProvider} and
 * {@code JdbcSqlPersistenceProvider}) discover all registered {@code SnapshotSqlAdapter} beans and
 * execute dialect-specific {@code INSERT}, primary-key-targeted duplicate ignore, and
 * {@code UPSERT} statements without an ORM.</p>
 *
 * @param <T> persisted snapshot type
 */
public interface SnapshotSqlAdapter<T> {

    /**
     * Returns the exact snapshot type bound by this adapter.
     *
     * @return non-null snapshot class
     */
    Class<T> type();

    /**
     * Returns the immutable table and column metadata for this snapshot type.
     *
     * @return non-null table specification
     */
    SqlTableSpec tableSpec();

    /**
     * Binds all column values of {@code value} into {@code sink} in {@link SqlTableSpec#columns()}
     * declaration order.
     *
     * @param value non-null snapshot instance
     * @param sink target parameter sink
     */
    void bind(T value, SqlParameterSink sink);

    /**
     * Indicates whether this adapter handles {@code value}.
     *
     * @param value candidate snapshot object
     * @return {@code true} when {@code value} is non-null and an instance of {@link #type()}
     */
    default boolean supports(Object value) {
        return value != null && type().isInstance(value);
    }
}
