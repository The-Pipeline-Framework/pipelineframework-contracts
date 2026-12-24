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

package org.pipelineframework.persistence;

import java.util.ArrayList;
import java.util.List;

import io.smallrye.mutiny.Uni;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PersistenceProviderBatchDefaultTest {

    private static final class RecordingProvider implements PersistenceProvider<String> {
        final List<String> persisted = new ArrayList<>();
        final List<String> upserted = new ArrayList<>();

        @Override
        public Class<String> type() {
            return String.class;
        }

        @Override
        public Uni<String> persist(String entity) {
            if ("boom".equals(entity)) {
                return Uni.createFrom().failure(new IllegalStateException("persist failure"));
            }
            persisted.add(entity);
            return Uni.createFrom().item(entity);
        }

        @Override
        public Uni<String> persistOrUpdate(String entity) {
            if ("boom".equals(entity)) {
                return Uni.createFrom().failure(new IllegalStateException("upsert failure"));
            }
            upserted.add(entity);
            return Uni.createFrom().item(entity + ":upserted");
        }

        @Override
        public boolean supports(Object entity) {
            return entity instanceof String;
        }
    }

    @Test
    void defaultSupportsBatchAndNativeIgnoreUpsertAreFalse() {
        RecordingProvider provider = new RecordingProvider();
        assertFalse(provider.supportsBatch());
        assertFalse(provider.supportsNativeIgnore());
        assertFalse(provider.supportsNativeUpsert());
        assertFalse(provider.isBlocking());
        assertEquals(PersistenceFailureKind.UNKNOWN, provider.classifyFailure(new RuntimeException("boom")));
    }

    @Test
    void defaultPersistBatchIgnoreDelegatesToPersistInOrder() {
        RecordingProvider provider = new RecordingProvider();

        assertTrue(provider.persistBatchIgnore(List.of()).await().indefinitely().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> provider.persistBatchIgnore(null).await().indefinitely());

        List<String> result = provider.persistBatchIgnore(List.of("a", "b")).await().indefinitely();
        assertEquals(List.of("a", "b"), result);
        assertEquals(List.of("a", "b"), provider.persisted);
    }

    @Test
    void defaultPersistBatchDelegatesInOrderAndPropagatesFailure() {
        RecordingProvider provider = new RecordingProvider();

        assertTrue(provider.persistBatch(List.of()).await().indefinitely().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> provider.persistBatch(null).await().indefinitely());

        List<String> result = provider.persistBatch(List.of("a", "b", "c")).await().indefinitely();
        assertEquals(List.of("a", "b", "c"), result);
        assertEquals(List.of("a", "b", "c"), provider.persisted);

        provider.persisted.clear();
        assertThrows(IllegalStateException.class,
            () -> provider.persistBatch(List.of("ok", "boom", "after")).await().indefinitely());
        assertEquals(List.of("ok"), provider.persisted);
    }

    @Test
    void defaultPersistOrUpdateBatchDelegatesInOrderAndPropagatesFailure() {
        RecordingProvider provider = new RecordingProvider();

        assertTrue(provider.persistOrUpdateBatch(List.of()).await().indefinitely().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> provider.persistOrUpdateBatch(null).await().indefinitely());

        List<String> result = provider.persistOrUpdateBatch(List.of("x", "y")).await().indefinitely();
        assertEquals(List.of("x:upserted", "y:upserted"), result);
        assertEquals(List.of("x", "y"), provider.upserted);

        provider.upserted.clear();
        assertThrows(IllegalStateException.class,
            () -> provider.persistOrUpdateBatch(List.of("ok", "boom", "after")).await().indefinitely());
        assertEquals(List.of("ok"), provider.upserted);
    }
}
