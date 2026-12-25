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

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Immutable specification of a target document collection for one persisted TPF snapshot type.
 *
 * @param collectionName validated target collection name
 * @param idFields ordered, non-empty list of document field names participating in the primary key
 * @param fields ordered, non-empty list of top-level snapshot fields
 * @param ttlField optional top-level field name carrying TTL epoch seconds (ADR-0105)
 */
public record DocumentCollectionSpec(
    String collectionName,
    List<String> idFields,
    List<DocumentFieldSpec> fields,
    Optional<String> ttlField
) {

    static final Pattern VALID_COLLECTION_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_.-]*");

    /**
     * Convenience constructor for snapshot types without a declared TTL field.
     *
     * @param collectionName validated target collection name
     * @param idFields ordered, non-empty list of document field names participating in the primary key
     * @param fields ordered, non-empty list of top-level snapshot fields
     */
    public DocumentCollectionSpec(
        String collectionName,
        List<String> idFields,
        List<DocumentFieldSpec> fields
    ) {
        this(collectionName, idFields, fields, Optional.empty());
    }

    public DocumentCollectionSpec {
        Objects.requireNonNull(collectionName, "collectionName must not be null");
        Objects.requireNonNull(idFields, "idFields must not be null");
        Objects.requireNonNull(fields, "fields must not be null");
        Objects.requireNonNull(ttlField, "ttlField must not be null");
        String trimmed = collectionName.trim();
        if (!VALID_COLLECTION_NAME.matcher(trimmed).matches() || trimmed.startsWith("system.")) {
            throw new IllegalArgumentException(
                "Invalid document collection name '" + collectionName
                    + "': expected [A-Za-z_][A-Za-z0-9_.-]* and must not start with 'system.'");
        }
        if (idFields.isEmpty()) {
            throw new IllegalArgumentException(
                "Document collection '" + trimmed + "' must declare at least one ID field");
        }
        if (fields.isEmpty()) {
            throw new IllegalArgumentException(
                "Document collection '" + trimmed + "' must declare at least one field");
        }
        List<String> idCopy = List.copyOf(idFields);
        List<DocumentFieldSpec> fieldCopy = List.copyOf(fields);
        Set<String> seenFields = new HashSet<>();
        for (DocumentFieldSpec field : fieldCopy) {
            Objects.requireNonNull(field, "fields must not contain null entries");
            if (!seenFields.add(field.fieldName())) {
                throw new IllegalArgumentException(
                    "Duplicate document field '" + field.fieldName() + "' in collection '" + trimmed + "'");
            }
        }
        Set<String> seenIds = new HashSet<>();
        for (String idField : idCopy) {
            Objects.requireNonNull(idField, "idFields must not contain null entries");
            if (!seenFields.contains(idField)) {
                throw new IllegalArgumentException(
                    "Document ID field '" + idField + "' is not declared in collection '" + trimmed + "'");
            }
            if (!seenIds.add(idField)) {
                throw new IllegalArgumentException(
                    "Duplicate document ID field '" + idField + "' in collection '" + trimmed + "'");
            }
        }
        for (DocumentFieldSpec field : fieldCopy) {
            if (field.idField() != seenIds.contains(field.fieldName())) {
                throw new IllegalArgumentException(
                    "Document field '" + field.fieldName() + "' idField flag (" + field.idField()
                        + ") does not match idFields declaration in collection '" + trimmed + "'");
            }
        }
        if (ttlField.isPresent()) {
            String ttl = ttlField.get();
            if (ttl.isBlank()) {
                throw new IllegalArgumentException(
                    "Document TTL field name must not be blank in collection '" + trimmed + "'");
            }
            if (!seenFields.contains(ttl)) {
                throw new IllegalArgumentException(
                    "Document TTL field '" + ttl + "' is not declared in collection '" + trimmed + "'");
            }
            if (seenIds.contains(ttl)) {
                throw new IllegalArgumentException(
                    "Document TTL field '" + ttl + "' must not also be an ID field in collection '" + trimmed + "'");
            }
        }
        collectionName = trimmed;
        idFields = idCopy;
        fields = fieldCopy;
    }

    /**
     * Indicates whether the snapshot declares a composite {@code _id} spanning multiple fields.
     *
     * @return {@code true} when more than one field contributes to {@code _id}
     */
    public boolean compositeId() {
        return idFields.size() > 1;
    }
}
