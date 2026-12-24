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

/**
 * Compile-time-generated, reflection-free document snapshot adapter binding a persisted TPF value
 * type to its target {@link DocumentCollectionSpec} and {@link DocumentSink} (ADR-0104).
 *
 * <p>Separating {@link #bindId(Object, DocumentSink)} from {@link #bindFields(Object, DocumentSink)}
 * lets document persistence providers (such as {@code MongoPersistenceProvider}) construct full
 * documents for {@code insertOne}/{@code replaceOne} as well as atomic primary-key-targeted
 * ignore updates ({@code $setOnInsert}) without mutating or reparsing documents.</p>
 *
 * @param <T> persisted snapshot type
 */
public interface SnapshotDocumentAdapter<T> {

    /**
     * Reserved primary-key field name emitted by {@link #bindId(Object, DocumentSink)}.
     */
    String ID_FIELD_NAME = "_id";

    /**
     * Returns the exact snapshot type bound by this adapter.
     *
     * @return non-null snapshot class
     */
    Class<T> type();

    /**
     * Returns the immutable collection and field metadata for this snapshot type.
     *
     * @return non-null collection specification
     */
    DocumentCollectionSpec collectionSpec();

    /**
     * Emits the deterministic document primary key under field name {@value #ID_FIELD_NAME}.
     *
     * <p>Single-field primary keys emit the scalar value directly; composite primary keys emit an
     * ordered embedded document containing each key component.</p>
     *
     * @param value non-null snapshot instance
     * @param sink target document sink
     */
    void bindId(T value, DocumentSink sink);

    /**
     * Emits all document fields excluding {@value #ID_FIELD_NAME} into {@code sink}.
     *
     * @param value non-null snapshot instance
     * @param sink target document sink
     */
    void bindFields(T value, DocumentSink sink);

    /**
     * Indicates whether this adapter handles {@code value}.
     *
     * @param value candidate snapshot object
     * @return {@code true} when {@code value} is non-null and an instance of {@link #type()}
     */
    default boolean supports(Object value) {
        return value != null && type().isInstance(value);
    }
}
