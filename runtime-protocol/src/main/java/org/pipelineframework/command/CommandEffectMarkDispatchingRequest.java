package org.pipelineframework.command;

import java.util.Optional;

/** Signed worker request to transition a PENDING attempt to DISPATCHING. */
public record CommandEffectMarkDispatchingRequest(
    String workerId,
    String entryId,
    Optional<String> requestedTenantId,
    String commandId,
    Optional<String> attemptId,
    long nowEpochMs
) {
    public CommandEffectMarkDispatchingRequest {
        workerId = CommandEffectProtocolValidation.requireCanonical(workerId, "workerId");
        entryId = CommandEffectProtocolValidation.requireCanonical(entryId, "entryId");
        requestedTenantId = CommandEffectProtocolValidation.optionalCanonical(requestedTenantId, "requestedTenantId");
        commandId = CommandEffectProtocolValidation.requireCanonical(commandId, "commandId");
        attemptId = CommandEffectProtocolValidation.optionalCanonical(attemptId, "attemptId");
        nowEpochMs = CommandEffectProtocolValidation.requireNonNegativeEpochMs(nowEpochMs);
    }
}
