package org.pipelineframework.orchestrator;

import java.util.Objects;

/**
 * Signed asynchronous transition dispatch envelope delivered from a Coordinator to a remote worker
 * (for example via asynchronous AWS Lambda {@code Invoke(EVENT)}) so the Coordinator can release its
 * invocation immediately and receive the transition result via a signed callback.
 */
public record AsyncTransitionDispatchEnvelope(
    int protocolVersion,
    String dispatchId,
    String callbackUrl,
    String workerId,
    String entryId,
    long dispatchedAtEpochMs,
    long deadlineEpochMs,
    String timestamp,
    String nonce,
    String signature,
    TransitionCommandEnvelope command
) {
    public static final int CURRENT_PROTOCOL_VERSION = 1;

    public AsyncTransitionDispatchEnvelope {
        if (protocolVersion != CURRENT_PROTOCOL_VERSION) {
            throw new IllegalArgumentException(
                "Unsupported async transition dispatch protocolVersion: " + protocolVersion);
        }
        dispatchId = requireNonBlank(dispatchId, "dispatchId");
        callbackUrl = requireNonBlank(callbackUrl, "callbackUrl");
        workerId = requireNonBlank(workerId, "workerId");
        entryId = requireNonBlank(entryId, "entryId");
        if (dispatchedAtEpochMs < 0L) {
            throw new IllegalArgumentException("dispatchedAtEpochMs must be non-negative");
        }
        if (deadlineEpochMs <= dispatchedAtEpochMs) {
            throw new IllegalArgumentException("deadlineEpochMs must be greater than dispatchedAtEpochMs");
        }
        timestamp = requireNonBlank(timestamp, "timestamp");
        nonce = requireNonBlank(nonce, "nonce");
        signature = requireNonBlank(signature, "signature");
        command = Objects.requireNonNull(command, "command must not be null");
    }

    private static String requireNonBlank(String value, String name) {
        if (Objects.requireNonNull(value, name + " must not be null").isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
