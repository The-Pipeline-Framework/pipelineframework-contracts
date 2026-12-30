package org.pipelineframework.runtime.core.resilience;

/**
 * Authoritative shared-circuit state.
 *
 * <p>{@link #CLOSED}, {@link #OPEN}, and {@link #HALF_OPEN} represent automatic reactive health
 * protection. {@link #HELD} represents an explicit caller-initiated proactive maintenance hold that
 * strictly suppresses half-open probes until explicitly released or its fail-safe lease expires.</p>
 */
public enum SharedCircuitStatus {
    CLOSED,
    OPEN,
    HALF_OPEN,
    HELD
}
