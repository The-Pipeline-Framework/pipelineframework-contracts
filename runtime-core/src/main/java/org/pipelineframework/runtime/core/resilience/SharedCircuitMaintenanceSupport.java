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
     * Propagates an authoritative shared-circuit snapshot stamped with the pre-call observation
     * timestamp so delayed replies cannot appear fresh past {@code observedAt + maxStateStaleness}
     * or breach cross-replica drain propagation fences.
     */
    void observeAuthoritativeState(
        CircuitIdentity identity,
        SharedCircuitSnapshot snapshot,
        Instant observedAt
    );

    /**
     * Propagates a freshly persisted authoritative shared-circuit snapshot using the current wall
     * clock as observation timestamp. Callers propagating asynchronous store responses should prefer
     * {@link #observeAuthoritativeState(CircuitIdentity, SharedCircuitSnapshot, Instant)} with the
     * pre-call timestamp.
     */
    default void observeAuthoritativeState(CircuitIdentity identity, SharedCircuitSnapshot snapshot) {
        observeAuthoritativeState(identity, snapshot, Instant.now());
    }

    /**
     * Invalidates local freshness for {@code identity} while preserving monotonic epoch/version floors.
     */
    void invalidateShared(CircuitIdentity identity);
}
