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
 * Optional mapping override declaring the target document collection name for a persisted TPF
 * snapshot type (for example MongoDB collections under ADR-0104).
 *
 * <p>When omitted or blank, the TPF compiler falls back to {@link SnapshotTable#value()} if present
 * and otherwise derives a deterministic {@code snake_case} collection name from the snapshot type's
 * simple name.</p>
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface SnapshotCollection {

    /**
     * Explicit document collection name override, or empty string to use the derived default.
     *
     * @return collection name override
     */
    String value() default "";
}
