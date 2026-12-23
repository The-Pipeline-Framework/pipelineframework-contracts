package org.pipelineframework.command;

import java.util.EnumSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Signed worker request to record a non-success Command outcome (FAILED_RETRYABLE, DLQ, AMBIGUOUS, USER_ACTION_REQUIRED, FAILED). */
public record CommandEffectMarkOutcomeRequest(
    String workerId,
    String entryId,
    Optional<String> requestedTenantId,
    String commandId,
    Optional<String> attemptId,
    CommandEffectStatus status,
    Optional<String> errorClass,
    Optional<String> errorMessage,
    Optional<CommandOutcomeSnapshot> outcome,
    long nowEpochMs
) {
    private static final Set<CommandEffectStatus> ALLOWED_STATUSES = EnumSet.of(
        CommandEffectStatus.FAILED_RETRYABLE,
        CommandEffectStatus.AMBIGUOUS,
        CommandEffectStatus.USER_ACTION_REQUIRED,
        CommandEffectStatus.DLQ,
        CommandEffectStatus.FAILED);

    public CommandEffectMarkOutcomeRequest {
        workerId = CommandEffectProtocolValidation.requireCanonical(workerId, "workerId");
        entryId = CommandEffectProtocolValidation.requireCanonical(entryId, "entryId");
        requestedTenantId = CommandEffectProtocolValidation.optionalCanonical(requestedTenantId, "requestedTenantId");
        commandId = CommandEffectProtocolValidation.requireCanonical(commandId, "commandId");
        attemptId = CommandEffectProtocolValidation.optionalCanonical(attemptId, "attemptId");
        status = Objects.requireNonNull(status, "status must not be null");
        if (!ALLOWED_STATUSES.contains(status)) {
            throw new IllegalArgumentException("Unsupported non-success Command effect status: " + status);
        }
        errorClass = CommandEffectProtocolValidation.optionalNonBlank(errorClass, "errorClass");
        errorMessage = errorMessage == null ? Optional.empty() : errorMessage;
        outcome = outcome == null ? Optional.empty() : outcome;
        nowEpochMs = CommandEffectProtocolValidation.requireNonNegativeEpochMs(nowEpochMs);
    }
}
