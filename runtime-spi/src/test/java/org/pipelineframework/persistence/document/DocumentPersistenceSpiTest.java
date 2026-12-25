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
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;
import org.pipelineframework.repository.PayloadReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DocumentPersistenceSpiTest {

    private enum SampleStatus {
        APPROVED
    }

    private static final class MapDocumentSink implements DocumentSink {
        final Map<String, Object> values = new LinkedHashMap<>();

        @Override
        public void putNull(String name) {
            values.put(name, null);
        }

        @Override
        public void putString(String name, String value) {
            values.put(name, value);
        }

        @Override
        public void putBoolean(String name, Boolean value) {
            values.put(name, value);
        }

        @Override
        public void putInt(String name, Integer value) {
            values.put(name, value);
        }

        @Override
        public void putLong(String name, Long value) {
            values.put(name, value);
        }

        @Override
        public void putDouble(String name, Double value) {
            values.put(name, value);
        }

        @Override
        public void putDecimal(String name, BigDecimal value) {
            values.put(name, value);
        }

        @Override
        public void putInstant(String name, Instant value) {
            values.put(name, value);
        }

        @Override
        public void putLocalDate(String name, LocalDate value) {
            values.put(name, value);
        }

        @Override
        public void putLocalDateTime(String name, LocalDateTime value) {
            values.put(name, value);
        }

        @Override
        public void putOffsetDateTime(String name, OffsetDateTime value) {
            values.put(name, value);
        }

        @Override
        public void putUuid(String name, UUID value) {
            values.put(name, value);
        }

        @Override
        public void putBytes(String name, byte[] value) {
            values.put(name, value);
        }

        @Override
        public void putDocument(String name, Consumer<DocumentSink> writer) {
            MapDocumentSink nested = new MapDocumentSink();
            writer.accept(nested);
            values.put(name, nested.values);
        }

        @Override
        public void putArray(String name, Consumer<DocumentArraySink> writer) {
            ListArraySink nested = new ListArraySink();
            writer.accept(nested);
            values.put(name, nested.values);
        }

        @Override
        public void putValue(String name, Object value) {
            values.put(name, value);
        }
    }

    private static final class ListArraySink implements DocumentArraySink {
        final List<Object> values = new ArrayList<>();

        @Override
        public void addNull() {
            values.add(null);
        }

        @Override
        public void addString(String value) {
            values.add(value);
        }

        @Override
        public void addBoolean(Boolean value) {
            values.add(value);
        }

        @Override
        public void addInt(Integer value) {
            values.add(value);
        }

        @Override
        public void addLong(Long value) {
            values.add(value);
        }

        @Override
        public void addDouble(Double value) {
            values.add(value);
        }

        @Override
        public void addDecimal(BigDecimal value) {
            values.add(value);
        }

        @Override
        public void addInstant(Instant value) {
            values.add(value);
        }

        @Override
        public void addLocalDate(LocalDate value) {
            values.add(value);
        }

        @Override
        public void addLocalDateTime(LocalDateTime value) {
            values.add(value);
        }

        @Override
        public void addOffsetDateTime(OffsetDateTime value) {
            values.add(value);
        }

        @Override
        public void addUuid(UUID value) {
            values.add(value);
        }

        @Override
        public void addBytes(byte[] value) {
            values.add(value);
        }

        @Override
        public void addDocument(Consumer<DocumentSink> writer) {
            MapDocumentSink nested = new MapDocumentSink();
            writer.accept(nested);
            values.add(nested.values);
        }

        @Override
        public void addArray(Consumer<DocumentArraySink> writer) {
            ListArraySink nested = new ListArraySink();
            writer.accept(nested);
            values.add(nested.values);
        }

        @Override
        public void addValue(Object value) {
            values.add(value);
        }
    }

    @Test
    void collectionSpecValidatesNamesIdsAndFields() {
        DocumentCollectionSpec spec = new DocumentCollectionSpec(
            "payment_record",
            List.of("id"),
            List.of(
                new DocumentFieldSpec("id", true, false),
                new DocumentFieldSpec("amount", false, false)));
        assertFalse(spec.compositeId());
        assertEquals("payment_record", spec.collectionName());

        DocumentCollectionSpec composite = new DocumentCollectionSpec(
            "tenant_orders",
            List.of("tenantId", "orderId"),
            List.of(
                new DocumentFieldSpec("tenantId", true, false),
                new DocumentFieldSpec("orderId", true, false)));
        assertTrue(composite.compositeId());

        assertThrows(IllegalArgumentException.class, () -> new DocumentFieldSpec("$where", false, true));
        assertThrows(IllegalArgumentException.class, () -> new DocumentFieldSpec("nested.path", false, true));
        assertThrows(IllegalArgumentException.class, () -> new DocumentCollectionSpec(
            "system.users",
            List.of("id"),
            List.of(new DocumentFieldSpec("id", true, false))));
        assertThrows(IllegalArgumentException.class, () -> new DocumentCollectionSpec(
            "orders",
            List.of("missingId"),
            List.of(new DocumentFieldSpec("id", true, false))));
        assertThrows(IllegalArgumentException.class, () -> new DocumentCollectionSpec(
            "orders",
            List.of("id"),
            List.of(
                new DocumentFieldSpec("id", true, false),
                new DocumentFieldSpec("id", false, false))));
        // id listed in idFields but field.idField() == false
        assertThrows(IllegalArgumentException.class, () -> new DocumentCollectionSpec(
            "orders",
            List.of("id"),
            List.of(new DocumentFieldSpec("id", false, false))));
        // field marked idField() == true but omitted from idFields
        assertThrows(IllegalArgumentException.class, () -> new DocumentCollectionSpec(
            "orders",
            List.of("id"),
            List.of(
                new DocumentFieldSpec("id", true, false),
                new DocumentFieldSpec("tenantId", true, false))));

        assertEquals(Optional.empty(), spec.ttlField());

        DocumentCollectionSpec withTtl = new DocumentCollectionSpec(
            "ephemeral_orders",
            List.of("id"),
            List.of(
                new DocumentFieldSpec("id", true, false),
                new DocumentFieldSpec("expiresAt", false, true)),
            Optional.of("expiresAt"));
        assertEquals(Optional.of("expiresAt"), withTtl.ttlField());

        assertThrows(NullPointerException.class, () -> new DocumentCollectionSpec(
            "orders",
            List.of("id"),
            List.of(new DocumentFieldSpec("id", true, false)),
            null));
        assertThrows(IllegalArgumentException.class, () -> new DocumentCollectionSpec(
            "orders",
            List.of("id"),
            List.of(new DocumentFieldSpec("id", true, false)),
            Optional.of("   ")));
        assertThrows(IllegalArgumentException.class, () -> new DocumentCollectionSpec(
            "orders",
            List.of("id"),
            List.of(new DocumentFieldSpec("id", true, false)),
            Optional.of("missingTtl")));
        assertThrows(IllegalArgumentException.class, () -> new DocumentCollectionSpec(
            "orders",
            List.of("id"),
            List.of(new DocumentFieldSpec("id", true, false)),
            Optional.of("id")));
    }

    @Test
    void documentSinkDefaultPutTtlEpochSecondsWritesWhenPresentAndOmitsWhenNull() {
        MapDocumentSink sink = new MapDocumentSink();
        sink.putTtlEpochSeconds("expiresAt", 1_777_000_000L);
        sink.putTtlEpochSeconds("omittedTtl", null);

        assertEquals(1_777_000_000L, sink.values.get("expiresAt"));
        assertFalse(sink.values.containsKey("omittedTtl"));
        assertThrows(NullPointerException.class, () -> sink.putTtlEpochSeconds(null, 1_777_000_000L));
    }

    @Test
    void builtInDocumentCodecsEncodeStandardAndPayloadReferenceTypes() {
        MapDocumentSink sink = new MapDocumentSink();
        BuiltInDocumentCodecs.putCurrency(sink, "currency", Currency.getInstance("EUR"));
        BuiltInDocumentCodecs.putPath(sink, "file", Path.of("/tmp/payments.csv"));
        BuiltInDocumentCodecs.putEnum(sink, "status", SampleStatus.APPROVED);
        BuiltInDocumentCodecs.putCurrency(sink, "emptyCurrency", null);

        PayloadReference ref = new PayloadReference(
            "s3", "bucket-a", "orders/1.csv", "text/csv", "none", "sha256:abc", 42L, "v1",
            Map.of("env", "prod"), Optional.empty());
        BuiltInDocumentCodecs.putPayloadReference(sink, "payload", ref);

        DocumentCodec<Integer, String> customCodec = new DocumentCodec<>() {
            @Override
            public Class<Integer> domainType() {
                return Integer.class;
            }

            @Override
            public Optional<String> encode(Integer value) {
                return Optional.of("code-" + value);
            }
        };
        BuiltInDocumentCodecs.putWithCodec(sink, "custom", customCodec, 7);
        BuiltInDocumentCodecs.putWithCodec(sink, "customNull", customCodec, null);

        assertEquals("EUR", sink.values.get("currency"));
        assertEquals("/tmp/payments.csv", sink.values.get("file"));
        assertEquals("APPROVED", sink.values.get("status"));
        assertTrue(sink.values.containsKey("emptyCurrency"));
        assertNull(sink.values.get("emptyCurrency"));
        assertEquals("code-7", sink.values.get("custom"));
        assertNull(sink.values.get("customNull"));

        @SuppressWarnings("unchecked")
        Map<String, Object> encodedRef = (Map<String, Object>) sink.values.get("payload");
        assertEquals("s3", encodedRef.get("provider"));
        assertEquals("orders/1.csv", encodedRef.get("key"));
        assertEquals(42L, encodedRef.get("sizeBytes"));
    }
}
