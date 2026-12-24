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

package org.pipelineframework.persistence;

import java.util.List;

import io.smallrye.mutiny.Multi;
import io.smallrye.mutiny.Uni;
import org.pipelineframework.parallelism.ThreadSafety;

/**
 * Abstraction for persistence operations that can work with different database technologies.
 *
 * @param <T> The type of entity to persist
 */
public interface PersistenceProvider<T> {

    /**
     * Gets the type of entity handled by this persistence provider.
     *
     * @return The Class object representing the entity type
     */
    Class<T> type();

    /**
     * Persist an entity and return a Uni that completes when the operation is done.
     *
     * @param entity The entity to persist
     * @return A Uni that completes with the persisted entity
     */
    Uni<T> persist(T entity);

    /**
     * Persist or update an entity, if supported by the underlying provider.
     *
     * <p>Default implementation delegates to {@link #persist(Object)}.</p>
     *
     * @param entity The entity to persist or update
     * @return A Uni that completes with the persisted or updated entity
     */
    default Uni<T> persistOrUpdate(T entity) {
        return persist(entity);
    }

    /**
     * Indicates whether this provider supports native primary-key-targeted duplicate-key ignore
     * semantics (for example PostgreSQL {@code INSERT ... ON CONFLICT (<pk>) DO NOTHING}) via
     * {@link #persistIgnore(Object)} and {@link #persistBatchIgnore(List)} without suppressing
     * non-primary-key constraint violations.
     *
     * @return {@code true} when native primary-key duplicate ignore is implemented
     */
    default boolean supportsNativeIgnore() {
        return false;
    }

    /**
     * Indicates whether this provider supports native single-round-trip upsert semantics (for
     * example PostgreSQL {@code INSERT ... ON CONFLICT (<pk>) DO UPDATE}) directly via
     * {@link #persistOrUpdate(Object)} and {@link #persistOrUpdateBatch(List)} without first
     * attempting an {@code INSERT} and rolling back on conflict.
     *
     * @return {@code true} when native upsert can be invoked directly on the first attempt
     */
    default boolean supportsNativeUpsert() {
        return false;
    }

    /**
     * Persist an entity while ignoring duplicate primary-key conflicts when supported natively.
     *
     * <p>Default implementation delegates to {@link #persist(Object)} so non-SQL providers retain
     * existing exception-based duplicate-key handling.</p>
     *
     * @param entity the entity to persist
     * @return a Uni that completes with the entity
     */
    default Uni<T> persistIgnore(T entity) {
        return persist(entity);
    }

    /**
     * Persist a batch of entities while ignoring duplicate primary-key conflicts inside a single
     * transactional boundary when supported natively.
     *
     * <p>Default implementation delegates sequentially to {@link #persistIgnore(Object)}.</p>
     *
     * @param entities non-null list of entities to persist
     * @return a Uni emitting an unmodifiable list of entities in input order once writes complete
     */
    default Uni<List<T>> persistBatchIgnore(List<T> entities) {
        if (entities == null) {
            return Uni.createFrom().failure(new IllegalArgumentException("Cannot persist a null entity batch"));
        }
        if (entities.isEmpty()) {
            return Uni.createFrom().item(List.of());
        }
        return Multi.createFrom().iterable(entities)
            .onItem().transformToUniAndConcatenate(this::persistIgnore)
            .collect().asList()
            .onItem().transform(List::copyOf);
    }

    /**
     * Indicates whether this provider supports native multi-entity batch persistence inside a single
     * transactional boundary via {@link #persistBatch(List)} and {@link #persistOrUpdateBatch(List)}.
     *
     * <p>Default implementation returns {@code false} so existing providers keep single-item execution
     * until they explicitly opt into batch semantics.</p>
     *
     * @return {@code true} when native batch persistence is implemented, {@code false} otherwise
     */
    default boolean supportsBatch() {
        return false;
    }

    /**
     * Persist a batch of entities and return a Uni that completes with the persisted entities in input order.
     *
     * <p>Default implementation delegates sequentially to {@link #persist(Object)} for backwards
     * compatibility with single-item providers.</p>
     *
     * @param entities non-null list of entities to persist
     * @return a Uni emitting an unmodifiable list of persisted entities once all writes complete
     */
    default Uni<List<T>> persistBatch(List<T> entities) {
        if (entities == null) {
            return Uni.createFrom().failure(new IllegalArgumentException("Cannot persist a null entity batch"));
        }
        if (entities.isEmpty()) {
            return Uni.createFrom().item(List.of());
        }
        return Multi.createFrom().iterable(entities)
            .onItem().transformToUniAndConcatenate(this::persist)
            .collect().asList()
            .onItem().transform(List::copyOf);
    }

    /**
     * Persist or update a batch of entities and return a Uni that completes with the persisted or updated
     * entities in input order.
     *
     * <p>Default implementation delegates sequentially to {@link #persistOrUpdate(Object)} for backwards
     * compatibility with single-item providers.</p>
     *
     * @param entities non-null list of entities to persist or update
     * @return a Uni emitting an unmodifiable list of persisted or updated entities once all writes complete
     */
    default Uni<List<T>> persistOrUpdateBatch(List<T> entities) {
        if (entities == null) {
            return Uni.createFrom().failure(new IllegalArgumentException("Cannot persist or update a null entity batch"));
        }
        if (entities.isEmpty()) {
            return Uni.createFrom().item(List.of());
        }
        return Multi.createFrom().iterable(entities)
            .onItem().transformToUniAndConcatenate(this::persistOrUpdate)
            .collect().asList()
            .onItem().transform(List::copyOf);
    }

    /**
 * Determine whether this provider can handle the given entity instance.
 *
 * @param entity the entity instance to evaluate; its runtime type is used to decide compatibility
 * @return `true` if the provider can persist the entity's runtime type, `false` otherwise
 */
    boolean supports(Object entity);

    /**
         * Indicates whether the provider supports the current thread context (virtual or platform threads).
         *
         * <p>Default implementation returns {@code true} to preserve backward compatibility.</p>
         *
         * @return {@code true} if the provider supports the current thread context, {@code false} otherwise
         */
    default boolean supportsThreadContext() {
        // Default implementation returns true to maintain backward compatibility
        return true;
    }

    /**
     * Indicates whether this provider is safe to invoke concurrently.
     *
     * <p>Default implementation returns {@code SAFE} to preserve backward compatibility.</p>
     *
     * @return the thread safety declaration for this provider
     */
    default ThreadSafety threadSafety() {
        return ThreadSafety.SAFE;
    }

    /**
     * Indicates whether this provider executes blocking I/O and must be offloaded away from a
     * reactive event-loop thread before invocation.
     *
     * <p>Default implementation returns {@code false} for non-blocking reactive providers.</p>
     *
     * @return {@code true} when execution should be offloaded to a blocking worker context
     */
    default boolean isBlocking() {
        return false;
    }

    /**
     * Classifies a native persistence failure into a provider-neutral {@link PersistenceFailureKind}.
     *
     * <p>Providers should classify primary-key duplicates, secondary unique violations, and
     * transient driver failures explicitly so core persistence orchestration remains free of
     * database-specific exception coupling. Default implementation returns
     * {@link PersistenceFailureKind#UNKNOWN}.</p>
     *
     * @param failure non-null failure thrown during persistence
     * @return semantic failure classification
     */
    default PersistenceFailureKind classifyFailure(Throwable failure) {
        return PersistenceFailureKind.UNKNOWN;
    }
}
