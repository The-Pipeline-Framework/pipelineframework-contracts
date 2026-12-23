package org.pipelineframework.command;

import java.util.Objects;
import org.pipelineframework.connector.CommandRecoveryBinding;

/** Signed worker request to atomically claim PENDING -> DISPATCHING under an exact recovery binding. */
public record CommandEffectClaimDispatchRequest(
    String workerId,
    String entryId,
    CommandRecoveryBinding expected,
    long nowEpochMs
) {
    public CommandEffectClaimDispatchRequest {
        workerId = CommandEffectProtocolValidation.requireCanonical(workerId, "workerId");
        entryId = CommandEffectProtocolValidation.requireCanonical(entryId, "entryId");
        expected = Objects.requireNonNull(expected, "expected recovery binding must not be null");
        nowEpochMs = CommandEffectProtocolValidation.requireNonNegativeEpochMs(nowEpochMs);
    }
}
