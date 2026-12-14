package org.pipelineframework.orchestrator;

import java.util.Objects;

/**
 * Classified non-retryable rejection thrown when an execution or transition payload exceeds
 * the configured perimeter byte cap at ingress, outbound dispatch, or worker return.
 */
public final class TransitionPayloadTooLargeException extends IllegalArgumentException {

    private final long actualBytes;
    private final int maxBytes;
    private final String boundary;

    public TransitionPayloadTooLargeException(String boundary, long actualBytes, int maxBytes) {
        super("Transition payload at " + requireNonBlank(boundary, "boundary")
            + " exceeded maximum allowed bytes (" + actualBytes + " > " + maxBytes + ")");
        if (actualBytes < 0L) {
            throw new IllegalArgumentException("actualBytes must be non-negative");
        }
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes must be positive");
        }
        this.boundary = boundary;
        this.actualBytes = actualBytes;
        this.maxBytes = maxBytes;
    }

    public String errorCode() {
        return ControlPlaneRejectionCode.TRANSITION_PAYLOAD_TOO_LARGE;
    }

    public String boundary() {
        return boundary;
    }

    public long actualBytes() {
        return actualBytes;
    }

    public int maxBytes() {
        return maxBytes;
    }

    private static String requireNonBlank(String value, String name) {
        if (Objects.requireNonNull(value, name + " must not be null").isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
