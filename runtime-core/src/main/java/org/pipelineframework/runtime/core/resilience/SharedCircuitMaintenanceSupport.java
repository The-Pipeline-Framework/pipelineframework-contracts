package org.pipelineframework.runtime.core.resilience;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletionStage;

/**
 * Optional shared-circuit maintenance hold hooks exposed by {@link SharedCircuitBreaker} and
 * delegating circuit breaker wrappers.
 */
public interface SharedCircuitMaintenanceSupport {

    /**
     * Checks whether {@code identity} is currently under an active proactive maintenance hold without
     * acquiring a permit, starting a half-open probe, or requiring a {@link CircuitPolicy}.
     */
    CompletionStage<Optional<CircuitDecision>> checkMaintenanceHold(CircuitIdentity identity);

    /**
     * Propagates a freshly persisted authoritative shared-circuit snapshot into local caches so
     * subsequent admissions observe it immediately and older in-flight reads cannot roll it back.
     */
    void observeAuthoritativeState(CircuitIdentity identity, SharedCircuitSnapshot snapshot);

    /**
     * Propagates an authoritative shared-circuit snapshot stamped with the pre-call observation
     * timestamp so delayed replies cannot appear fresh past {@code observedAt + maxStateStaleness}
     * or breach cross-replica drain propagation fences.
     */
    default void observeAuthoritativeState(
        CircuitIdentity identity,
        SharedCircuitSnapshot snapshot,
        Instant observedAt
    ) {
        Objects.requireNonNull(observedAt, "observedAt must not be null");
        observeAuthoritativeState(identity, snapshot);
    }

    /**
     * Invalidates local freshness for {@code identity} while preserving monotonic epoch/version floors.
     */
    void invalidateShared(CircuitIdentity identity);
}
