package org.pipelineframework.runtime.core.resilience;

/**
 * Cause of a circuit admission refusal when no dependency call was started.
 */
public enum CircuitOpenReason {
    /** Circuit opened reactively after observed dependency health failures. */
    REACTIVE_OPEN,
    /** Half-open recovery probe capacity is currently saturated. */
    HALF_OPEN_SATURATED,
    /**
     * Explicit caller-initiated proactive maintenance hold. Half-open probes are strictly
     * suppressed until explicitly released or the fail-safe recovery lease expires.
     */
    MAINTENANCE_HOLD
}
