package org.pipelineframework.orchestrator;

/**
 * Administrative execution admission state for a tenant or scope.
 */
public enum TenantAdmissionState {
    /** Execution admissions and transitions proceed subject to numeric budget policies. */
    ACTIVE,
    /** New submissions and active transitions are paused administratively. */
    PAUSED,
    /** New submissions and active transitions are throttled due to an external budget ceiling. */
    THROTTLED_BUDGET_EXCEEDED
}
