package org.pipelineframework.orchestrator;

import java.util.Objects;

/**
 * Signed asynchronous transition callback envelope sent by a remote worker to the Coordinator's
 * callback endpoint upon completing, suspending, or failing an asynchronously dispatched transition.
 * Carries exact generation/version fencing coordinates so stale or cancelled callbacks are rejected cleanly.
 */
public record AsyncTransitionCallbackEnvelope(
    int protocolVersion,
    String dispatchId,
    String tenantId,
    String executionId,
    String pipelineId,
    String contractVersion,
    String releaseVersion,
    long executionVersion,
    int stepIndex,
    int attempt,
    String transitionKey,
    String workerId,
    String entryId,
    TransitionWireResult result
) {
    public static final int CURRENT_PROTOCOL_VERSION = 1;

    public AsyncTransitionCallbackEnvelope {
        if (protocolVersion != CURRENT_PROTOCOL_VERSION) {
            throw new IllegalArgumentException(
                "Unsupported async transition callback protocolVersion: " + protocolVersion);
        }
        dispatchId = requireNonBlank(dispatchId, "dispatchId");
        tenantId = requireNonBlank(tenantId, "tenantId");
        executionId = requireNonBlank(executionId, "executionId");
        pipelineId = requireNonBlank(pipelineId, "pipelineId");
        contractVersion = requireNonBlank(contractVersion, "contractVersion");
        releaseVersion = requireNonBlank(releaseVersion, "releaseVersion");
        if (executionVersion < 0L) {
            throw new IllegalArgumentException("executionVersion must be non-negative");
        }
        if (stepIndex < 0) {
            throw new IllegalArgumentException("stepIndex must be non-negative");
        }
        if (attempt < 0) {
            throw new IllegalArgumentException("attempt must be non-negative");
        }
        transitionKey = requireNonBlank(transitionKey, "transitionKey");
        workerId = requireNonBlank(workerId, "workerId");
        entryId = requireNonBlank(entryId, "entryId");
        result = Objects.requireNonNull(result, "result must not be null");
    }

    private static String requireNonBlank(String value, String name) {
        if (Objects.requireNonNull(value, name + " must not be null").isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
