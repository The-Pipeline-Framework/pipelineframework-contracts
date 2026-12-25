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

package org.pipelineframework.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a JAX-RS resource method as an application read query exported into the compiled
 * {@code META-INF/pipeline/read-queries.json} descriptor.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ReadQuery {

    /**
     * Stable query identifier matching {@code ^[a-z][a-z0-9-]{1,63}$}.
     *
     * @return the unique read-query identifier
     */
    String value();

    /**
     * Optional concise summary describing the read query.
     *
     * @return concise summary text, or empty string when omitted
     */
    String summary() default "";

    /**
     * Optional detailed description of the read query semantics.
     *
     * @return detailed description text, or empty string when omitted
     */
    String description() default "";

    /**
     * Optional explicit Java input type override used to derive the query input schema.
     *
     * @return explicit input type, or {@code Void.class} to derive from method parameters
     */
    Class<?> input() default Void.class;

    /**
     * Optional explicit Java output type override used to derive the query output schema.
     *
     * @return explicit output type, or {@code Void.class} to derive from the method return type
     */
    Class<?> output() default Void.class;
}
