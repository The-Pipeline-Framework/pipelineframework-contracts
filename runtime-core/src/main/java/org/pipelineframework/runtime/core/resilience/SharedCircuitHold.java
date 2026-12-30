package org.pipelineframework.runtime.core.resilience;

import java.time.Instant;
import java.util.Objects;

/**
 * Immutable metadata for an explicit caller-initiated proactive maintenance hold on a shared circuit.
 *
 * <p>A hold never activates automatically; an operator or cutover automation explicitly places it
 * before a planned cutover and releases it afterward. {@code expiresAt} is a fail-safe recovery
 * lease so deferred work resumes automatically if the caller crashes before releasing—not a rigid
 * downtime duration.</p>
 */
public record SharedCircuitHold(
    String holdId,
    String owner,
    String reason,
    Instant heldAt,
    Instant expiresAt
) {
    public SharedCircuitHold {
        holdId = requireText(holdId, "holdId");
        owner = requireText(owner, "owner");
        reason = requireText(reason, "reason");
        Objects.requireNonNull(heldAt, "heldAt must not be null");
        Objects.requireNonNull(expiresAt, "expiresAt must not be null");
        if (!expiresAt.isAfter(heldAt)) {
            throw new IllegalArgumentException("expiresAt must be after heldAt");
        }
    }

    public boolean isActiveAt(Instant now) {
        Objects.requireNonNull(now, "now must not be null");
        return now.isBefore(expiresAt);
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
