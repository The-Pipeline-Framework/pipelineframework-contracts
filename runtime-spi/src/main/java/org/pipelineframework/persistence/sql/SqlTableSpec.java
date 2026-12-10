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

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable specification of a target SQL table for one persisted TPF snapshot type.
 *
 * @param tableName validated unquoted SQL table identifier
 * @param columns ordered, non-empty list of column specifications containing at least one primary key
 */
public record SqlTableSpec(String tableName, List<SqlColumnSpec> columns) {

    public SqlTableSpec {
        Objects.requireNonNull(tableName, "tableName must not be null");
        Objects.requireNonNull(columns, "columns must not be null");
        String trimmed = tableName.trim();
        if (!SqlColumnSpec.VALID_IDENTIFIER.matcher(trimmed).matches()) {
            throw new IllegalArgumentException(
                "Invalid SQL table identifier '" + tableName + "': expected [A-Za-z_][A-Za-z0-9_]*");
        }
        if (columns.isEmpty()) {
            throw new IllegalArgumentException("SQL table '" + trimmed + "' must declare at least one column");
        }
        List<SqlColumnSpec> copy = List.copyOf(columns);
        Set<String> seen = new HashSet<>();
        boolean hasPk = false;
        for (SqlColumnSpec column : copy) {
            Objects.requireNonNull(column, "columns must not contain null entries");
            String normalized = column.columnName().toLowerCase(Locale.ROOT);
            if (!seen.add(normalized)) {
                throw new IllegalArgumentException(
                    "Duplicate SQL column '" + column.columnName() + "' in table '" + trimmed + "'");
            }
            if (column.primaryKey()) {
                hasPk = true;
            }
        }
        if (!hasPk) {
            throw new IllegalArgumentException(
                "SQL table '" + trimmed + "' must declare at least one primary-key column");
        }
        tableName = trimmed;
        columns = copy;
    }

    /**
     * Returns all primary-key columns in declaration order.
     *
     * @return immutable non-empty list of primary-key columns
     */
    public List<SqlColumnSpec> primaryKeyColumns() {
        return columns.stream().filter(SqlColumnSpec::primaryKey).toList();
    }

    /**
     * Returns all non-primary-key columns in declaration order.
     *
     * @return immutable list of non-primary-key columns (may be empty for all-key tables)
     */
    public List<SqlColumnSpec> nonKeyColumns() {
        return columns.stream().filter(column -> !column.primaryKey()).toList();
    }
}
