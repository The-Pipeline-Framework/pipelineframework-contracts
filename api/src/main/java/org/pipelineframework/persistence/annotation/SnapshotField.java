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
 * Optional mapping override for a persisted TPF document snapshot field (ADR-0104).
 *
 * <p>When omitted, the TPF compiler preserves the canonical Java component name as the document
 * field name and infers the BSON/document encoding from the Java type.</p>
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.RECORD_COMPONENT, ElementType.FIELD, ElementType.METHOD})
public @interface SnapshotField {

    /**
     * Explicit document field name override, or empty string to preserve the component name.
     *
     * @return document field name override
     */
    String value() default "";

    /**
     * Optional {@code org.pipelineframework.persistence.document.DocumentCodec} implementation
     * class used to encode this component into a document-bindable wire value.
     *
     * @return custom document codec class, or {@code Void.class} to use built-in conversion
     */
    Class<?> codec() default Void.class;
}
