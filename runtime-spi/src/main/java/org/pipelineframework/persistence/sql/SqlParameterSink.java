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

import java.util.Objects;

/**
 * Zero-reflection ordered parameter receiver used by generated {@link SnapshotSqlAdapter} instances
 * to bind snapshot column values into either reactive SQL client tuples or JDBC prepared statements.
 */
public interface SqlParameterSink {

    /**
     * Appends a non-null SQL parameter value in column declaration order.
     *
     * @param value non-null wire value compatible with {@code sqlType}
     * @param sqlType logical SQL column type
     */
    void addValue(Object value, SqlColumnType sqlType);

    /**
     * Appends a typed SQL {@code NULL} parameter in column declaration order.
     *
     * @param sqlType logical SQL column type
     */
    void addNull(SqlColumnType sqlType);

    /**
     * Convenience helper binding {@code value} when non-null or delegating to {@link #addNull(SqlColumnType)}.
     *
     * @param value nullable wire value
     * @param sqlType logical SQL column type
     */
    default void addNullable(Object value, SqlColumnType sqlType) {
        Objects.requireNonNull(sqlType, "sqlType must not be null");
        if (value == null) {
            addNull(sqlType);
        } else {
            addValue(value, sqlType);
        }
    }
}
