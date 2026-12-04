/*
 * Copyright (c) 2026 Mariano Barcia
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

package org.pipelineframework.config.source;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Deterministic manifest of all source files and included assets contributing to a compiled
 * pipeline definition.
 *
 * @param rootResource relative path or identifier of the root source file
 * @param entries deterministically sorted source and asset entries
 * @param combinedDigest SHA-256 hex digest over all entries in canonical order
 */
public record SourceManifest(
    String rootResource,
    List<Entry> entries,
    String combinedDigest
) {
    /**
     * Classification of an entry contributing to a compiled pipeline.
     */
    public enum EntryKind {
        ROOT,
        IMPORT,
        INCLUDE
    }

    /**
     * Single file or asset recorded in a {@link SourceManifest}.
     *
     * @param relativePath normalised slash-separated path relative to the root base directory
     * @param kind entry classification
     * @param sha256 lowercase hex SHA-256 digest of the UTF-8 content
     */
    public record Entry(String relativePath, EntryKind kind, String sha256) {
        public Entry {
            Objects.requireNonNull(relativePath, "relativePath must not be null");
            Objects.requireNonNull(kind, "kind must not be null");
            Objects.requireNonNull(sha256, "sha256 must not be null");
            if (relativePath.isBlank()) {
                throw new IllegalArgumentException("relativePath must not be blank");
            }
            if (sha256.isBlank()) {
                throw new IllegalArgumentException("sha256 must not be blank");
            }
        }
    }

    public SourceManifest {
        Objects.requireNonNull(rootResource, "rootResource must not be null");
        Objects.requireNonNull(entries, "entries must not be null");
        Objects.requireNonNull(combinedDigest, "combinedDigest must not be null");
        entries = canonicalizeEntries(entries);
        String expected = computeCombinedDigest(entries);
        if (!expected.equals(combinedDigest)) {
            throw new IllegalArgumentException(
                "SourceManifest combinedDigest '" + combinedDigest + "' does not match canonical entries digest '" + expected + "'");
        }
    }

    /**
     * Builds a manifest with a deterministically computed combined SHA-256 digest.
     *
     * @param rootResource root source identifier
     * @param entries contributing source and asset entries
     * @return immutable manifest
     */
    public static SourceManifest of(String rootResource, List<Entry> entries) {
        Objects.requireNonNull(rootResource, "rootResource must not be null");
        Objects.requireNonNull(entries, "entries must not be null");
        List<Entry> canonical = canonicalizeEntries(entries);
        return new SourceManifest(rootResource, canonical, computeCombinedDigest(canonical));
    }

    private record EntryKey(String relativePath, EntryKind kind) {
    }

    private static List<Entry> canonicalizeEntries(List<Entry> entries) {
        Map<EntryKey, Entry> byIdentity = new LinkedHashMap<>();
        for (Entry entry : entries) {
            Objects.requireNonNull(entry, "manifest entry must not be null");
            EntryKey key = new EntryKey(entry.relativePath(), entry.kind());
            Entry existing = byIdentity.putIfAbsent(key, entry);
            if (existing != null && !existing.sha256().equals(entry.sha256())) {
                throw new IllegalArgumentException(
                    "Conflicting SHA-256 digests for " + entry.kind() + " '" + entry.relativePath() + "'");
            }
        }
        return byIdentity.values().stream()
            .sorted(Comparator.comparing(Entry::relativePath).thenComparing(entry -> entry.kind().name()))
            .toList();
    }

    private static String computeCombinedDigest(List<Entry> canonicalEntries) {
        StringBuilder canonical = new StringBuilder();
        for (Entry entry : canonicalEntries) {
            String kind = entry.kind().name();
            String path = entry.relativePath();
            String sha = entry.sha256();
            canonical.append(kind.length()).append(':').append(kind)
                .append('|').append(path.length()).append(':').append(path)
                .append('|').append(sha.length()).append(':').append(sha)
                .append('\n');
        }
        return sha256Hex(canonical.toString());
    }

    /**
     * Computes a lowercase hex SHA-256 digest for UTF-8 text.
     *
     * @param content UTF-8 text
     * @return 64-character lowercase hex digest
     */
    public static String sha256Hex(String content) {
        Objects.requireNonNull(content, "content must not be null");
        return sha256Hex(content.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Computes a lowercase hex SHA-256 digest for raw bytes.
     *
     * @param bytes raw bytes
     * @return 64-character lowercase hex digest
     */
    public static String sha256Hex(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes must not be null");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }
}
