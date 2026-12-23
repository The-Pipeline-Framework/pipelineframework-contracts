package org.pipelineframework.command;

import java.util.Optional;

/** Signed worker request to read the latest durable Command effect record by commandId. */
public record CommandEffectFindRequest(
    String workerId,
    String entryId,
    Optional<String> requestedTenantId,
    String commandId
) {
    public CommandEffectFindRequest {
        workerId = CommandEffectProtocolValidation.requireCanonical(workerId, "workerId");
        entryId = CommandEffectProtocolValidation.requireCanonical(entryId, "entryId");
        requestedTenantId = CommandEffectProtocolValidation.optionalCanonical(requestedTenantId, "requestedTenantId");
        commandId = CommandEffectProtocolValidation.requireCanonical(commandId, "commandId");
    }
}
