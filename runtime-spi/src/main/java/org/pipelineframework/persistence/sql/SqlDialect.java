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
 * Compact SQL dialect SPI producing deterministic snapshot DML and DDL statements for a
 * {@link SqlTableSpec}.
 *
 * <p>Implementations distinguish positional parameter syntax between reactive SQL clients (such as
 * PostgreSQL {@code $1, $2, ...}) and standard JDBC ({@code ?, ?, ...}).</p>
 */
public interface SqlDialect {

    /**
     * Canonical lower-case dialect identifier (for example {@code "postgresql"}, {@code "mysql"},
     * {@code "h2"}).
     *
     * @return dialect name
     */
    String name();

    /**
     * Renders an SQL {@code INSERT} statement for {@code table}.
     *
     * @param table validated table specification
     * @param positionalParameters {@code true} for {@code $1..$n} placeholders (reactive PostgreSQL),
     *                             {@code false} for standard {@code ?} JDBC placeholders
     * @return SQL {@code INSERT} statement
     */
    String insertSql(SqlTableSpec table, boolean positionalParameters);

    /**
     * Renders a primary-key-targeted duplicate-key ignore {@code INSERT} statement when the dialect
     * supports one safely without suppressing non-primary-key constraint or data errors.
     *
     * <p>Dialects without a safe primary-key-only ignore clause (or where {@code INSERT IGNORE}
     * would downgrade data errors into warnings) MUST return {@link Optional#empty()} so the
     * runtime falls back to plain {@code INSERT} with per-item conflict isolation.</p>
     *
     * @param table validated table specification
     * @param positionalParameters {@code true} for {@code $1..$n} placeholders, {@code false} for {@code ?}
     * @return primary-key-targeted ignore SQL, or {@link Optional#empty()} if unsupported
     */
    Optional<String> insertIgnoreSql(SqlTableSpec table, boolean positionalParameters);

    /**
     * Renders a primary-key-targeted SQL upsert statement for {@code table}.
     *
     * @param table validated table specification
     * @param positionalParameters {@code true} for {@code $1..$n} placeholders, {@code false} for {@code ?}
     * @return SQL upsert statement
     */
    String upsertSql(SqlTableSpec table, boolean positionalParameters);

    /**
     * Reports whether {@link #insertIgnoreSql(SqlTableSpec, boolean)} safely targets the table's
     * primary key exclusively without suppressing secondary unique, check, foreign-key, or data
     * errors.
     *
     * @return {@code true} only when native primary-key-targeted ignore is safe for direct batch execution
     */
    default boolean supportsPrimaryKeyTargetedIgnore() {
        return false;
    }

    /**
     * Reports whether {@link #upsertSql(SqlTableSpec, boolean)} targets the table's primary key
     * exclusively rather than matching arbitrary secondary unique constraints.
     *
     * @return {@code true} only when native primary-key-targeted upsert is safe for direct batch execution
     */
    default boolean supportsPrimaryKeyTargetedUpsert() {
        return false;
    }

    /**
     * Renders an idempotent {@code CREATE TABLE IF NOT EXISTS ...} DDL statement for {@code table}.
     *
     * @param table validated table specification
     * @return SQL DDL statement terminated with {@code ;}
     */
    String createTableDdl(SqlTableSpec table);
}
