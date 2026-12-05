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

package org.pipelineframework.service;

import io.smallrye.mutiny.Multi;

/**
 * Reactive side-effect service that provides a specialised intra-execution {@link Multi} stream
 * execution path (for example, demand-driven micro-batching) while passing the original items
 * downstream unchanged once their side effects complete.
 *
 * <p>Implementations inherit unary {@link #process(Object)} for scalar executions and fallback
 * paths. Services whose stream optimisation depends on runtime configuration or an underlying
 * provider capability may override {@link #supportsStreamExecution()} to return {@code false}
 * dynamically.</p>
 *
 * @param <T> the type of input/output object
 */
public interface ReactiveStreamSideEffectService<T> extends ReactiveSideEffectService<T> {

    /**
     * Declares whether stream execution via {@link #process(Multi)} is currently active for this
     * service instance.
     *
     * @return {@code true} by default; override to return {@code false} when stream execution is
     *         disabled by runtime configuration or an active provider capability
     */
    default boolean supportsStreamExecution() {
        return true;
    }

    /**
     * Process a stream of input objects and return the original items unchanged once their side
     * effects complete.
     *
     * @param input the stream of input objects to process
     * @return a Multi stream emitting the original input objects unchanged after completion
     */
    @Override
    Multi<T> process(Multi<T> input);
}
