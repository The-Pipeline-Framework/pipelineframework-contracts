/*
 * Copyright (c) 2026 Mariano Barcia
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

package org.pipelineframework.config.parallel;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.pipelineframework.config.ImmutableConfigValues;

/**
 * Single named unary arm inside a structured {@code .par} fork-join step (ADR-0098).
 *
 * @param armName unique field name on the join record
 * @param armStepId deterministic scoped step identifier ({@code <parentStepId>.par.<armName>})
 * @param inputTypeName canonical input type name entering this arm
 * @param outputTypeName canonical output type name emitted by this arm
 * @param steps ordered normalized v3 step descriptors executed within this arm
 */
public record ParallelArmContract(
    String armName,
    String armStepId,
    String inputTypeName,
    String outputTypeName,
    List<Map<String, Object>> steps
) {
    public ParallelArmContract {
        armName = requireNonBlank(armName, "armName");
        armStepId = requireNonBlank(armStepId, "armStepId");
        inputTypeName = requireNonBlank(inputTypeName, "inputTypeName");
        outputTypeName = requireNonBlank(outputTypeName, "outputTypeName");
        Objects.requireNonNull(steps, "steps must not be null");
        if (steps.isEmpty()) {
            throw new IllegalArgumentException("Parallel arm '" + armName + "' must contain at least one step");
        }
        steps = steps.stream().map(ImmutableConfigValues::copy).toList();
    }

    private static String requireNonBlank(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
        return value.trim();
    }
}
