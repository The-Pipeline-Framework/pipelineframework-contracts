package org.pipelineframework.orchestrator;

import org.pipelineframework.orchestrator.release.PipelineContractDescriptor;
import java.util.Optional;
/**
 * Durable execution state record used by async orchestration.
 */
public record ExecutionRecord<I, R>(
    String tenantId,
    String executionId,
    String executionKey,
    String pipelineId,
    String contractVersion,
    String releaseVersion,
    ExecutionResultShape resultShape,
    ExecutionStatus status,
    long version,
    int currentStepIndex,
    int attempt,
    String leaseOwner,
    long leaseExpiresEpochMs,
    long nextDueEpochMs,
    String lastTransitionKey,
    I inputPayload,
    String awaitUnitId,
    R resultPayload,
    String errorCode,
    String errorMessage,
    long createdAtEpochMs,
    long updatedAtEpochMs,
    long ttlEpochS,
    long firstCircuitDeferredAtEpochMs,
    int circuitDeferralCount,
    String circuitIdentity,
    ExecutionRedriveIntent redriveIntent,
    int failedStepIndex,
    Optional<String> failedCommandId,
    Optional<String> redriveTargetCommandId,
    Optional<String> redriveReason,
    Optional<PagedExecutionState> pagingState,
    Optional<String> awaitOccurrenceCause,
    Optional<ExecutionDispatchPin> dispatchPin,
    int executedTransitions
) {
    /** Compatibility constructor for records predating per-execution transition counts. */
    public ExecutionRecord(
        String tenantId, String executionId, String executionKey, String pipelineId,
        String contractVersion, String releaseVersion, ExecutionResultShape resultShape,
        ExecutionStatus status, long version, int currentStepIndex, int attempt,
        String leaseOwner, long leaseExpiresEpochMs, long nextDueEpochMs,
        String lastTransitionKey, I inputPayload, String awaitUnitId, R resultPayload,
        String errorCode, String errorMessage, long createdAtEpochMs, long updatedAtEpochMs,
        long ttlEpochS, long firstCircuitDeferredAtEpochMs, int circuitDeferralCount,
        String circuitIdentity, ExecutionRedriveIntent redriveIntent, int failedStepIndex,
        Optional<String> failedCommandId, Optional<String> redriveTargetCommandId,
        Optional<String> redriveReason, Optional<PagedExecutionState> pagingState,
        Optional<String> awaitOccurrenceCause, Optional<ExecutionDispatchPin> dispatchPin
    ) {
        this(tenantId, executionId, executionKey, pipelineId, contractVersion, releaseVersion, resultShape,
            status, version, currentStepIndex, attempt, leaseOwner, leaseExpiresEpochMs, nextDueEpochMs,
            lastTransitionKey, inputPayload, awaitUnitId, resultPayload, errorCode, errorMessage,
            createdAtEpochMs, updatedAtEpochMs, ttlEpochS, firstCircuitDeferredAtEpochMs, circuitDeferralCount,
            circuitIdentity, redriveIntent, failedStepIndex, failedCommandId, redriveTargetCommandId,
            redriveReason, pagingState, awaitOccurrenceCause, dispatchPin, 0);
    }

    /** Compatibility constructor for records predating retained dispatch selection. */
    public ExecutionRecord(
        String tenantId, String executionId, String executionKey, String pipelineId,
        String contractVersion, String releaseVersion, ExecutionResultShape resultShape,
        ExecutionStatus status, long version, int currentStepIndex, int attempt,
        String leaseOwner, long leaseExpiresEpochMs, long nextDueEpochMs,
        String lastTransitionKey, I inputPayload, String awaitUnitId, R resultPayload,
        String errorCode, String errorMessage, long createdAtEpochMs, long updatedAtEpochMs,
        long ttlEpochS, long firstCircuitDeferredAtEpochMs, int circuitDeferralCount,
        String circuitIdentity, ExecutionRedriveIntent redriveIntent, int failedStepIndex,
        Optional<String> failedCommandId, Optional<String> redriveTargetCommandId,
        Optional<String> redriveReason, Optional<PagedExecutionState> pagingState, Optional<String> awaitOccurrenceCause
    ) {
        this(tenantId, executionId, executionKey, pipelineId, contractVersion, releaseVersion, resultShape,
            status, version, currentStepIndex, attempt, leaseOwner, leaseExpiresEpochMs, nextDueEpochMs,
            lastTransitionKey, inputPayload, awaitUnitId, resultPayload, errorCode, errorMessage,
            createdAtEpochMs, updatedAtEpochMs, ttlEpochS, firstCircuitDeferredAtEpochMs, circuitDeferralCount,
            circuitIdentity, redriveIntent, failedStepIndex, failedCommandId, redriveTargetCommandId,
            redriveReason, pagingState, awaitOccurrenceCause, Optional.empty());
    }

    /** Compatibility constructor for records predating Await occurrence fencing. */
    public ExecutionRecord(
        String tenantId, String executionId, String executionKey, String pipelineId,
        String contractVersion, String releaseVersion, ExecutionResultShape resultShape,
        ExecutionStatus status, long version, int currentStepIndex, int attempt,
        String leaseOwner, long leaseExpiresEpochMs, long nextDueEpochMs,
        String lastTransitionKey, I inputPayload, String awaitUnitId, R resultPayload,
        String errorCode, String errorMessage, long createdAtEpochMs, long updatedAtEpochMs,
        long ttlEpochS, long firstCircuitDeferredAtEpochMs, int circuitDeferralCount,
        String circuitIdentity, ExecutionRedriveIntent redriveIntent, int failedStepIndex,
        Optional<String> failedCommandId, Optional<String> redriveTargetCommandId,
        Optional<String> redriveReason, Optional<PagedExecutionState> pagingState
    ) {
        this(tenantId, executionId, executionKey, pipelineId, contractVersion, releaseVersion,
            resultShape, status, version, currentStepIndex, attempt, leaseOwner,
            leaseExpiresEpochMs, nextDueEpochMs, lastTransitionKey, inputPayload, awaitUnitId,
            resultPayload, errorCode, errorMessage, createdAtEpochMs, updatedAtEpochMs, ttlEpochS,
            firstCircuitDeferredAtEpochMs, circuitDeferralCount, circuitIdentity, redriveIntent,
            failedStepIndex, failedCommandId, redriveTargetCommandId, redriveReason, pagingState,
            Optional.empty());
    }
    public ExecutionRecord(
        String tenantId, String executionId, String executionKey, String pipelineId,
        String contractVersion, String releaseVersion, ExecutionResultShape resultShape,
        ExecutionStatus status, long version, int currentStepIndex, int attempt,
        String leaseOwner, long leaseExpiresEpochMs, long nextDueEpochMs,
        String lastTransitionKey, I inputPayload, String awaitUnitId, R resultPayload,
        String errorCode, String errorMessage, long createdAtEpochMs, long updatedAtEpochMs,
        long ttlEpochS, long firstCircuitDeferredAtEpochMs, int circuitDeferralCount,
        String circuitIdentity, ExecutionRedriveIntent redriveIntent, int failedStepIndex,
        Optional<String> failedCommandId, Optional<String> redriveTargetCommandId,
        Optional<String> redriveReason
    ) {
        this(tenantId, executionId, executionKey, pipelineId, contractVersion, releaseVersion,
            resultShape, status, version, currentStepIndex, attempt, leaseOwner,
            leaseExpiresEpochMs, nextDueEpochMs, lastTransitionKey, inputPayload, awaitUnitId,
            resultPayload, errorCode, errorMessage, createdAtEpochMs, updatedAtEpochMs, ttlEpochS,
            firstCircuitDeferredAtEpochMs, circuitDeferralCount, circuitIdentity, redriveIntent,
            failedStepIndex, failedCommandId, redriveTargetCommandId, redriveReason, Optional.empty());
    }

    public ExecutionRecord {
        if (executedTransitions < 0) {
            throw new IllegalArgumentException("executedTransitions must be non-negative");
        }
        dispatchPin = java.util.Objects.requireNonNullElse(dispatchPin, Optional.empty());
        redriveIntent = redriveIntent == null ? ExecutionRedriveIntent.REPLAY : redriveIntent;
        failedCommandId = Optional.ofNullable(failedCommandId).orElseGet(Optional::empty);
        redriveTargetCommandId = Optional.ofNullable(redriveTargetCommandId).orElseGet(Optional::empty);
        redriveReason = Optional.ofNullable(redriveReason).orElseGet(Optional::empty);
        pagingState = Optional.ofNullable(pagingState).orElseGet(Optional::empty);
        awaitOccurrenceCause = Optional.ofNullable(awaitOccurrenceCause).orElseGet(Optional::empty);
        awaitOccurrenceCause.ifPresent(value -> {
            if (value.isBlank()) {
                throw new IllegalArgumentException("Await occurrence cause must not be blank");
            }
        });
        if (redriveIntent == ExecutionRedriveIntent.RETRY_FAILED_COMMAND) {
            if (failedStepIndex < 0) {
                throw new IllegalArgumentException(
                    "deliberate Command retry requires a retained failed root step");
            }
            if (failedCommandId.filter(value -> !value.isBlank()).isEmpty()) {
                throw new IllegalArgumentException(
                    "deliberate Command retry requires the exact failed logical Command identity");
            }
        }
        if (redriveIntent == ExecutionRedriveIntent.REISSUE_COMMAND) {
            if (redriveTargetCommandId.filter(value -> !value.isBlank()).isEmpty()) {
                throw new IllegalArgumentException(
                    "Command reissue requires the exact logical Command identity");
            }
            if (redriveReason.filter(value -> !value.isBlank()).isEmpty()) {
                throw new IllegalArgumentException("Command reissue requires a nonblank audit reason");
            }
        }
    }

    /** Compatibility constructor for records created before reissue target and audit metadata existed. */
    public ExecutionRecord(
        String tenantId,
        String executionId,
        String executionKey,
        String pipelineId,
        String contractVersion,
        String releaseVersion,
        ExecutionResultShape resultShape,
        ExecutionStatus status,
        long version,
        int currentStepIndex,
        int attempt,
        String leaseOwner,
        long leaseExpiresEpochMs,
        long nextDueEpochMs,
        String lastTransitionKey,
        I inputPayload,
        String awaitUnitId,
        R resultPayload,
        String errorCode,
        String errorMessage,
        long createdAtEpochMs,
        long updatedAtEpochMs,
        long ttlEpochS,
        long firstCircuitDeferredAtEpochMs,
        int circuitDeferralCount,
        String circuitIdentity,
        ExecutionRedriveIntent redriveIntent,
        int failedStepIndex,
        Optional<String> failedCommandId
    ) {
        this(tenantId, executionId, executionKey, pipelineId, contractVersion, releaseVersion,
            resultShape, status, version, currentStepIndex, attempt, leaseOwner,
            leaseExpiresEpochMs, nextDueEpochMs, lastTransitionKey, inputPayload, awaitUnitId,
            resultPayload, errorCode, errorMessage, createdAtEpochMs, updatedAtEpochMs, ttlEpochS,
            firstCircuitDeferredAtEpochMs, circuitDeferralCount, circuitIdentity, redriveIntent,
            failedStepIndex, failedCommandId, Optional.empty(), Optional.empty());
    }

    /** Compatibility constructor for records created before exact failed Command identity was retained. */
    public ExecutionRecord(
        String tenantId,
        String executionId,
        String executionKey,
        String pipelineId,
        String contractVersion,
        String releaseVersion,
        ExecutionResultShape resultShape,
        ExecutionStatus status,
        long version,
        int currentStepIndex,
        int attempt,
        String leaseOwner,
        long leaseExpiresEpochMs,
        long nextDueEpochMs,
        String lastTransitionKey,
        I inputPayload,
        String awaitUnitId,
        R resultPayload,
        String errorCode,
        String errorMessage,
        long createdAtEpochMs,
        long updatedAtEpochMs,
        long ttlEpochS,
        long firstCircuitDeferredAtEpochMs,
        int circuitDeferralCount,
        String circuitIdentity,
        ExecutionRedriveIntent redriveIntent,
        int failedStepIndex
    ) {
        this(tenantId, executionId, executionKey, pipelineId, contractVersion, releaseVersion,
            resultShape, status, version, currentStepIndex, attempt, leaseOwner,
            leaseExpiresEpochMs, nextDueEpochMs, lastTransitionKey, inputPayload, awaitUnitId,
            resultPayload, errorCode, errorMessage, createdAtEpochMs, updatedAtEpochMs, ttlEpochS,
            firstCircuitDeferredAtEpochMs, circuitDeferralCount, circuitIdentity, redriveIntent,
            failedStepIndex, Optional.empty());
    }

    /** Compatibility constructor for records persisted before explicit redrive intent existed. */
    public ExecutionRecord(
        String tenantId,
        String executionId,
        String executionKey,
        String pipelineId,
        String contractVersion,
        String releaseVersion,
        ExecutionResultShape resultShape,
        ExecutionStatus status,
        long version,
        int currentStepIndex,
        int attempt,
        String leaseOwner,
        long leaseExpiresEpochMs,
        long nextDueEpochMs,
        String lastTransitionKey,
        I inputPayload,
        String awaitUnitId,
        R resultPayload,
        String errorCode,
        String errorMessage,
        long createdAtEpochMs,
        long updatedAtEpochMs,
        long ttlEpochS,
        long firstCircuitDeferredAtEpochMs,
        int circuitDeferralCount,
        String circuitIdentity
    ) {
        this(tenantId, executionId, executionKey, pipelineId, contractVersion, releaseVersion, resultShape,
            status, version, currentStepIndex, attempt, leaseOwner, leaseExpiresEpochMs, nextDueEpochMs,
            lastTransitionKey, inputPayload, awaitUnitId, resultPayload, errorCode, errorMessage,
            createdAtEpochMs, updatedAtEpochMs, ttlEpochS, firstCircuitDeferredAtEpochMs,
            circuitDeferralCount, circuitIdentity, ExecutionRedriveIntent.REPLAY, -1, Optional.empty());
    }

    /** Compatibility constructor for records persisted before circuit deferral metadata existed. */
    public ExecutionRecord(
        String tenantId,
        String executionId,
        String executionKey,
        String pipelineId,
        String contractVersion,
        String releaseVersion,
        ExecutionResultShape resultShape,
        ExecutionStatus status,
        long version,
        int currentStepIndex,
        int attempt,
        String leaseOwner,
        long leaseExpiresEpochMs,
        long nextDueEpochMs,
        String lastTransitionKey,
        I inputPayload,
        String awaitUnitId,
        R resultPayload,
        String errorCode,
        String errorMessage,
        long createdAtEpochMs,
        long updatedAtEpochMs,
        long ttlEpochS,
        Optional<PagedExecutionState> pagingState
    ) {
        this(tenantId, executionId, executionKey, pipelineId, contractVersion, releaseVersion, resultShape,
            status, version, currentStepIndex, attempt, leaseOwner, leaseExpiresEpochMs, nextDueEpochMs,
            lastTransitionKey, inputPayload, awaitUnitId, resultPayload, errorCode, errorMessage,
            createdAtEpochMs, updatedAtEpochMs, ttlEpochS, 0L, 0, "",
            ExecutionRedriveIntent.REPLAY, -1, Optional.empty(), Optional.empty(), Optional.empty(), pagingState);
    }

    /** Compatibility constructor for records persisted before circuit deferral metadata existed. */
    public ExecutionRecord(
        String tenantId,
        String executionId,
        String executionKey,
        String pipelineId,
        String contractVersion,
        String releaseVersion,
        ExecutionResultShape resultShape,
        ExecutionStatus status,
        long version,
        int currentStepIndex,
        int attempt,
        String leaseOwner,
        long leaseExpiresEpochMs,
        long nextDueEpochMs,
        String lastTransitionKey,
        I inputPayload,
        String awaitUnitId,
        R resultPayload,
        String errorCode,
        String errorMessage,
        long createdAtEpochMs,
        long updatedAtEpochMs,
        long ttlEpochS
    ) {
        this(tenantId, executionId, executionKey, pipelineId, contractVersion, releaseVersion, resultShape,
            status, version, currentStepIndex, attempt, leaseOwner, leaseExpiresEpochMs, nextDueEpochMs,
            lastTransitionKey, inputPayload, awaitUnitId, resultPayload, errorCode, errorMessage,
            createdAtEpochMs, updatedAtEpochMs, ttlEpochS, 0L, 0, "");
    }
    public ExecutionRecord(
        String tenantId,
        String executionId,
        String executionKey,
        String pipelineId,
        String releaseVersion,
        ExecutionResultShape resultShape,
        ExecutionStatus status,
        long version,
        int currentStepIndex,
        int attempt,
        String leaseOwner,
        long leaseExpiresEpochMs,
        long nextDueEpochMs,
        String lastTransitionKey,
        I inputPayload,
        String awaitUnitId,
        R resultPayload,
        String errorCode,
        String errorMessage,
        long createdAtEpochMs,
        long updatedAtEpochMs,
        long ttlEpochS
    ) {
        this(
            tenantId,
            executionId,
            executionKey,
            pipelineId,
            PipelineContractDescriptor.DEFAULT_CONTRACT_VERSION,
            releaseVersion,
            resultShape,
            status,
            version,
            currentStepIndex,
            attempt,
            leaseOwner,
            leaseExpiresEpochMs,
            nextDueEpochMs,
            lastTransitionKey,
            inputPayload,
            awaitUnitId,
            resultPayload,
            errorCode,
            errorMessage,
            createdAtEpochMs,
            updatedAtEpochMs,
            ttlEpochS);
    }

    public ExecutionRecord(
        String tenantId,
        String executionId,
        String executionKey,
        ExecutionResultShape resultShape,
        ExecutionStatus status,
        long version,
        int currentStepIndex,
        int attempt,
        String leaseOwner,
        long leaseExpiresEpochMs,
        long nextDueEpochMs,
        String lastTransitionKey,
        I inputPayload,
        String awaitUnitId,
        R resultPayload,
        String errorCode,
        String errorMessage,
        long createdAtEpochMs,
        long updatedAtEpochMs,
        long ttlEpochS
    ) {
        this(
            tenantId,
            executionId,
            executionKey,
            PipelineContractDescriptor.DEFAULT_PIPELINE_ID,
            PipelineContractDescriptor.DEFAULT_CONTRACT_VERSION,
            PipelineContractDescriptor.DEFAULT_CONTRACT_VERSION,
            resultShape,
            status,
            version,
            currentStepIndex,
            attempt,
            leaseOwner,
            leaseExpiresEpochMs,
            nextDueEpochMs,
            lastTransitionKey,
            inputPayload,
            awaitUnitId,
            resultPayload,
            errorCode,
            errorMessage,
            createdAtEpochMs,
            updatedAtEpochMs,
            ttlEpochS);
    }

    /**
     * Returns a copy with a new status and timestamp.
     *
     * @param newStatus status to apply
     * @param nowEpochMs update timestamp
     * @return updated record
     */
    public ExecutionRecord<I, R> withStatus(ExecutionStatus newStatus, long nowEpochMs) {
        return new ExecutionRecord<>(
            tenantId,
            executionId,
            executionKey,
            pipelineId,
            contractVersion,
            releaseVersion,
            resultShape,
            newStatus,
            version,
            currentStepIndex,
            attempt,
            leaseOwner,
            leaseExpiresEpochMs,
            nextDueEpochMs,
            lastTransitionKey,
            inputPayload,
            awaitUnitId,
            resultPayload,
            errorCode,
            errorMessage,
            createdAtEpochMs,
            nowEpochMs,
            ttlEpochS,
            firstCircuitDeferredAtEpochMs,
            circuitDeferralCount,
            circuitIdentity,
            redriveIntent,
            failedStepIndex,
            failedCommandId,
            redriveTargetCommandId,
            redriveReason,
            pagingState,
            awaitOccurrenceCause, dispatchPin, executedTransitions);
    }

    public ExecutionRecord<I, R> withAwaitOccurrenceCause(Optional<String> cause) {
        return new ExecutionRecord<>(tenantId, executionId, executionKey, pipelineId, contractVersion,
            releaseVersion, resultShape, status, version, currentStepIndex, attempt, leaseOwner,
            leaseExpiresEpochMs, nextDueEpochMs, lastTransitionKey, inputPayload, awaitUnitId,
            resultPayload, errorCode, errorMessage, createdAtEpochMs, updatedAtEpochMs, ttlEpochS,
            firstCircuitDeferredAtEpochMs, circuitDeferralCount, circuitIdentity, redriveIntent,
            failedStepIndex, failedCommandId, redriveTargetCommandId, redriveReason, pagingState, cause,
            dispatchPin, executedTransitions);
    }

    public ExecutionRecord<I, R> withExecutedTransitions(int newExecutedTransitions) {
        return new ExecutionRecord<>(tenantId, executionId, executionKey, pipelineId, contractVersion,
            releaseVersion, resultShape, status, version, currentStepIndex, attempt, leaseOwner,
            leaseExpiresEpochMs, nextDueEpochMs, lastTransitionKey, inputPayload, awaitUnitId,
            resultPayload, errorCode, errorMessage, createdAtEpochMs, updatedAtEpochMs, ttlEpochS,
            firstCircuitDeferredAtEpochMs, circuitDeferralCount, circuitIdentity, redriveIntent,
            failedStepIndex, failedCommandId, redriveTargetCommandId, redriveReason, pagingState,
            awaitOccurrenceCause, dispatchPin, newExecutedTransitions);
    }
}
