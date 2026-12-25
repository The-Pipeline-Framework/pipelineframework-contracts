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

package org.pipelineframework.orchestrator.release;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PipelineReadQueriesDescriptorTest {

    private static final String VALID_HASH = "a".repeat(64);
    private static final String VALID_VERSION = "sha256:" + VALID_HASH;

    private static Map<String, Object> objectSchema() {
        return Map.of("additionalProperties", false, "properties", Map.of(), "type", "object");
    }

    private static PipelineReadQueryDescriptor sampleQuery(String id, List<String> methods) {
        return new PipelineReadQueryDescriptor(
            id,
            PipelineReadQueriesDescriptor.expectedPath(id),
            methods,
            "Summary for " + id,
            "Description for " + id,
            objectSchema(),
            objectSchema());
    }

    @Test
    void constantsAndValidConstructionHold() {
        assertEquals(1, PipelineReadQueriesDescriptor.CURRENT_SCHEMA_VERSION);
        assertEquals("META-INF/pipeline/read-queries.json", PipelineReadQueriesDescriptor.RESOURCE_PATH);
        assertEquals("/app/queries/", PipelineReadQueriesDescriptor.PATH_PREFIX);
        assertEquals("^[a-z][a-z0-9-]{1,63}$", PipelineReadQueriesDescriptor.QUERY_ID_PATTERN);
        assertEquals(Set.of("GET", "POST"), PipelineReadQueriesDescriptor.ALLOWED_METHODS);

        var q1 = sampleQuery("alpha-query", List.of("GET"));
        var q2 = sampleQuery("beta-query", List.of("GET", "POST"));
        var q3 = sampleQuery("z9", List.of("POST"));

        var descriptor = new PipelineReadQueriesDescriptor(1, VALID_VERSION, VALID_HASH, List.of(q1, q2, q3));
        assertEquals(1, descriptor.schemaVersion());
        assertEquals(VALID_VERSION, descriptor.descriptorVersion());
        assertEquals(VALID_HASH, descriptor.descriptorHash());
        assertEquals(3, descriptor.queries().size());
        assertEquals("/app/queries/alpha-query", q1.path());
    }

    @Test
    void emptyDescriptorIsValidAndDeterministic() {
        var empty = PipelineReadQueriesDescriptor.empty();
        assertEquals(1, empty.schemaVersion());
        assertEquals(List.of(), empty.queries());
        assertEquals("sha256:" + empty.descriptorHash(), empty.descriptorVersion());
        assertTrue(empty.descriptorHash().matches("^[0-9a-f]{64}$"));
        assertEquals(empty, PipelineReadQueriesDescriptor.empty());
    }

    @Test
    void rejectsInvalidSchemaVersionAndHashOrVersionMismatches() {
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReadQueriesDescriptor(0, VALID_VERSION, VALID_HASH, List.of()));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReadQueriesDescriptor(2, VALID_VERSION, VALID_HASH, List.of()));

        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReadQueriesDescriptor(1, VALID_VERSION, null, List.of()));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReadQueriesDescriptor(1, "sha256:abc", "abc", List.of()));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReadQueriesDescriptor(1, "sha256:" + "A".repeat(64), "A".repeat(64), List.of()));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReadQueriesDescriptor(1, null, VALID_HASH, List.of()));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReadQueriesDescriptor(1, "sha256:" + "b".repeat(64), VALID_HASH, List.of()));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReadQueriesDescriptor(1, VALID_HASH, VALID_HASH, List.of()));
    }

    @Test
    void rejectsInvalidQueryIdsAndWrongPaths() {
        List<String> invalidIds = List.of(
            "",
            "a",
            "UpperCase",
            "1abc",
            "foo_bar",
            "foo/bar",
            "../escape",
            "a" + "b".repeat(64), // 65 chars (> 64)
            "has space",
            "-leading-dash");
        for (String invalid : invalidIds) {
            assertFalse(PipelineReadQueriesDescriptor.isValidQueryId(invalid), "Expected invalid: " + invalid);
            assertThrows(IllegalArgumentException.class,
                () -> PipelineReadQueriesDescriptor.expectedPath(invalid));
            assertThrows(IllegalArgumentException.class,
                () -> new PipelineReadQueryDescriptor(
                    invalid, "/app/queries/" + invalid, List.of("GET"), "", "", objectSchema(), objectSchema()));
        }
        assertFalse(PipelineReadQueriesDescriptor.isValidQueryId(null));
        assertTrue(PipelineReadQueriesDescriptor.isValidQueryId("a" + "b".repeat(63))); // exact 64 chars

        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReadQueryDescriptor(
                "list-orders", "/api/queries/list-orders", List.of("GET"), "", "", objectSchema(), objectSchema()));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReadQueryDescriptor(
                "list-orders", "/app/queries/other-query", List.of("GET"), "", "", objectSchema(), objectSchema()));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReadQueryDescriptor(
                "list-orders", null, List.of("GET"), "", "", objectSchema(), objectSchema()));
    }

    @Test
    void rejectsMutatingUnsortedDuplicateOrEmptyMethods() {
        for (String disallowed : List.of("PUT", "PATCH", "DELETE", "HEAD", "OPTIONS", "get", "post", "")) {
            assertThrows(IllegalArgumentException.class,
                () -> sampleQuery("list-orders", List.of(disallowed)));
        }
        assertThrows(IllegalArgumentException.class, () -> sampleQuery("list-orders", List.of()));
        assertThrows(IllegalArgumentException.class, () -> sampleQuery("list-orders", null));
        assertThrows(IllegalArgumentException.class, () -> sampleQuery("list-orders", List.of("POST", "GET")));
        assertThrows(IllegalArgumentException.class, () -> sampleQuery("list-orders", List.of("GET", "GET")));
        assertThrows(IllegalArgumentException.class, () -> sampleQuery("list-orders", List.of("POST", "POST")));
    }

    @Test
    void rejectsNullDuplicateOrUnsortedQueries() {
        var alpha = sampleQuery("alpha-query", List.of("GET"));
        var beta = sampleQuery("beta-query", List.of("POST"));

        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReadQueriesDescriptor(1, VALID_VERSION, VALID_HASH, null));
        var withNull = new ArrayList<PipelineReadQueryDescriptor>();
        withNull.add(null);
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReadQueriesDescriptor(1, VALID_VERSION, VALID_HASH, withNull));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReadQueriesDescriptor(1, VALID_VERSION, VALID_HASH, List.of(beta, alpha)));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReadQueriesDescriptor(1, VALID_VERSION, VALID_HASH, List.of(alpha, alpha)));
    }

    @Test
    void rejectsEmptyOrNullSchemasAndEnforcesDeepImmutability() {
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReadQueryDescriptor(
                "list-orders", "/app/queries/list-orders", List.of("GET"), null, null, null, objectSchema()));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReadQueryDescriptor(
                "list-orders", "/app/queries/list-orders", List.of("GET"), null, null, Map.of(), objectSchema()));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReadQueryDescriptor(
                "list-orders", "/app/queries/list-orders", List.of("GET"), null, null, objectSchema(), null));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReadQueryDescriptor(
                "list-orders", "/app/queries/list-orders", List.of("GET"), null, null, objectSchema(), Map.of()));

        var required = new ArrayList<>(List.of("customerId"));
        var props = new LinkedHashMap<String, Object>();
        props.put("customerId", new LinkedHashMap<>(Map.of("type", "string")));
        var input = new LinkedHashMap<String, Object>();
        input.put("type", "object");
        input.put("properties", props);
        input.put("required", required);
        var methods = new ArrayList<>(List.of("GET"));

        var query = new PipelineReadQueryDescriptor(
            "list-orders", "/app/queries/list-orders", methods, null, null, input, objectSchema());
        var queries = new ArrayList<>(List.of(query));
        var descriptor = new PipelineReadQueriesDescriptor(1, VALID_VERSION, VALID_HASH, queries);

        methods.add("POST");
        required.add("tampered");
        props.clear();
        input.clear();
        queries.clear();

        assertEquals("", query.summary());
        assertEquals("", query.description());
        assertEquals(List.of("GET"), query.methods());
        assertEquals(List.of("customerId"), query.inputSchema().get("required"));
        assertEquals(1, descriptor.queries().size());
        assertThrows(UnsupportedOperationException.class, () -> query.methods().clear());
        assertThrows(UnsupportedOperationException.class, () -> query.inputSchema().clear());
        assertThrows(UnsupportedOperationException.class,
            () -> ((Map<?, ?>) query.inputSchema().get("properties")).clear());
        assertThrows(UnsupportedOperationException.class,
            () -> ((List<?>) query.inputSchema().get("required")).clear());
        assertThrows(UnsupportedOperationException.class, () -> descriptor.queries().clear());
    }
}
