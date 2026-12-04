/*
 * Copyright (c) 2023-2025 Mariano Barcia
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

package org.pipelineframework.config.pipeline;

import java.util.Objects;
import java.util.Optional;

import org.pipelineframework.config.expression.InlineAwaitProjectorContract;

/**
 * Request-aware Await completion configuration.
 *
 * @param type actor-supplied completion payload type
 * @param projector pure {@code AwaitCompletionProjector} implementation class (blank when {@code inlineProjector} is present)
 * @param inlineProjector optional pure inline completion projector contract (ADR-0097)
 */
public record PipelineYamlAwaitCompletion(
    String type,
    String projector,
    Optional<InlineAwaitProjectorContract> inlineProjector
) {
    public PipelineYamlAwaitCompletion {
        if (type == null || type.isBlank()) {
            throw new IllegalArgumentException("await.completion.type must be defined");
        }
        inlineProjector = Objects.requireNonNull(inlineProjector, "inlineProjector must not be null");
        if (inlineProjector.isEmpty() && (projector == null || projector.isBlank())) {
            throw new IllegalArgumentException("await.completion.projector must be defined");
        }
        if (inlineProjector.isPresent() && projector != null && !projector.isBlank()) {
            throw new IllegalArgumentException("await.completion must declare either projector or inlineProjector, not both");
        }
        type = type.trim();
        projector = projector == null ? "" : projector.trim();
    }

    /**
     * Creates a class-backed completion projector configuration.
     *
     * @param type actor-supplied completion payload type
     * @param projector pure {@code AwaitCompletionProjector} class name
     */
    public PipelineYamlAwaitCompletion(String type, String projector) {
        this(type, projector, Optional.empty());
    }

    /**
     * Creates an inline pure-expression completion projector configuration.
     *
     * @param type actor-supplied completion payload type
     * @param inlineProjector pure inline completion projector contract
     * @return completion configuration
     */
    public static PipelineYamlAwaitCompletion inline(String type, InlineAwaitProjectorContract inlineProjector) {
        return new PipelineYamlAwaitCompletion(
            type, "", Optional.of(Objects.requireNonNull(inlineProjector, "inlineProjector must not be null")));
    }
}
