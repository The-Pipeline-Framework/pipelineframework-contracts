package org.pipelineframework.orchestrator;

/**
 * Authoritative point-in-time count of in-flight execution leases observed in an {@link ExecutionStateStore}.
 *
 * @param activeLeasedExecutions executions currently {@link ExecutionStatus#RUNNING} with an unexpired lease
 * @param expiredLeaseExecutions executions currently {@link ExecutionStatus#RUNNING} whose lease has already expired
 */
public record InFlightExecutionObservation(
    int activeLeasedExecutions,
    int expiredLeaseExecutions
) {
    public InFlightExecutionObservation {
        if (activeLeasedExecutions < 0 || expiredLeaseExecutions < 0) {
            throw new IllegalArgumentException("Execution counts must not be negative");
        }
    }

    public static InFlightExecutionObservation empty() {
        return new InFlightExecutionObservation(0, 0);
    }
}
