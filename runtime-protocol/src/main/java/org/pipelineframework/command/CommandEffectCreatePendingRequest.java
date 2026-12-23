package org.pipelineframework.command;

import java.util.Optional;
import org.pipelineframework.connector.CommandRecoveryBinding;

/** Signed worker request to create the initial PENDING Command effect reservation (revision 0). */
public record CommandEffectCreatePendingRequest(
    String workerId,
    String entryId,
    Optional<String> requestedTenantId,
    String executionId,
    String stepId,
    String command,
    String commandId,
    String occurrenceId,
    String attemptId,
    String inputDeclaredType,
    String outputDeclaredType,
    Optional<CommandEffectTypedValue> input,
    Optional<CommandRecoveryBinding> recoveryBinding,
    long nowEpochMs
) {
    public CommandEffectCreatePendingRequest {
        workerId = CommandEffectProtocolValidation.requireCanonical(workerId, "workerId");
        entryId = CommandEffectProtocolValidation.requireCanonical(entryId, "entryId");
        requestedTenantId = CommandEffectProtocolValidation.optionalCanonical(requestedTenantId, "requestedTenantId");
        executionId = CommandEffectProtocolValidation.requireCanonical(executionId, "executionId");
        stepId = CommandEffectProtocolValidation.requireCanonical(stepId, "stepId");
        command = CommandEffectProtocolValidation.requireCanonical(command, "command");
        commandId = CommandEffectProtocolValidation.requireCanonical(commandId, "commandId");
        occurrenceId = CommandEffectProtocolValidation.requireCanonical(occurrenceId, "occurrenceId");
        attemptId = CommandEffectProtocolValidation.requireCanonical(attemptId, "attemptId");
        inputDeclaredType = CommandEffectProtocolValidation.requireCanonical(inputDeclaredType, "inputDeclaredType");
        outputDeclaredType = CommandEffectProtocolValidation.requireCanonical(outputDeclaredType, "outputDeclaredType");
        input = input == null ? Optional.empty() : input;
        recoveryBinding = recoveryBinding == null ? Optional.empty() : recoveryBinding;
        nowEpochMs = CommandEffectProtocolValidation.requireNonNegativeEpochMs(nowEpochMs);
    }
}
