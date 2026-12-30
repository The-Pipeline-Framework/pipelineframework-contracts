package org.pipelineframework.runtime.core.resilience;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/**
 * Caller request to place or idempotently renew a bounded proactive maintenance hold on a shared circuit.
 *
 * <p>Proactive holds are always caller-initiated (by automated cutover orchestration or an operator
 * runbook) and never trigger automatically on dependency faults. {@code ttl} bounds the fail-safe
 * recovery lease; normal workflows explicitly release the hold as soon as cutover finishes. When
 * {@code maxCumulativeDuration} is present, stores enforce it atomically from the original
 * {@code heldAt} timestamp so repeated renewals cannot exceed the configured deferral ceiling.</p>
 */
public record SharedCircuitHoldRequest(
    String holdId,
    String owner,
    String reason,
    Duration ttl,
    Optional<Duration> maxCumulativeDuration
) {
    private static final Duration MIN_TTL = Duration.ofMillis(1);

    public SharedCircuitHoldRequest(
        String holdId,
        String owner,
        String reason,
        Duration ttl
    ) {
        this(holdId, owner, reason, ttl, Optional.empty());
    }

    public SharedCircuitHoldRequest {
        holdId = requireText(holdId, "holdId");
        owner = requireText(owner, "owner");
        reason = requireText(reason, "reason");
        Objects.requireNonNull(ttl, "ttl must not be null");
        if (ttl.compareTo(MIN_TTL) < 0) {
            throw new IllegalArgumentException("ttl must be at least 1ms");
        }
        Objects.requireNonNull(maxCumulativeDuration, "maxCumulativeDuration must not be null");
        maxCumulativeDuration.ifPresent(limit -> {
            if (limit.compareTo(MIN_TTL) < 0) {
                throw new IllegalArgumentException("maxCumulativeDuration must be at least 1ms");
            }
            if (ttl.compareTo(limit) > 0) {
                throw new IllegalArgumentException("ttl must not exceed maxCumulativeDuration");
            }
        });
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name + " must not be null");
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return trimmed;
    }
}
