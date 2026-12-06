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

import java.util.ArrayList;
import java.util.List;

import io.smallrye.mutiny.Multi;
import io.smallrye.mutiny.Uni;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReactiveSideEffectServiceTest {

    @Test
    void baseSideEffectServiceConcatenatesSingleItemCallsWithoutStreamInterface() {
        List<String> observed = new ArrayList<>();
        ReactiveSideEffectService<String> service = item -> {
            observed.add(item);
            return Uni.createFrom().item(item);
        };

        assertFalse(service instanceof ReactiveStreamSideEffectService<?>);
        List<String> emitted = service.process(Multi.createFrom().items("a", "b", "c"))
            .collect().asList().await().indefinitely();
        assertEquals(List.of("a", "b", "c"), emitted);
        assertEquals(List.of("a", "b", "c"), observed);
    }

    @Test
    void streamSideEffectServiceDefaultsSupportsStreamExecutionToTrue() {
        List<String> observed = new ArrayList<>();
        ReactiveStreamSideEffectService<String> streamService = new ReactiveStreamSideEffectService<>() {
            @Override
            public Uni<String> process(String input) {
                return Uni.createFrom().item(input);
            }

            @Override
            public Multi<String> process(Multi<String> input) {
                return input.onItem().invoke(observed::add);
            }
        };

        assertTrue(streamService.supportsStreamExecution());
        List<String> emitted = streamService.process(Multi.createFrom().items("x", "y"))
            .collect().asList().await().indefinitely();
        assertEquals(List.of("x", "y"), emitted);
        assertEquals(List.of("x", "y"), observed);
    }
}
