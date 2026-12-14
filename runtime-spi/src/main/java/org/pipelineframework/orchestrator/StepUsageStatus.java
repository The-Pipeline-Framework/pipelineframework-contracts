package org.pipelineframework.orchestrator;

/**
 * Outcome classification recorded on the Coordinator's authoritative per-step usage observation.
 */
public enum StepUsageStatus {
    COMPLETED,
    WAITING_EXTERNAL,
    FAILED,
    TIMED_OUT,
    THROTTLED_BUDGET_EXCEEDED,
    PAYLOAD_TOO_LARGE,
    RUNAWAY_BOUND_EXCEEDED;

    /**
     * Whether this step outcome increments the tenant's consecutive-failure streak.
     *
     * @return true when this outcome counts as a step execution failure
     */
    public boolean countsAsConsecutiveFailure() {
        return this == FAILED || this == TIMED_OUT || this == PAYLOAD_TOO_LARGE;
    }

    /**
     * Whether this step outcome resets the tenant's consecutive-failure streak to zero.
     *
     * @return true when a healthy step progression occurred
     */
    public boolean resetsConsecutiveFailureStreak() {
        return this == COMPLETED || this == WAITING_EXTERNAL;
    }
}
