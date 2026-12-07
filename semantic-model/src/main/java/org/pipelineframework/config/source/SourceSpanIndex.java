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

package org.pipelineframework.config.source;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Maps lowered semantic keys (types, pipelines, steps, connectors) back to their authored
 * {@link SourceSpan} for precise compiler diagnostics.
 */
public final class SourceSpanIndex {
    private static final SourceSpanIndex EMPTY = new SourceSpanIndex(Map.of(), Map.of(), Map.of(), Map.of());

    private final Map<String, SourceSpan> types;
    private final Map<String, SourceSpan> pipelines;
    private final Map<String, SourceSpan> steps;
    private final Map<String, SourceSpan> connectors;

    private SourceSpanIndex(
        Map<String, SourceSpan> types,
        Map<String, SourceSpan> pipelines,
        Map<String, SourceSpan> steps,
        Map<String, SourceSpan> connectors
    ) {
        this.types = Collections.unmodifiableMap(new LinkedHashMap<>(types));
        this.pipelines = Collections.unmodifiableMap(new LinkedHashMap<>(pipelines));
        this.steps = Collections.unmodifiableMap(new LinkedHashMap<>(steps));
        this.connectors = Collections.unmodifiableMap(new LinkedHashMap<>(connectors));
    }

    /**
     * Returns an empty span index.
     *
     * @return empty index
     */
    public static SourceSpanIndex empty() {
        return EMPTY;
    }

    /**
     * Creates a mutable builder for constructing a {@link SourceSpanIndex}.
     *
     * @return new builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Looks up the source span of a declared type.
     *
     * @param typeName canonical type name
     * @return span if recorded
     */
    public Optional<SourceSpan> typeSpan(String typeName) {
        return Optional.ofNullable(types.get(typeName));
    }

    /**
     * Looks up the source span of a declared pipeline definition.
     *
     * @param pipelineName pipeline definition name ({@code "main"} for root)
     * @return span if recorded
     */
    public Optional<SourceSpan> pipelineSpan(String pipelineName) {
        return Optional.ofNullable(pipelines.get(pipelineName));
    }

    /**
     * Looks up the source span of a step within a pipeline definition.
     *
     * @param pipelineName pipeline definition name ({@code "main"} for root)
     * @param stepName canonical authored step name
     * @return span if recorded
     */
    public Optional<SourceSpan> stepSpan(String pipelineName, String stepName) {
        return Optional.ofNullable(steps.get(stepKey(pipelineName, stepName)));
    }

    /**
     * Looks up the source span of a connector binding.
     *
     * @param connectorName connector binding name
     * @return span if recorded
     */
    public Optional<SourceSpan> connectorSpan(String connectorName) {
        return Optional.ofNullable(connectors.get(connectorName));
    }

    /**
     * Returns all recorded type spans.
     *
     * @return immutable map of type name to span
     */
    public Map<String, SourceSpan> types() {
        return types;
    }

    /**
     * Returns all recorded pipeline spans.
     *
     * @return immutable map of pipeline name to span
     */
    public Map<String, SourceSpan> pipelines() {
        return pipelines;
    }

    /**
     * Returns all recorded step spans keyed by {@code pipelineName + "::" + stepName}.
     *
     * @return immutable map of step key to span
     */
    public Map<String, SourceSpan> steps() {
        return steps;
    }

    /**
     * Returns all recorded connector spans.
     *
     * @return immutable map of connector name to span
     */
    public Map<String, SourceSpan> connectors() {
        return connectors;
    }

    private static String stepKey(String pipelineName, String stepName) {
        return pipelineName + "::" + stepName;
    }

    /**
     * Builder for {@link SourceSpanIndex}.
     */
    public static final class Builder {
        private final Map<String, SourceSpan> types = new LinkedHashMap<>();
        private final Map<String, SourceSpan> pipelines = new LinkedHashMap<>();
        private final Map<String, SourceSpan> steps = new LinkedHashMap<>();
        private final Map<String, SourceSpan> connectors = new LinkedHashMap<>();

        private Builder() {
        }

        public Builder type(String typeName, SourceSpan span) {
            types.put(Objects.requireNonNull(typeName, "typeName"), Objects.requireNonNull(span, "span"));
            return this;
        }

        public Builder pipeline(String pipelineName, SourceSpan span) {
            pipelines.put(Objects.requireNonNull(pipelineName, "pipelineName"), Objects.requireNonNull(span, "span"));
            return this;
        }

        public Builder step(String pipelineName, String stepName, SourceSpan span) {
            steps.put(
                stepKey(Objects.requireNonNull(pipelineName, "pipelineName"),
                    Objects.requireNonNull(stepName, "stepName")),
                Objects.requireNonNull(span, "span"));
            return this;
        }

        public Builder connector(String connectorName, SourceSpan span) {
            connectors.put(Objects.requireNonNull(connectorName, "connectorName"), Objects.requireNonNull(span, "span"));
            return this;
        }

        public SourceSpanIndex build() {
            return new SourceSpanIndex(types, pipelines, steps, connectors);
        }
    }
}
