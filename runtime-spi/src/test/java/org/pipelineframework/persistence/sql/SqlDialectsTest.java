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
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqlDialectsTest {

    private static final SqlTableSpec PAYMENT_TABLE = new SqlTableSpec(
        "payment_record",
        List.of(
            SqlColumnSpec.primaryKey("id", SqlColumnType.UUID),
            SqlColumnSpec.column("csv_id", SqlColumnType.VARCHAR, false),
            SqlColumnSpec.column("amount", SqlColumnType.DECIMAL, false),
            SqlColumnSpec.column("currency", SqlColumnType.VARCHAR, true)
        ));

    @Test
    void validatesSqlIdentifiersAndPrimaryKeyRequirements() {
        assertThrows(IllegalArgumentException.class,
            () -> new SqlColumnSpec("bad-name", SqlColumnType.VARCHAR, false, true, 0));
        assertThrows(IllegalArgumentException.class,
            () -> new SqlColumnSpec("col", SqlColumnType.VARCHAR, false, true, -1));
        assertThrows(IllegalArgumentException.class,
            () -> new SqlTableSpec("bad;drop", List.of(SqlColumnSpec.primaryKey("id", SqlColumnType.UUID))));
        assertThrows(IllegalArgumentException.class,
            () -> new SqlTableSpec("no_pk", List.of(SqlColumnSpec.column("name", SqlColumnType.VARCHAR, true))));
        assertThrows(IllegalArgumentException.class,
            () -> new SqlTableSpec("dup_cols", List.of(
                SqlColumnSpec.primaryKey("id", SqlColumnType.UUID),
                SqlColumnSpec.column("ID", SqlColumnType.VARCHAR, true))));

        SqlColumnSpec pk = new SqlColumnSpec("id", SqlColumnType.UUID, true, true, 0);
        assertFalse(pk.nullable(), "Primary-key columns must always be NOT NULL");
    }

    @Test
    void postgresqlDialectGeneratesPositionalAndJdbcStatementsWithPrimaryKeyConflictTargets() {
        assertEquals(
            "INSERT INTO \"payment_record\" (\"id\", \"csv_id\", \"amount\", \"currency\") VALUES ($1, $2, $3, $4)",
            SqlDialects.POSTGRESQL.insertSql(PAYMENT_TABLE, true));

        assertEquals(
            "INSERT INTO \"payment_record\" (\"id\", \"csv_id\", \"amount\", \"currency\") VALUES (?, ?, ?, ?)",
            SqlDialects.POSTGRESQL.insertSql(PAYMENT_TABLE, false));

        assertEquals(
            Optional.of(
                "INSERT INTO \"payment_record\" (\"id\", \"csv_id\", \"amount\", \"currency\") "
                    + "VALUES ($1, $2, $3, $4) ON CONFLICT (\"id\") DO NOTHING"),
            SqlDialects.POSTGRESQL.insertIgnoreSql(PAYMENT_TABLE, true));

        assertEquals(
            "INSERT INTO \"payment_record\" (\"id\", \"csv_id\", \"amount\", \"currency\") "
                + "VALUES ($1, $2, $3, $4) ON CONFLICT (\"id\") DO UPDATE SET "
                + "\"csv_id\" = EXCLUDED.\"csv_id\", \"amount\" = EXCLUDED.\"amount\", \"currency\" = EXCLUDED.\"currency\"",
            SqlDialects.POSTGRESQL.upsertSql(PAYMENT_TABLE, true));

        assertTrue(SqlDialects.POSTGRESQL.supportsPrimaryKeyTargetedIgnore());
        assertTrue(SqlDialects.POSTGRESQL.supportsPrimaryKeyTargetedUpsert());
        String ddl = SqlDialects.POSTGRESQL.createTableDdl(PAYMENT_TABLE);
        assertTrue(ddl.contains("CREATE TABLE IF NOT EXISTS \"payment_record\""));
        assertTrue(ddl.contains("\"id\" UUID NOT NULL"));
        assertTrue(ddl.contains("PRIMARY KEY (\"id\")"));
    }

    @Test
    void postgresqlHandlesAllKeyTableUpsertWithoutEmptySetClause() {
        SqlTableSpec allKey = new SqlTableSpec(
            "seen_event",
            List.of(
                SqlColumnSpec.primaryKey("tenant_id", SqlColumnType.VARCHAR),
                SqlColumnSpec.primaryKey("event_id", SqlColumnType.UUID)));

        assertEquals(
            "INSERT INTO \"seen_event\" (\"tenant_id\", \"event_id\") VALUES ($1, $2) "
                + "ON CONFLICT (\"tenant_id\", \"event_id\") DO NOTHING",
            SqlDialects.POSTGRESQL.upsertSql(allKey, true));
    }

    @Test
    void mysqlDialectDeclinesUntargetedIgnoreAndPrimaryKeyOnlyUpsert() {
        assertFalse(SqlDialects.MYSQL.supportsPrimaryKeyTargetedIgnore());
        assertFalse(SqlDialects.MYSQL.supportsPrimaryKeyTargetedUpsert());
        assertTrue(SqlDialects.MYSQL.insertIgnoreSql(PAYMENT_TABLE, false).isEmpty());
        String upsert = SqlDialects.MYSQL.upsertSql(PAYMENT_TABLE, false);
        assertFalse(upsert.contains("INSERT IGNORE"));
        assertTrue(upsert.contains("ON DUPLICATE KEY UPDATE"));
    }

    @Test
    void h2DialectDeclinesUnsafeNativeIgnoreAndGeneratesPrimaryKeyTargetedMergeUpsert() {
        assertFalse(SqlDialects.H2.supportsPrimaryKeyTargetedIgnore());
        assertTrue(SqlDialects.H2.supportsPrimaryKeyTargetedUpsert());
        assertTrue(SqlDialects.H2.insertIgnoreSql(PAYMENT_TABLE, false).isEmpty());
        assertEquals(
            "MERGE INTO \"payment_record\" (\"id\", \"csv_id\", \"amount\", \"currency\") "
                + "KEY (\"id\") VALUES (?, ?, ?, ?)",
            SqlDialects.H2.upsertSql(PAYMENT_TABLE, false));
        SqlTableSpec binaryTable = new SqlTableSpec(
            "binary_snapshot",
            List.of(
                SqlColumnSpec.primaryKey("id", SqlColumnType.UUID),
                SqlColumnSpec.column("payload", SqlColumnType.BYTEA, false)));
        assertTrue(SqlDialects.H2.createTableDdl(binaryTable).contains("\"payload\" BLOB NOT NULL"));

        SqlTableSpec binaryPkTable = new SqlTableSpec(
            "binary_pk_snapshot",
            List.of(
                SqlColumnSpec.primaryKey("id", SqlColumnType.BYTEA),
                SqlColumnSpec.primaryKey("label", SqlColumnType.TEXT)));
        String h2PkDdl = SqlDialects.H2.createTableDdl(binaryPkTable);
        assertTrue(h2PkDdl.contains("\"id\" VARBINARY(1024) NOT NULL"));
        assertTrue(h2PkDdl.contains("\"label\" VARCHAR NOT NULL"));
        assertThrows(IllegalArgumentException.class, () -> SqlDialects.MYSQL.createTableDdl(binaryPkTable));

        SqlTableSpec sizedMysqlBinaryPk = new SqlTableSpec(
            "sized_binary_pk",
            List.of(
                new SqlColumnSpec("id", SqlColumnType.BYTEA, true, false, 32),
                SqlColumnSpec.primaryKey("label", SqlColumnType.TEXT)));
        String mysqlPkDdl = SqlDialects.MYSQL.createTableDdl(sizedMysqlBinaryPk);
        assertTrue(mysqlPkDdl.contains("`id` VARBINARY(32) NOT NULL"));
        assertTrue(mysqlPkDdl.contains("`label` VARCHAR(255) NOT NULL"));
        assertTrue(SqlDialects.POSTGRESQL.createTableDdl(PAYMENT_TABLE).contains("\"amount\" NUMERIC NOT NULL"));
    }

    @Test
    void dialectLookupRejectsUnknownDialect() {
        assertEquals(SqlDialects.POSTGRESQL, SqlDialects.forName("postgres"));
        assertEquals(SqlDialects.MYSQL, SqlDialects.forName("mariadb"));
        assertEquals(SqlDialects.H2, SqlDialects.forName("H2"));
        assertThrows(IllegalArgumentException.class, () -> SqlDialects.forName("oracle-unknown"));
        assertThrows(IllegalArgumentException.class, () -> SqlDialects.forName(" "));
    }

    @Test
    void builtInColumnCodecsEncodeStandardTypesAndNulls() {
        List<Object> captured = new ArrayList<>();
        SqlParameterSink sink = new SqlParameterSink() {
            @Override
            public void addValue(Object value, SqlColumnType sqlType) {
                captured.add(value);
            }

            @Override
            public void addNull(SqlColumnType sqlType) {
                captured.add("NULL:" + sqlType);
            }
        };

        Instant now = Instant.parse("2026-12-10T12:00:00Z");
        BuiltInColumnCodecs.bindCurrency(sink, Currency.getInstance("EUR"), SqlColumnType.VARCHAR);
        BuiltInColumnCodecs.bindCurrency(sink, null, SqlColumnType.VARCHAR);
        BuiltInColumnCodecs.bindPath(sink, Path.of("/tmp/in.csv"), SqlColumnType.VARCHAR);
        BuiltInColumnCodecs.bindEnum(sink, SqlColumnType.UUID, SqlColumnType.VARCHAR);
        BuiltInColumnCodecs.bindInstant(sink, now, SqlColumnType.TIMESTAMP_TZ);

        assertEquals(
            List.of("EUR", "NULL:VARCHAR", "/tmp/in.csv", "UUID", OffsetDateTime.ofInstant(now, ZoneOffset.UTC)),
            captured);
    }
}
