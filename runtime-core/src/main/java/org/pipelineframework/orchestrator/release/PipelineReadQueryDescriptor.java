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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Compiler-emitted descriptor for a single read query endpoint.
 *
 * @param queryId stable query identifier matching {@link PipelineReadQueriesDescriptor#QUERY_ID_PATTERN}
 * @param path canonical HTTP path equal to {@code /app/queries/<queryId>}
 * @param methods sorted, unique allowed HTTP methods ({@code GET}, {@code POST})
 * @param summary optional concise summary (normalized to empty string when {@code null})
 * @param description optional detailed description (normalized to empty string when {@code null})
 * @param inputSchema deeply immutable JSON Schema describing query inputs
 * @param outputSchema deeply immutable JSON Schema describing query outputs
 */
public record PipelineReadQueryDescriptor(
    String queryId,
    String path,
    List<String> methods,
    String summary,
    String description,
    Map<String, Object> inputSchema,
    Map<String, Object> outputSchema
) {
    public PipelineReadQueryDescriptor {
        if (!PipelineReadQueriesDescriptor.isValidQueryId(queryId)) {
            throw new IllegalArgumentException(
                "Invalid read queryId '" + queryId + "'; must match " + PipelineReadQueriesDescriptor.QUERY_ID_PATTERN);
        }
        String expectedPath = PipelineReadQueriesDescriptor.expectedPath(queryId);
        if (!expectedPath.equals(path)) {
            throw new IllegalArgumentException(
                "Invalid read query path '" + path + "' for queryId '" + queryId + "'; expected '" + expectedPath + "'");
        }
        if (methods == null || methods.isEmpty()) {
            throw new IllegalArgumentException("Read query '" + queryId + "' must declare at least one HTTP method");
        }
        List<String> validatedMethods = new ArrayList<>(methods.size());
        String previousMethod = null;
        for (String method : methods) {
            if (method == null || !PipelineReadQueriesDescriptor.ALLOWED_METHODS.contains(method)) {
                throw new IllegalArgumentException(
                    "Unsupported HTTP method '" + method + "' for read query '" + queryId + "'");
            }
            if (previousMethod != null) {
                int cmp = previousMethod.compareTo(method);
                if (cmp == 0) {
                    throw new IllegalArgumentException(
                        "Duplicate HTTP method '" + method + "' for read query '" + queryId + "'");
                }
                if (cmp > 0) {
                    throw new IllegalArgumentException(
                        "HTTP methods for read query '" + queryId + "' must be sorted ascending: " + methods);
                }
            }
            previousMethod = method;
            validatedMethods.add(method);
        }
        methods = List.copyOf(validatedMethods);
        summary = summary == null ? "" : summary;
        description = description == null ? "" : description;
        if (inputSchema == null || inputSchema.isEmpty()) {
            throw new IllegalArgumentException("Read query '" + queryId + "' inputSchema must be non-empty");
        }
        if (outputSchema == null || outputSchema.isEmpty()) {
            throw new IllegalArgumentException("Read query '" + queryId + "' outputSchema must be non-empty");
        }
        inputSchema = immutableMap(inputSchema, "inputSchema");
        outputSchema = immutableMap(outputSchema, "outputSchema");
    }

    private static Map<String, Object> immutableMap(Map<?, ?> source, String fieldName) {
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw new IllegalArgumentException(fieldName + " keys must be non-null strings");
            }
            copy.put(key, immutableValue(entry.getValue(), fieldName));
        }
        return Collections.unmodifiableMap(copy);
    }

    private static Object immutableValue(Object value, String fieldName) {
        if (value instanceof Map<?, ?> map) {
            return immutableMap(map, fieldName);
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            for (Object item : list) {
                copy.add(immutableValue(item, fieldName));
            }
            return Collections.unmodifiableList(copy);
        }
        return value;
    }
}
