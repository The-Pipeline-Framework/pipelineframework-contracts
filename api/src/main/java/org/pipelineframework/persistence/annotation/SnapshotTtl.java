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

package org.pipelineframework.persistence.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a single top-level component of a persisted TPF snapshot type as a time-to-live (TTL)
 * expiration timestamp encoded in Unix epoch seconds (ADR-0105).
 *
 * <p>Supported component types are {@link java.time.Instant}, {@link java.time.OffsetDateTime},
 * {@code long}, {@link Long}, {@code Optional<Instant>}, {@code Optional<OffsetDateTime>}, and
 * {@code Optional<Long>}. At most one component per snapshot type may carry {@code @SnapshotTtl},
 * and it must not also be an ID component.</p>
 *
 * <p>When the value is {@code null} or {@code Optional.empty()}, the TTL attribute is omitted so
 * stores with native TTL (such as Amazon DynamoDB) treat the item as non-expiring.</p>
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.RECORD_COMPONENT, ElementType.FIELD, ElementType.METHOD})
public @interface SnapshotTtl {

    /**
     * Optional explicit document attribute name override, or empty string to preserve the
     * component name (or {@link SnapshotField#value()} when also annotated).
     *
     * @return attribute name override
     */
    String value() default "";
}
