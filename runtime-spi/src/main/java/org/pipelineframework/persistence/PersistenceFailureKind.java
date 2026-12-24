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

package org.pipelineframework.persistence;

/**
 * Semantic classification of a failure raised by a {@link PersistenceProvider}.
 *
 * <p>Providers inspect their native driver exceptions and return an authoritative classification
 * so the core persistence plugin does not hardcode database-specific exception types.</p>
 */
public enum PersistenceFailureKind {

    /**
     * Duplicate key violation positively attributed to the snapshot primary key (for example SQL
     * {@code PRIMARY} key or MongoDB {@code _id_} index). Eligible for configured
     * {@code duplicate-key=ignore|upsert} recovery.
     */
    PRIMARY_KEY_DUPLICATE,

    /**
     * Unique constraint or index violation on a non-primary key (or an ambiguous duplicate that
     * cannot be positively attributed to the primary key). Must fail closed without being
     * suppressed by {@code duplicate-key=ignore|upsert}.
     */
    SECONDARY_UNIQUE_VIOLATION,

    /**
     * Transient connectivity, timeout, election, or temporary server unavailability error eligible
     * for pipeline step retry.
     */
    TRANSIENT,

    /**
     * Definitive non-retryable persistence error (schema mismatch, validation failure, type error,
     * authorization failure, etc.).
     */
    NON_RETRYABLE,

    /**
     * Provider did not classify the failure; the persistence plugin falls back to generic timeout
     * and connectivity heuristics.
     */
    UNKNOWN
}
