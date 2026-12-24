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

import java.util.Optional;

/**
 * Explicit, reflection-free value codec converting a domain component type into a document-bindable
 * wire value for {@link SnapshotDocumentAdapter} implementations (ADR-0104).
 *
 * @param <T> domain component type
 * @param <S> document-bindable scalar wire type (for example {@code String}, {@code BigDecimal},
 *            {@code Long}, {@code Instant}, {@code byte[]})
 */
public interface DocumentCodec<T, S> {

    /**
     * Returns the domain component type encoded by this codec.
     *
     * @return non-null domain type
     */
    Class<T> domainType();

    /**
     * Encodes a non-null domain value into its document wire representation.
     *
     * @param value non-null domain value
     * @return encoded wire value, or {@link Optional#empty()} to write {@code null}
     */
    Optional<S> encode(T value);
}
