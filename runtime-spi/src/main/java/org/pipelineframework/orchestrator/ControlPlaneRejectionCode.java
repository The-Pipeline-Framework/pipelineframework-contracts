package org.pipelineframework.orchestrator;

import java.util.Objects;

/**
 * Canonical rejection and denial codes for multi-tenant control-plane perimeter checks.
 */
public final class ControlPlaneRejectionCode {

    public static final String TENANT_REQUIRED = "TENANT_REQUIRED";
    public static final String TENANT_NOT_ALLOWED = "TENANT_NOT_ALLOWED";
    public static final String TENANT_TRANSITION_QUOTA_SATURATED = "TENANT_TRANSITION_QUOTA_SATURATED";
    public static final String THROTTLED_BUDGET_EXCEEDED = "THROTTLED_BUDGET_EXCEEDED";
    public static final String TENANT_EXECUTION_PAUSED = "TENANT_EXECUTION_PAUSED";
    public static final String TENANT_CONSECUTIVE_FAILURE_PAUSED = "TENANT_CONSECUTIVE_FAILURE_PAUSED";
    public static final String EXECUTION_MAX_STEPS_EXCEEDED = "EXECUTION_MAX_STEPS_EXCEEDED";
    public static final String EXECUTION_MAX_RETRIES_EXCEEDED = "EXECUTION_MAX_RETRIES_EXCEEDED";
    public static final String TRANSITION_PAYLOAD_TOO_LARGE = "TRANSITION_PAYLOAD_TOO_LARGE";

    private ControlPlaneRejectionCode() {
    }

    /**
     * Returns whether the rejection code represents transient concurrency saturation that should be
     * deferred and retried rather than terminating the execution.
     *
     * @param errorCode stable rejection code
     * @return true when the work item should be re-enqueued delayed
     */
    public static boolean isTransientDeferral(String errorCode) {
        return TENANT_TRANSITION_QUOTA_SATURATED.equals(errorCode);
    }

    /**
     * Returns whether the rejection code represents a non-retryable perimeter or budget stop.
     *
     * @param errorCode stable rejection code
     * @return true when retries must not be scheduled
     */
    public static boolean isNonRetryablePerimeterRejection(String errorCode) {
        Objects.requireNonNull(errorCode, "errorCode must not be null");
        return THROTTLED_BUDGET_EXCEEDED.equals(errorCode)
            || TENANT_EXECUTION_PAUSED.equals(errorCode)
            || TENANT_CONSECUTIVE_FAILURE_PAUSED.equals(errorCode)
            || EXECUTION_MAX_STEPS_EXCEEDED.equals(errorCode)
            || EXECUTION_MAX_RETRIES_EXCEEDED.equals(errorCode)
            || TRANSITION_PAYLOAD_TOO_LARGE.equals(errorCode);
    }
}
