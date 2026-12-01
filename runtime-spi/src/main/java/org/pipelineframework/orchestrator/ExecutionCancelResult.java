package org.pipelineframework.orchestrator;

import java.util.Objects;

/**
 * Outcome of an explicit execution cancellation request.
 *
 * @param tenantId tenant identifier
 * @param executionId execution identifier
 * @param previousStatus execution status observed prior to cancellation
 * @param status execution status after cancellation
 * @param version persisted execution version after cancellation
 * @param alreadyCancelled true when the execution was already cancelled prior to this request
 * @param cancelledAwaits number of non-terminal await interactions cancelled alongside the execution
 * @param reason normalized cancellation reason
 */
public record ExecutionCancelResult(
    String tenantId,
    String executionId,
    ExecutionStatus previousStatus,
    ExecutionStatus status,
    long version,
    boolean alreadyCancelled,
    int cancelledAwaits,
    String reason
) {
    /**
     * Compact constructor validating cancellation result invariants.
     */
    public ExecutionCancelResult {
        tenantId = requireNonBlank(tenantId, "tenantId");
        executionId = requireNonBlank(executionId, "executionId");
        Objects.requireNonNull(previousStatus, "previousStatus must not be null");
        Objects.requireNonNull(status, "status must not be null");
        if (version < 0) {
            throw new IllegalArgumentException("version must be >= 0");
        }
        if (cancelledAwaits < 0) {
            throw new IllegalArgumentException("cancelledAwaits must be >= 0");
        }
        reason = requireNonBlank(reason, "reason");
    }

    private static String requireNonBlank(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
        return value;
    }
}
