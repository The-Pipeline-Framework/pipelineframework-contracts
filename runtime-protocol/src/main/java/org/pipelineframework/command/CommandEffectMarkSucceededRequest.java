package org.pipelineframework.command;

import java.util.Optional;

/** Signed worker request to record a SUCCEEDED Command effect outcome. */
public record CommandEffectMarkSucceededRequest(
    String workerId,
    String entryId,
    Optional<String> requestedTenantId,
    String commandId,
    Optional<String> attemptId,
    Optional<CommandEffectTypedValue> output,
    Optional<CommandOutcomeSnapshot> outcome,
    long nowEpochMs
) {
    public CommandEffectMarkSucceededRequest {
        workerId = CommandEffectProtocolValidation.requireCanonical(workerId, "workerId");
        entryId = CommandEffectProtocolValidation.requireCanonical(entryId, "entryId");
        requestedTenantId = CommandEffectProtocolValidation.optionalCanonical(requestedTenantId, "requestedTenantId");
        commandId = CommandEffectProtocolValidation.requireCanonical(commandId, "commandId");
        attemptId = CommandEffectProtocolValidation.optionalCanonical(attemptId, "attemptId");
        output = output == null ? Optional.empty() : output;
        outcome = outcome == null ? Optional.empty() : outcome;
        nowEpochMs = CommandEffectProtocolValidation.requireNonNegativeEpochMs(nowEpochMs);
    }
}
