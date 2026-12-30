package org.pipelineframework.runtime.core.resilience;

import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * Narrow authority SPI for one shared dependency circuit domain.
 *
 * <p>Implementations own authoritative state, policy-fingerprint validation, half-open probe leases,
 * and explicit caller-initiated proactive maintenance holds. This is deliberately not a general
 * distributed-state abstraction and is independent from durable execution state.</p>
 */
public interface SharedCircuitStateStore {

    CompletionStage<SharedCircuitSnapshot> read(CircuitIdentity identity, CircuitPolicy policy);

    /**
     * Reads authoritative circuit state with an explicit observation timestamp so an expired
     * {@link SharedCircuitStatus#HELD} lease can reconcile atomically to {@link SharedCircuitStatus#CLOSED}.
     */
    default CompletionStage<SharedCircuitSnapshot> read(
        CircuitIdentity identity,
        CircuitPolicy policy,
        Instant now
    ) {
        return read(identity, policy);
    }

    /**
     * Policy-free authoritative state read used by administrative/control-plane hold checks and drain
     * observation. Reconciles an expired {@link SharedCircuitStatus#HELD} lease to
     * {@link SharedCircuitStatus#CLOSED}.
     */
    default CompletionStage<SharedCircuitSnapshot> readState(CircuitIdentity identity, Instant now) {
        return CompletableFuture.failedFuture(new UnsupportedOperationException(
            "SharedCircuitStateStore does not support policy-free state inspection"));
    }

    /**
     * Places or idempotently renews a bounded proactive maintenance hold ({@link SharedCircuitStatus#HELD}).
     *
     * <p>Proactive holds are always explicitly caller-initiated; they never activate automatically on
     * dependency faults. Placing a hold must atomically fence out concurrent reactive failure writes
     * and half-open probe leases. Re-invoking with the same active {@code holdId} renews the fail-safe
     * lease while preserving the original {@code heldAt}; invoking with a different {@code holdId}
     * while an unexpired hold is active must fail closed with {@link SharedCircuitHoldConflictException}.</p>
     */
    default CompletionStage<SharedCircuitSnapshot> placeMaintenanceHold(
        CircuitIdentity identity,
        SharedCircuitHoldRequest request,
        Instant now
    ) {
        return CompletableFuture.failedFuture(new UnsupportedOperationException(
            "SharedCircuitStateStore does not support proactive maintenance holds"));
    }

    /**
     * Releases an active proactive maintenance hold, transitioning {@link SharedCircuitStatus#HELD}
     * to {@link SharedCircuitStatus#CLOSED} while clearing pre-maintenance failure buckets.
     *
     * <p>Releasing an already-non-held or expired circuit is idempotent. When {@code expectedHoldId}
     * is present and does not match an active unexpired hold, the store must fail closed with
     * {@link SharedCircuitHoldConflictException}.</p>
     */
    default CompletionStage<SharedCircuitSnapshot> releaseMaintenanceHold(
        CircuitIdentity identity,
        Optional<String> expectedHoldId,
        Instant now
    ) {
        return CompletableFuture.failedFuture(new UnsupportedOperationException(
            "SharedCircuitStateStore does not support proactive maintenance holds"));
    }

    CompletionStage<SharedCircuitSnapshot> recordHealthFailures(
        CircuitIdentity identity,
        CircuitPolicy policy,
        int failures,
        Instant observedAt);

    CompletionStage<SharedCircuitProbeDecision> acquireHalfOpenProbe(
        CircuitIdentity identity,
        CircuitPolicy policy,
        String owner,
        Instant now);

    CompletionStage<Void> completeProbe(
        CircuitIdentity identity,
        CircuitPolicy policy,
        SharedCircuitProbe probe,
        CircuitOutcome outcome,
        Instant completedAt);
}
