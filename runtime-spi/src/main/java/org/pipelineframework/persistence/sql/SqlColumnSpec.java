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
import java.util.regex.Pattern;

/**
 * Immutable specification of one persisted SQL snapshot column.
 *
 * @param columnName validated SQL identifier (unquoted)
 * @param sqlType portable logical SQL column type
 * @param primaryKey {@code true} when part of the table primary key
 * @param nullable whether SQL {@code NULL} is allowed (forced {@code false} for primary keys)
 * @param length optional {@code VARCHAR} length hint ({@code 0} uses the dialect default)
 */
public record SqlColumnSpec(
    String columnName,
    SqlColumnType sqlType,
    boolean primaryKey,
    boolean nullable,
    int length
) {
    static final Pattern VALID_IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    public SqlColumnSpec {
        Objects.requireNonNull(columnName, "columnName must not be null");
        Objects.requireNonNull(sqlType, "sqlType must not be null");
        String trimmed = columnName.trim();
        if (!VALID_IDENTIFIER.matcher(trimmed).matches()) {
            throw new IllegalArgumentException(
                "Invalid SQL column identifier '" + columnName + "': expected [A-Za-z_][A-Za-z0-9_]*");
        }
        if (length < 0) {
            throw new IllegalArgumentException("Column length must be >= 0 for '" + trimmed + "'");
        }
        columnName = trimmed;
        nullable = !primaryKey && nullable;
    }

    /**
     * Creates a non-null primary-key column specification with default length.
     *
     * @param columnName SQL column name
     * @param sqlType logical column type
     * @return immutable primary-key column spec
     */
    public static SqlColumnSpec primaryKey(String columnName, SqlColumnType sqlType) {
        return new SqlColumnSpec(columnName, sqlType, true, false, 0);
    }

    /**
     * Creates a standard non-primary-key column specification with default length.
     *
     * @param columnName SQL column name
     * @param sqlType logical column type
     * @param nullable whether SQL NULL is permitted
     * @return immutable column spec
     */
    public static SqlColumnSpec column(String columnName, SqlColumnType sqlType, boolean nullable) {
        return new SqlColumnSpec(columnName, sqlType, false, nullable, 0);
    }
}
