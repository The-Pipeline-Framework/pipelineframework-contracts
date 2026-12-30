package org.pipelineframework.runtime.core.resilience;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** Routes policy scope to the backend that can honestly provide that scope's guarantees. */
public final class ScopeRoutingCircuitBreaker implements CircuitBreaker, SharedCircuitMaintenanceSupport {
    private final CircuitBreaker local;
    private final CircuitBreaker shared;

    public ScopeRoutingCircuitBreaker(CircuitBreaker local, CircuitBreaker shared) {
        this.local = Objects.requireNonNull(local, "local must not be null");
        this.shared = Objects.requireNonNull(shared, "shared must not be null");
    }

    @Override
    public CompletionStage<CircuitDecision> acquire(CircuitIdentity identity, CircuitPolicy policy) {
        Objects.requireNonNull(policy, "policy must not be null");
        return switch (policy.requiredScope()) {
            case LOCAL_PROCESS -> local.acquire(identity, policy);
            case SHARED_DEPENDENCY -> shared.acquire(identity, policy);
        };
    }

    /** Checks an active shared maintenance hold when the shared backend supports it. */
    @Override
    public CompletionStage<Optional<CircuitDecision>> checkMaintenanceHold(CircuitIdentity identity) {
        Objects.requireNonNull(identity, "identity must not be null");
        if (shared instanceof SharedCircuitMaintenanceSupport maintenanceSupport) {
            return maintenanceSupport.checkMaintenanceHold(identity);
        }
        return CompletableFuture.completedFuture(Optional.empty());
    }

    /** Propagates a locally persisted shared state snapshot to the shared breaker cache. */
    @Override
    public void observeAuthoritativeState(CircuitIdentity identity, SharedCircuitSnapshot snapshot) {
        Objects.requireNonNull(identity, "identity must not be null");
        Objects.requireNonNull(snapshot, "snapshot must not be null");
        if (shared instanceof SharedCircuitMaintenanceSupport maintenanceSupport) {
            maintenanceSupport.observeAuthoritativeState(identity, snapshot);
        }
    }

    @Override
    public void observeAuthoritativeState(
        CircuitIdentity identity,
        SharedCircuitSnapshot snapshot,
        Instant observedAt
    ) {
        Objects.requireNonNull(identity, "identity must not be null");
        Objects.requireNonNull(snapshot, "snapshot must not be null");
        Objects.requireNonNull(observedAt, "observedAt must not be null");
        if (shared instanceof SharedCircuitMaintenanceSupport maintenanceSupport) {
            maintenanceSupport.observeAuthoritativeState(identity, snapshot, observedAt);
        }
    }

    /** Invalidates local freshness for {@code identity} on the shared breaker cache. */
    @Override
    public void invalidateShared(CircuitIdentity identity) {
        Objects.requireNonNull(identity, "identity must not be null");
        if (shared instanceof SharedCircuitMaintenanceSupport maintenanceSupport) {
            maintenanceSupport.invalidateShared(identity);
        }
    }
}
