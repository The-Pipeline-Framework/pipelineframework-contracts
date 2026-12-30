package org.pipelineframework.runtime.core.resilience;

/**
 * Raised when a proactive maintenance hold mutation conflicts with another active hold identity.
 */
public final class SharedCircuitHoldConflictException extends IllegalStateException {

    public SharedCircuitHoldConflictException(String message) {
        super(message);
    }
}
