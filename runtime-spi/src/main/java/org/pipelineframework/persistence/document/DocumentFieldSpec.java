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

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Immutable metadata describing one top-level document field of a persisted TPF snapshot type.
 *
 * @param fieldName validated document field name (must not start with {@code $} or contain dots/null chars)
 * @param idField {@code true} when this field participates in the document {@code _id}
 * @param nullable {@code true} when the field may be encoded as {@code null}
 */
public record DocumentFieldSpec(String fieldName, boolean idField, boolean nullable) {

    /**
     * Validated document field identifier pattern. Rejects leading {@code $}, dots, null bytes,
     * and whitespace so field paths stay injection-safe across document stores.
     */
    static final Pattern VALID_FIELD_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_-]*");

    public DocumentFieldSpec {
        Objects.requireNonNull(fieldName, "fieldName must not be null");
        String trimmed = fieldName.trim();
        if (!VALID_FIELD_NAME.matcher(trimmed).matches()) {
            throw new IllegalArgumentException(
                "Invalid document field name '" + fieldName + "': expected [A-Za-z_][A-Za-z0-9_-]*");
        }
        fieldName = trimmed;
    }
}
