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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Compiler-emitted descriptor listing all declared read queries for an application artifact.
 *
 * @param schemaVersion descriptor schema version (currently {@value #CURRENT_SCHEMA_VERSION})
 * @param descriptorVersion prefixed content hash equal to {@code "sha256:" + descriptorHash}
 * @param descriptorHash lowercase 64-character hexadecimal SHA-256 hash of canonical descriptor payload
 * @param queries immutable list of read query descriptors sorted ascending by {@code queryId}
 */
public record PipelineReadQueriesDescriptor(
    int schemaVersion,
    String descriptorVersion,
    String descriptorHash,
    List<PipelineReadQueryDescriptor> queries
) {
    public static final int CURRENT_SCHEMA_VERSION = 1;
    public static final String RESOURCE_PATH = "META-INF/pipeline/read-queries.json";
    public static final String PATH_PREFIX = "/app/queries/";
    public static final String QUERY_ID_PATTERN = "^[a-z][a-z0-9-]{1,63}$";
    public static final Set<String> ALLOWED_METHODS = Set.of("GET", "POST");

    private static final Pattern COMPILED_QUERY_ID_PATTERN = Pattern.compile(QUERY_ID_PATTERN);
    private static final Pattern COMPILED_SHA256_HEX_PATTERN = Pattern.compile("^[0-9a-f]{64}$");
    private static final String EMPTY_DESCRIPTOR_HASH = sha256Hex("{\"schemaVersion\":1,\"queries\":[]}");

    public PipelineReadQueriesDescriptor {
        if (schemaVersion != CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException(
                "Unsupported read-queries descriptor schemaVersion " + schemaVersion
                    + "; expected " + CURRENT_SCHEMA_VERSION);
        }
        if (descriptorHash == null || !COMPILED_SHA256_HEX_PATTERN.matcher(descriptorHash).matches()) {
            throw new IllegalArgumentException(
                "Invalid descriptorHash '" + descriptorHash + "'; must be 64 lowercase hexadecimal characters");
        }
        String expectedVersion = "sha256:" + descriptorHash;
        if (!expectedVersion.equals(descriptorVersion)) {
            throw new IllegalArgumentException(
                "Invalid descriptorVersion '" + descriptorVersion + "'; expected '" + expectedVersion + "'");
        }
        if (queries == null) {
            throw new IllegalArgumentException("queries must not be null");
        }
        List<PipelineReadQueryDescriptor> validated = new ArrayList<>(queries.size());
        String previousQueryId = null;
        for (PipelineReadQueryDescriptor query : queries) {
            if (query == null) {
                throw new IllegalArgumentException("queries must not contain null entries");
            }
            if (previousQueryId != null) {
                int cmp = previousQueryId.compareTo(query.queryId());
                if (cmp == 0) {
                    throw new IllegalArgumentException("Duplicate queryId '" + query.queryId() + "'");
                }
                if (cmp > 0) {
                    throw new IllegalArgumentException(
                        "queries must be sorted ascending by queryId; found '"
                            + query.queryId() + "' after '" + previousQueryId + "'");
                }
            }
            previousQueryId = query.queryId();
            validated.add(query);
        }
        queries = List.copyOf(validated);
    }

    /**
     * Checks whether the supplied string is a valid read query identifier.
     *
     * @param queryId candidate identifier
     * @return {@code true} when non-null and matching {@link #QUERY_ID_PATTERN}
     */
    public static boolean isValidQueryId(String queryId) {
        return queryId != null && COMPILED_QUERY_ID_PATTERN.matcher(queryId).matches();
    }

    /**
     * Returns the canonical HTTP path for a valid read query identifier.
     *
     * @param queryId valid query identifier
     * @return {@code /app/queries/<queryId>}
     * @throws IllegalArgumentException if {@code queryId} is invalid
     */
    public static String expectedPath(String queryId) {
        if (!isValidQueryId(queryId)) {
            throw new IllegalArgumentException(
                "Invalid read queryId '" + queryId + "'; must match " + QUERY_ID_PATTERN);
        }
        return PATH_PREFIX + queryId;
    }

    /**
     * Returns an empty, hash-verified descriptor containing zero read queries.
     *
     * @return empty read-queries descriptor
     */
    public static PipelineReadQueriesDescriptor empty() {
        return new PipelineReadQueriesDescriptor(
            CURRENT_SCHEMA_VERSION,
            "sha256:" + EMPTY_DESCRIPTOR_HASH,
            EMPTY_DESCRIPTOR_HASH,
            List.of());
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }
}
