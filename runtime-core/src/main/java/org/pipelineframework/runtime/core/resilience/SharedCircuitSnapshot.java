package org.pipelineframework.runtime.core.resilience;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/** Immutable authoritative snapshot returned by a shared circuit store. */
public record SharedCircuitSnapshot(
    SharedCircuitStatus status,
    long epoch,
    long version,
    Instant openUntil,
    Optional<SharedCircuitHold> hold
) {
    /** Backwards-compatible snapshot form for non-held states. */
    public SharedCircuitSnapshot(
        SharedCircuitStatus status,
        long epoch,
        long version,
        Instant openUntil
    ) {
        this(status, epoch, version, openUntil, Optional.empty());
    }

    public SharedCircuitSnapshot {
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(openUntil, "openUntil must not be null");
        hold = Objects.requireNonNull(hold, "hold must not be null");
        if (epoch < 0 || version < 0) {
            throw new IllegalArgumentException("epoch and version must not be negative");
        }
        if (status == SharedCircuitStatus.HELD) {
            SharedCircuitHold activeHold = hold.orElseThrow(
                () -> new IllegalArgumentException("hold metadata is required when status is HELD"));
            if (!openUntil.equals(activeHold.expiresAt())) {
                throw new IllegalArgumentException("openUntil must equal hold.expiresAt when status is HELD");
            }
        } else if (hold.isPresent()) {
            throw new IllegalArgumentException("hold metadata must be empty when status is " + status);
        }
    }

    public static SharedCircuitSnapshot closed() {
        return new SharedCircuitSnapshot(SharedCircuitStatus.CLOSED, 0L, 0L, Instant.MIN, Optional.empty());
    }

    public boolean isHeldAt(Instant now) {
        Objects.requireNonNull(now, "now must not be null");
        return status == SharedCircuitStatus.HELD && hold.filter(active -> active.isActiveAt(now)).isPresent();
    }
}
