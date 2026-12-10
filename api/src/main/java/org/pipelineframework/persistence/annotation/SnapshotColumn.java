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
 * Optional mapping override for a persisted TPF snapshot column.
 *
 * <p>When omitted, the TPF compiler derives a deterministic {@code snake_case} column name from the
 * component name and infers the SQL column type from the Java type.</p>
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.RECORD_COMPONENT, ElementType.FIELD, ElementType.METHOD})
public @interface SnapshotColumn {

    /**
     * Explicit SQL column name override, or empty string to use the {@code snake_case} default.
     *
     * @return column name override
     */
    String value() default "";

    /**
     * Whether the column permits SQL {@code NULL} values (always {@code false} for primary keys and
     * Java primitive types).
     *
     * @return {@code true} when nullable
     */
    boolean nullable() default true;

    /**
     * Optional {@code VARCHAR} length hint; {@code 0} uses the dialect default.
     *
     * @return maximum length or {@code 0} for dialect default
     */
    int length() default 0;

    /**
     * When {@code true}, stores the encoded string value in a JSON / JSONB column.
     *
     * @return {@code true} to map to {@code JSONB}
     */
    boolean json() default false;

    /**
     * Optional {@code org.pipelineframework.persistence.sql.ColumnCodec} implementation class used to
     * encode this component into a SQL-bindable wire value.
     *
     * @return custom codec class, or {@code Void.class} to use built-in conversion
     */
    Class<?> codec() default Void.class;
}
