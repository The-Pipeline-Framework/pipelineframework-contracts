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

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class ReadQueryAnnotationTest {

    @ReadQuery("list-orders")
    void defaultsOnly() {
    }

    @ReadQuery(
        value = "search-orders",
        summary = "Search orders",
        description = "Filters orders by status",
        input = String.class,
        output = Integer.class)
    void explicitAttributes() {
    }

    @Test
    void retentionTargetAndDocumentedMetaAnnotationsMatchContract() {
        assertNotNull(ReadQuery.class.getAnnotation(Documented.class));
        Retention retention = ReadQuery.class.getAnnotation(Retention.class);
        assertNotNull(retention);
        assertEquals(RetentionPolicy.RUNTIME, retention.value());
        Target target = ReadQuery.class.getAnnotation(Target.class);
        assertNotNull(target);
        assertArrayEquals(new ElementType[] {ElementType.METHOD}, target.value());
    }

    @Test
    void defaultsAndExplicitValuesAreAccessibleAtRuntime() throws Exception {
        ReadQuery defaults = getClass().getDeclaredMethod("defaultsOnly").getAnnotation(ReadQuery.class);
        assertNotNull(defaults);
        assertEquals("list-orders", defaults.value());
        assertEquals("", defaults.summary());
        assertEquals("", defaults.description());
        assertEquals(Void.class, defaults.input());
        assertEquals(Void.class, defaults.output());

        ReadQuery explicit = getClass().getDeclaredMethod("explicitAttributes").getAnnotation(ReadQuery.class);
        assertNotNull(explicit);
        assertEquals("search-orders", explicit.value());
        assertEquals("Search orders", explicit.summary());
        assertEquals("Filters orders by status", explicit.description());
        assertEquals(String.class, explicit.input());
        assertEquals(Integer.class, explicit.output());
    }
}
