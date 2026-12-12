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

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Built-in portable {@link SqlDialect} implementations (PostgreSQL, MySQL, and H2).
 */
public final class SqlDialects {

    public static final SqlDialect POSTGRESQL = new PostgreSqlDialect();
    public static final SqlDialect MYSQL = new MySqlDialect();
    public static final SqlDialect H2 = new H2Dialect();

    private SqlDialects() {
    }

    /**
     * Resolves a built-in {@link SqlDialect} by name (case-insensitive).
     *
     * @param name dialect name ({@code postgresql}/{@code postgres}, {@code mysql}, {@code h2})
     * @return matching built-in dialect
     * @throws IllegalArgumentException if {@code name} is null, blank, or unrecognised
     */
    public static SqlDialect forName(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException(
                "SQL dialect name must not be blank. Supported values: postgresql, mysql, h2.");
        }
        String normalized = name.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "postgresql", "postgres", "pg" -> POSTGRESQL;
            case "mysql", "mariadb" -> MYSQL;
            case "h2" -> H2;
            default -> throw new IllegalArgumentException(
                "Unknown persistence SQL dialect '" + name + "'. Supported values: postgresql, mysql, h2.");
        };
    }

    private static String placeholders(int count, boolean positional) {
        return IntStream.rangeClosed(1, count)
            .mapToObj(i -> positional ? "$" + i : "?")
            .collect(Collectors.joining(", "));
    }

    private static String columnList(List<SqlColumnSpec> columns, char quote) {
        return columns.stream()
            .map(col -> quote + col.columnName() + quote)
            .collect(Collectors.joining(", "));
    }

    private static String baseInsert(SqlTableSpec table, boolean positional, char quote) {
        Objects.requireNonNull(table, "table must not be null");
        return "INSERT INTO " + quote + table.tableName() + quote
            + " (" + columnList(table.columns(), quote) + ")"
            + " VALUES (" + placeholders(table.columns().size(), positional) + ")";
    }

    private static final class PostgreSqlDialect implements SqlDialect {

        @Override
        public String name() {
            return "postgresql";
        }

        @Override
        public boolean supportsPrimaryKeyTargetedIgnore() {
            return true;
        }

        @Override
        public boolean supportsPrimaryKeyTargetedUpsert() {
            return true;
        }

        @Override
        public String insertSql(SqlTableSpec table, boolean positionalParameters) {
            return baseInsert(table, positionalParameters, '"');
        }

        @Override
        public Optional<String> insertIgnoreSql(SqlTableSpec table, boolean positionalParameters) {
            String pkTarget = columnList(table.primaryKeyColumns(), '"');
            return Optional.of(
                baseInsert(table, positionalParameters, '"') + " ON CONFLICT (" + pkTarget + ") DO NOTHING");
        }

        @Override
        public String upsertSql(SqlTableSpec table, boolean positionalParameters) {
            String pkTarget = columnList(table.primaryKeyColumns(), '"');
            List<SqlColumnSpec> nonKeys = table.nonKeyColumns();
            if (nonKeys.isEmpty()) {
                return baseInsert(table, positionalParameters, '"') + " ON CONFLICT (" + pkTarget + ") DO NOTHING";
            }
            String updates = nonKeys.stream()
                .map(col -> "\"" + col.columnName() + "\" = EXCLUDED.\"" + col.columnName() + "\"")
                .collect(Collectors.joining(", "));
            return baseInsert(table, positionalParameters, '"')
                + " ON CONFLICT (" + pkTarget + ") DO UPDATE SET " + updates;
        }

        @Override
        public String createTableDdl(SqlTableSpec table) {
            Objects.requireNonNull(table, "table must not be null");
            String columnDefs = table.columns().stream()
                .map(col -> "    \"" + col.columnName() + "\" " + sqlTypeDdl(col)
                    + (col.nullable() ? "" : " NOT NULL"))
                .collect(Collectors.joining(",\n"));
            String pkCols = columnList(table.primaryKeyColumns(), '"');
            return "CREATE TABLE IF NOT EXISTS \"" + table.tableName() + "\" (\n"
                + columnDefs + ",\n"
                + "    PRIMARY KEY (" + pkCols + ")\n"
                + ");";
        }

        private static String sqlTypeDdl(SqlColumnSpec col) {
            return switch (col.sqlType()) {
                case UUID -> "UUID";
                case VARCHAR -> col.length() > 0 ? "VARCHAR(" + col.length() + ")" : "TEXT";
                case TEXT -> "TEXT";
                case BOOLEAN -> "BOOLEAN";
                case SMALLINT -> "SMALLINT";
                case INTEGER -> "INTEGER";
                case BIGINT -> "BIGINT";
                case DOUBLE -> "DOUBLE PRECISION";
                case DECIMAL -> "NUMERIC";
                case TIMESTAMP_TZ -> "TIMESTAMPTZ";
                case TIMESTAMP -> "TIMESTAMP";
                case DATE -> "DATE";
                case BYTEA -> "BYTEA";
                case JSONB -> "JSONB";
            };
        }
    }

    private static final class MySqlDialect implements SqlDialect {

        @Override
        public String name() {
            return "mysql";
        }

        @Override
        public String insertSql(SqlTableSpec table, boolean positionalParameters) {
            return baseInsert(table, false, '`');
        }

        @Override
        public Optional<String> insertIgnoreSql(SqlTableSpec table, boolean positionalParameters) {
            // Neither MySQL INSERT IGNORE (downgrades data errors to warnings) nor ON DUPLICATE KEY UPDATE
            // (matches secondary UNIQUE indexes as well as PRIMARY KEY) provides safe primary-key-only ignore.
            return Optional.empty();
        }

        @Override
        public String upsertSql(SqlTableSpec table, boolean positionalParameters) {
            List<SqlColumnSpec> nonKeys = table.nonKeyColumns();
            if (nonKeys.isEmpty()) {
                String firstPk = table.primaryKeyColumns().getFirst().columnName();
                return baseInsert(table, false, '`')
                    + " ON DUPLICATE KEY UPDATE `" + firstPk + "` = `" + firstPk + "`";
            }
            String updates = nonKeys.stream()
                .map(col -> "`" + col.columnName() + "` = VALUES(`" + col.columnName() + "`)")
                .collect(Collectors.joining(", "));
            return baseInsert(table, false, '`') + " ON DUPLICATE KEY UPDATE " + updates;
        }

        @Override
        public String createTableDdl(SqlTableSpec table) {
            Objects.requireNonNull(table, "table must not be null");
            String columnDefs = table.columns().stream()
                .map(col -> "    `" + col.columnName() + "` " + sqlTypeDdl(col)
                    + (col.nullable() ? "" : " NOT NULL"))
                .collect(Collectors.joining(",\n"));
            String pkCols = columnList(table.primaryKeyColumns(), '`');
            return "CREATE TABLE IF NOT EXISTS `" + table.tableName() + "` (\n"
                + columnDefs + ",\n"
                + "    PRIMARY KEY (" + pkCols + ")\n"
                + ");";
        }

        private static String sqlTypeDdl(SqlColumnSpec col) {
            return switch (col.sqlType()) {
                case UUID -> "CHAR(36)";
                case VARCHAR -> col.length() > 0
                    ? "VARCHAR(" + col.length() + ")"
                    : (col.primaryKey() ? "VARCHAR(255)" : "TEXT");
                case TEXT -> col.primaryKey()
                    ? (col.length() > 0 ? "VARCHAR(" + col.length() + ")" : "VARCHAR(255)")
                    : "TEXT";
                case BOOLEAN -> "BOOLEAN";
                case SMALLINT -> "SMALLINT";
                case INTEGER -> "INT";
                case BIGINT -> "BIGINT";
                case DOUBLE -> "DOUBLE";
                case DECIMAL -> "DECIMAL(38, 6)";
                case TIMESTAMP_TZ, TIMESTAMP -> "TIMESTAMP(6)";
                case DATE -> "DATE";
                case BYTEA -> {
                    if (col.primaryKey()) {
                        if (col.length() > 0) {
                            yield "VARBINARY(" + col.length() + ")";
                        }
                        throw new IllegalArgumentException(
                            "MySQL primary-key BYTEA column '" + col.columnName()
                                + "' requires an explicit length (for example @SnapshotColumn(length = 32)).");
                    }
                    yield "LONGBLOB";
                }
                case JSONB -> "JSON";
            };
        }
    }

    private static final class H2Dialect implements SqlDialect {

        @Override
        public String name() {
            return "h2";
        }

        @Override
        public boolean supportsPrimaryKeyTargetedUpsert() {
            return true;
        }

        @Override
        public String insertSql(SqlTableSpec table, boolean positionalParameters) {
            return baseInsert(table, false, '"');
        }

        @Override
        public Optional<String> insertIgnoreSql(SqlTableSpec table, boolean positionalParameters) {
            // H2 has no standard PK-targeted ignore clause across compatibility modes; fall back cleanly.
            return Optional.empty();
        }

        @Override
        public String upsertSql(SqlTableSpec table, boolean positionalParameters) {
            Objects.requireNonNull(table, "table must not be null");
            String pkCols = columnList(table.primaryKeyColumns(), '"');
            return "MERGE INTO \"" + table.tableName() + "\""
                + " (" + columnList(table.columns(), '"') + ")"
                + " KEY (" + pkCols + ")"
                + " VALUES (" + placeholders(table.columns().size(), false) + ")";
        }

        @Override
        public String createTableDdl(SqlTableSpec table) {
            Objects.requireNonNull(table, "table must not be null");
            String columnDefs = table.columns().stream()
                .map(col -> "    \"" + col.columnName() + "\" " + sqlTypeDdl(col)
                    + (col.nullable() ? "" : " NOT NULL"))
                .collect(Collectors.joining(",\n"));
            String pkCols = columnList(table.primaryKeyColumns(), '"');
            return "CREATE TABLE IF NOT EXISTS \"" + table.tableName() + "\" (\n"
                + columnDefs + ",\n"
                + "    PRIMARY KEY (" + pkCols + ")\n"
                + ");";
        }

        private static String sqlTypeDdl(SqlColumnSpec col) {
            return switch (col.sqlType()) {
                case UUID -> "UUID";
                case VARCHAR -> col.length() > 0 ? "VARCHAR(" + col.length() + ")" : "TEXT";
                case TEXT -> col.primaryKey()
                    ? (col.length() > 0 ? "VARCHAR(" + col.length() + ")" : "VARCHAR")
                    : "CLOB";
                case BOOLEAN -> "BOOLEAN";
                case SMALLINT -> "SMALLINT";
                case INTEGER -> "INTEGER";
                case BIGINT -> "BIGINT";
                case DOUBLE -> "DOUBLE PRECISION";
                case DECIMAL -> "DECIMAL(38, 6)";
                case TIMESTAMP_TZ -> "TIMESTAMP WITH TIME ZONE";
                case TIMESTAMP -> "TIMESTAMP";
                case DATE -> "DATE";
                case BYTEA -> col.primaryKey()
                    ? "VARBINARY(" + (col.length() > 0 ? col.length() : 1024) + ")"
                    : "BLOB";
                case JSONB -> "JSON";
            };
        }
    }
}
