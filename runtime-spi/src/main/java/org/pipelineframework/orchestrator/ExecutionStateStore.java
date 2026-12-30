package org.pipelineframework.orchestrator;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import io.smallrye.mutiny.Multi;
import io.smallrye.mutiny.Uni;
import org.pipelineframework.awaitable.AwaitUnitReleaseAcknowledgement;

/**
 * SPI for async execution state persistence.
 */
public interface ExecutionStateStore {

    /**
     * Provider name used for configuration-based selection.
     *
     * @return provider name
     */
    default String providerName() {
        return "memory";
    }

    /**
     * Provider priority used when multiple stores are available.
     * Higher numeric values have higher precedence and are selected over lower values.
     * The default {@link #priority()} implementation returns {@code 0}.
     *
     * @return provider priority
     */
    default int priority() {
        return 0;
    }

    /**
     * Validates provider readiness for queue-async orchestrator mode startup.
     *
     * <p>Return a non-empty value when the provider is selected but cannot safely operate
     * with its configured resources.</p>
     *
     * @return optional startup validation error
     */
    default Optional<String> startupValidationError() {
        throw new IllegalStateException("Execution state store '" + providerName()
            + "' must implement startupValidationError() and be rebuilt against the current runtime SPI");
    }

    /**
     * Creates a new execution or returns an existing one for the same execution key.
     *
     * @param command create command
     * @return create-or-get result
     */
    Uni<CreateExecutionResult> createOrGetExecution(ExecutionCreateCommand command);

    /** Whether strict client-key admission, atomic intent/receipt creation and read-only inquiry are supported. */
    default boolean supportsExecutionAdmission() {
        return false;
    }

    /**
     * Atomically creates a native execution and its immutable admission intent/receipt, or returns the original.
     * Client-key authority is scoped by tenant/pipeline/key, independent of Contract and Release.
     * Same-key requests with any different original intent or verified release evidence must conflict.
     * Expired/missing execution state must not erase or permit reuse of retained admission authority.
     * No emulation through legacy create-or-get or separate receipt persistence is allowed.
     */
    default Uni<ExecutionAdmissionResult> createOrGetAdmittedExecution(ExecutionAdmissionCreateCommand command) {
        return Uni.createFrom().failure(new UnsupportedOperationException(
            "ExecutionStateStore provider '" + providerName() + "' does not support strict execution admission"));
    }

    /**
     * Strong read-only lookup of an immutable admission receipt, without enqueue, cleanup or effect execution.
     * Absence means unknown, not proof of no admission or permission to redispatch/reuse the key.
     * Receipt retention is independent of execution expiry; legacy records must not acquire synthetic receipts.
     */
    default Uni<java.util.Optional<ExecutionAdmissionReceipt>> getExecutionAdmission(
        String tenantId, String pipelineId, String clientKey) {
        return Uni.createFrom().failure(new UnsupportedOperationException(
            "ExecutionStateStore provider '" + providerName() + "' does not support execution admission inquiry"));
    }

    /**
     * Fetches one execution by tenant and execution id.
     *
     * @param tenantId tenant identifier
     * @param executionId execution identifier
     * @return execution record when available
     */
    Uni<Optional<ExecutionRecord<Object, Object>>> getExecution(String tenantId, String executionId);

    /**
     * Fetches one execution by tenant and idempotency execution key.
     *
     * @param tenantId tenant identifier
     * @param executionKey execution key
     * @return execution record when available
     */
    Uni<Optional<ExecutionRecord<Object, Object>>> getExecutionByKey(String tenantId, String executionKey);

    /**
     * Fetches executions by idempotency execution key in the input order.
     *
     * <p>Stores with a native batch-read operation should override this method. The default is
     * deliberately sequential so an otherwise unsupported batch read cannot fan out an
     * unbounded number of remote requests.</p>
     *
     * @param tenantId tenant identifier
     * @param executionKeys execution keys to resolve
     * @return one optional execution per requested key, in the same order
     */
    default Uni<List<Optional<ExecutionRecord<Object, Object>>>> getExecutionsByKey(
        String tenantId,
        List<String> executionKeys
    ) {
        List<String> requestedKeys = List.copyOf(executionKeys);
        if (requestedKeys.isEmpty()) {
            return Uni.createFrom().item(List.of());
        }
        return Multi.createFrom().iterable(requestedKeys)
            .onItem().transformToUniAndConcatenate(executionKey -> getExecutionByKey(tenantId, executionKey))
            .collect().asList();
    }

    /**
     * Claims the lease and marks execution RUNNING.
     *
     * @param tenantId tenant identifier
     * @param executionId execution identifier
     * @param leaseOwner worker identifier
     * @param nowEpochMs current timestamp
     * @param leaseMs lease duration in ms
     * @return claimed execution with incremented version when claim succeeds
     */
    Uni<Optional<ExecutionRecord<Object, Object>>> claimLease(
        String tenantId,
        String executionId,
        String leaseOwner,
        long nowEpochMs,
        long leaseMs);

    /**
     * Reports whether this store can renew a live execution lease without changing its version.
     *
     * <p>Queue-async execution requires this capability so a transition cannot outlive its claim.
     * Existing providers remain source compatible but fail closed when selected for queue mode until
     * they implement {@link #renewLease(String, String, long, String, long, long)}.</p>
     *
     * @return {@code true} when live lease renewal is supported
     */
    default boolean supportsLeaseRenewal() {
        return false;
    }

    /**
     * Extends a live execution lease without changing the claimed record version.
     *
     * <p>The renewal must succeed only while the execution is still {@link ExecutionStatus#RUNNING},
     * the expected record version still matches, {@code leaseOwner} still owns an unexpired lease,
     * and the renewal wins before expiry. This
     * keeps the original optimistic-concurrency token valid for the eventual segment commit while
     * preventing another worker from reclaiming a transition that is still executing.</p>
     *
     * @param tenantId tenant identifier
     * @param executionId execution identifier
     * @param expectedVersion claimed execution record version
     * @param leaseOwner current lease owner
     * @param nowEpochMs current timestamp
     * @param leaseMs lease duration in ms
     * @return renewed execution when ownership still matches, otherwise empty
     */
    default Uni<Optional<ExecutionRecord<Object, Object>>> renewLease(
        String tenantId,
        String executionId,
        long expectedVersion,
        String leaseOwner,
        long nowEpochMs,
        long leaseMs) {
        return Uni.createFrom().failure(new UnsupportedOperationException(
            "ExecutionStateStore provider '" + providerName() + "' does not support live lease renewal"));
    }

    /**
     * Marks an execution as succeeded if expected version matches.
     *
     * @param tenantId tenant identifier
     * @param executionId execution identifier
     * @param expectedVersion expected record version
     * @param transitionKey transition idempotency key
     * @param resultPayload final payload
     * @param nowEpochMs current timestamp
     * @return updated execution when write succeeds
     */
    Uni<Optional<ExecutionRecord<Object, Object>>> markSucceeded(
        String tenantId,
        String executionId,
        long expectedVersion,
        String transitionKey,
        Object resultPayload,
        long nowEpochMs);

    /** Whether this store can fence and persist source-page advancement. */
    default boolean supportsPagedProgress() {
        return false;
    }

    /**
     * Commits one normally completed, non-exhausted page and queues its successor.
     *
     * <p>The write must match {@code expectedVersion}; the version fence makes duplicate page
     * completion harmless. The stored source input remains unchanged. Only {@code nextPage}
     * becomes the new replay start boundary.</p>
     */
    default Uni<Optional<ExecutionRecord<Object, Object>>> advancePage(
        String tenantId,
        String executionId,
        long expectedVersion,
        String transitionKey,
        PagedExecutionState nextPage,
        long nowEpochMs) {
        return Uni.createFrom().failure(new UnsupportedOperationException(
            "Execution state store '" + providerName() + "' does not support paged progress"));
    }

    /**
     * Marks an execution as durably waiting on an external await interaction.
     *
     * @param tenantId tenant identifier
     * @param executionId execution identifier
     * @param expectedVersion current execution record version for optimistic concurrency
     * @param transitionKey idempotency key for the suspend transition
     * @param awaitUnitId durable await unit id that owns the suspended boundary
     * @param awaitStepIndex index of the await step that suspended execution
     * @param nowEpochMs transition timestamp
     * @return updated waiting execution when the transition wins optimistic concurrency, otherwise empty
     */
    Uni<Optional<ExecutionRecord<Object, Object>>> markWaitingExternal(
        String tenantId,
        String executionId,
        long expectedVersion,
        String transitionKey,
        String awaitUnitId,
        int awaitStepIndex,
        long nowEpochMs);

    /**
     * Marks an execution waiting while retaining provider-validated completion for its open page.
     */
    default Uni<Optional<ExecutionRecord<Object, Object>>> markWaitingExternal(
        String tenantId,
        String executionId,
        long expectedVersion,
        String transitionKey,
        String awaitUnitId,
        int awaitStepIndex,
        Optional<PagedTransitionCompletion> pageCompletion,
        long nowEpochMs
    ) {
        Objects.requireNonNull(pageCompletion, "pageCompletion must not be null");
        if (pageCompletion.isPresent()) {
            return Uni.createFrom().failure(new UnsupportedOperationException(
                "ExecutionStateStore provider '" + providerName()
                    + "' does not retain page completion across Await suspension"));
        }
        return markWaitingExternal(
            tenantId, executionId, expectedVersion, transitionKey, awaitUnitId, awaitStepIndex, nowEpochMs);
    }

    /**
     * Strongly reads the immutable first release acknowledgement for one tenant/execution/unit.
     * It is retained independently of later parent Await units for the stored semantic horizon;
     * TTL zero preserves the existing no-expiry contract. Empty is an unobserved acknowledgement,
     * never authority to infer release from the parent's current status or to retire an admission.
     */
    Uni<Optional<AwaitUnitReleaseAcknowledgement>> getAwaitUnitReleaseAcknowledgement(
        String tenantId, String executionId, String unitId);

    /**
     * Stores a completed await payload and makes the execution due for continuation.
     * The winning normal execution CAS must atomically retain the immutable first
     * {@link AwaitUnitReleaseAcknowledgement} for this tenant/execution/unit, including
     * release pins, the released parent version, and CONTINUATION_QUEUED disposition. Duplicate release must not replace its
     * timestamp or identity. It remains queryable after the parent enters a later Await unit
     * within its semantic retention. Unsupported providers must fail closed; separate writes
     * after the parent transition do not satisfy this contract.
     *
     * <p>This method matches by {@link ExecutionStatus#WAITING_EXTERNAL} plus
     * {@code awaitUnitId}, not by expected version. Completion admission is idempotent and can race
     * with duplicate external callbacks, so stores should return empty when the execution is no longer
     * waiting for that await unit.</p>
     *
     * @param tenantId tenant identifier
     * @param executionId execution identifier
     * @param awaitUnitId durable await unit id used to match the waiting execution
     * @param nextStepIndex next pipeline step index to execute
     * @param nowEpochMs transition timestamp
     * @return updated queued execution when completion is accepted, otherwise empty
     */
    Uni<Optional<ExecutionRecord<Object, Object>>> markAwaitCompleted(
        String tenantId,
        String executionId,
        String awaitUnitId,
        int nextStepIndex,
        long nowEpochMs);

    /**
     * Replaces a waiting execution's input with itemized continuation output and queues the parent
     * at {@code nextStepIndex}. The winning normal execution CAS must atomically retain the
     * immutable first {@link AwaitUnitReleaseAcknowledgement}, with release pins and the
     * released parent version, and CONTINUATION_QUEUED disposition. The acknowledgement is
     * shared by all completions of this unit;
     * duplicate release must not rewrite it, and later Await units must not overwrite it.
     * Unsupported providers must fail closed; separately sequenced acknowledgement writes
     * do not satisfy this contract.
     *
     * <p>{@code markAwaitItemContinuationsCompleted} is an idempotent release operation for
     * itemized await continuations. Implementations should match the execution by
     * {@link ExecutionStatus#WAITING_EXTERNAL} plus the provided {@code awaitUnitId}, not by an
     * expected version, because duplicate or racing completion checks may safely retry this
     * transition. When accepted, {@code inputPayload} becomes the replacement input for the
     * resumed aggregate step and {@code nowEpochMs} is the transition timestamp.</p>
     *
     * @param tenantId tenant identifier
     * @param executionId execution identifier
     * @param awaitUnitId durable await unit id used to match the waiting execution
     * @param nextStepIndex next pipeline step index to execute
     * @param inputPayload replacement input payload for the resumed step
     * @param nowEpochMs transition timestamp
     * @return updated queued execution when completion is accepted, otherwise {@link Optional#empty()};
     *         empty results are safe to retry or treat as an already-lost idempotency race
     */
    Uni<Optional<ExecutionRecord<Object, Object>>> markAwaitItemContinuationsCompleted(
        String tenantId,
        String executionId,
        String awaitUnitId,
        int nextStepIndex,
        Object inputPayload,
        long nowEpochMs);

    /**
     * Schedules a retry if expected version matches.
     *
     * @param tenantId tenant identifier
     * @param executionId execution identifier
     * @param expectedVersion expected record version
     * @param nextAttempt next attempt number
     * @param nextDueEpochMs next due timestamp
     * @param transitionKey transition idempotency key
     * @param errorCode error code
     * @param errorMessage error message
     * @param nowEpochMs current timestamp
     * @return updated execution when write succeeds
     */
    Uni<Optional<ExecutionRecord<Object, Object>>> scheduleRetry(
        String tenantId,
        String executionId,
        long expectedVersion,
        int nextAttempt,
        long nextDueEpochMs,
        String transitionKey,
        String errorCode,
        String errorMessage,
        long nowEpochMs);

    /**
     * Records a remote transition whose caller deadline elapsed without confirming that the
     * remote worker stopped or completed. This state must not be eligible for automatic retry.
     *
     * @return the updated execution when its version still matches
     */
    Uni<Optional<ExecutionRecord<Object, Object>>> markRemoteOutcomeUnknown(
        String tenantId,
        String executionId,
        long expectedVersion,
        String transitionKey,
        String errorCode,
        String errorMessage,
        long nowEpochMs);

    /**
     * Defers an execution whose dependency invocation was denied before it started.
     *
     * <p>This transition deliberately preserves {@code attempt}; circuit deferrals are bounded by
     * their own durable lifetime policy rather than being presented as failed remote attempts.</p>
     */
    default Uni<Optional<ExecutionRecord<Object, Object>>> deferCircuit(
        String tenantId,
        String executionId,
        long expectedVersion,
        long nextDueEpochMs,
        String transitionKey,
        String circuitIdentity,
        String reason,
        String errorMessage,
        long firstCircuitDeferredAtEpochMs,
        int circuitDeferralCount,
        long nowEpochMs) {
        return Uni.createFrom().completionStage(CompletableFuture.failedFuture(
            new UnsupportedOperationException("Execution state store does not support circuit deferral")));
    }

    /**
     * Marks an execution as failed or dead-lettered if expected version matches.
     * When the winning normal execution CAS leaves WAITING_EXTERNAL with a nonblank current
     * Await unit, it must atomically retain that unit's immutable first release acknowledgement
     * with {@link org.pipelineframework.awaitable.AwaitReleaseDisposition#TERMINAL_FAILED}.
     * Non-Await failure transitions do not create an Await acknowledgement. Duplicate failure
     * or later Await units must not rewrite the retained fact; separately sequenced writes after
     * the parent CAS do not satisfy this contract.
     *
     * @param tenantId tenant identifier
     * @param executionId execution identifier
     * @param expectedVersion expected record version
     * @param finalStatus terminal status FAILED or DLQ
     * @param transitionKey transition idempotency key
     * @param errorCode error code
     * @param errorMessage error message
     * @param nowEpochMs current timestamp
     * @return updated execution when write succeeds
     */
    Uni<Optional<ExecutionRecord<Object, Object>>> markTerminalFailure(
        String tenantId,
        String executionId,
        long expectedVersion,
        ExecutionStatus finalStatus,
        String transitionKey,
        String errorCode,
        String errorMessage,
        long nowEpochMs);

    /**
     * Marks an execution terminal while retaining the pipeline step that actually failed.
     * The atomic Await unit acknowledgement obligation of the required failure operation applies.
     */
    default Uni<Optional<ExecutionRecord<Object, Object>>> markTerminalFailure(
        String tenantId,
        String executionId,
        long expectedVersion,
        ExecutionStatus finalStatus,
        String transitionKey,
        String errorCode,
        String errorMessage,
        int failedStepIndex,
        long nowEpochMs) {
        return markTerminalFailure(
            tenantId, executionId, expectedVersion, finalStatus, transitionKey,
            errorCode, errorMessage, nowEpochMs);
    }

    /**
     * Marks an execution terminal while retaining both resume and logical Command identities.
     * The atomic Await unit acknowledgement obligation of the required failure operation applies.
     */
    default Uni<Optional<ExecutionRecord<Object, Object>>> markTerminalFailure(
        String tenantId,
        String executionId,
        long expectedVersion,
        ExecutionStatus finalStatus,
        String transitionKey,
        String errorCode,
        String errorMessage,
        int failedStepIndex,
        Optional<String> failedCommandId,
        long nowEpochMs) {
        if (failedCommandId.flatMap(value -> value.isBlank() ? Optional.empty() : Optional.of(value)).isPresent()) {
            return Uni.createFrom().failure(new UnsupportedOperationException(
                "Execution state store does not preserve exact failed Command identity"));
        }
        return markTerminalFailure(
            tenantId, executionId, expectedVersion, finalStatus, transitionKey,
            errorCode, errorMessage, failedStepIndex, nowEpochMs);
    }

    /**
     * Re-queues a terminal execution for operator-controlled re-drive.
     *
     * @param tenantId tenant identifier
     * @param executionId execution identifier
     * @param expectedVersion expected record version
     * @param allowFailed whether FAILED executions can be re-driven in addition to DLQ
     * @param transitionKey operator re-drive transition marker
     * @param nowEpochMs current timestamp
     * @return updated queued execution when the transition wins optimistic concurrency
     */
    Uni<Optional<ExecutionRecord<Object, Object>>> redriveTerminalExecution(
        String tenantId,
        String executionId,
        long expectedVersion,
        boolean allowFailed,
        String transitionKey,
        long nowEpochMs);

    /**
     * Re-queues a terminal execution with an explicit redrive intent.
     *
     * <p>Stores that have not added durable intent support remain compatible with ordinary
     * {@link ExecutionRedriveIntent#REPLAY} redrives, but must fail rather than silently discard
     * deliberate Command retry intent.</p>
     */
    default Uni<Optional<ExecutionRecord<Object, Object>>> redriveTerminalExecution(
        String tenantId,
        String executionId,
        long expectedVersion,
        boolean allowFailed,
        ExecutionRedriveIntent intent,
        String transitionKey,
        long nowEpochMs) {
        if (intent == null || intent == ExecutionRedriveIntent.REPLAY) {
            return redriveTerminalExecution(
                tenantId, executionId, expectedVersion, allowFailed, transitionKey, nowEpochMs);
        }
        return Uni.createFrom().failure(new UnsupportedOperationException(
            "Execution state store does not support durable deliberate Command retry intent"));
    }

    /**
     * Re-queues a terminal execution with exact targeted-command and audit metadata.
     *
     * <p>Custom stores retain replay/retry compatibility through the older overload, while
     * intentional reissue fails closed until the store explicitly persists the authorization.</p>
     */
    default Uni<Optional<ExecutionRecord<Object, Object>>> redriveTerminalExecution(
        String tenantId,
        String executionId,
        long expectedVersion,
        boolean allowFailed,
        ExecutionRedriveIntent intent,
        Optional<String> targetCommandId,
        Optional<String> reason,
        String transitionKey,
        long nowEpochMs) {
        if (intent != ExecutionRedriveIntent.REISSUE_COMMAND
            && Optional.ofNullable(targetCommandId).orElseGet(Optional::empty).isEmpty()
            && Optional.ofNullable(reason).orElseGet(Optional::empty).isEmpty()) {
            return redriveTerminalExecution(
                tenantId, executionId, expectedVersion, allowFailed, intent, transitionKey, nowEpochMs);
        }
        return Uni.createFrom().failure(new UnsupportedOperationException(
            "Execution state store does not support durable Command reissue authorization"));
    }

    /**
     * Cancels a non-terminal execution if its expected version still matches.
     *
     * <p>Implementations must fail closed when the execution is already in a terminal business
     * outcome ({@link ExecutionStatus#SUCCEEDED}, {@link ExecutionStatus#FAILED},
     * {@link ExecutionStatus#DLQ}) or {@link ExecutionStatus#REMOTE_OUTCOME_UNKNOWN}, or when
     * {@code expectedVersion} does not match the persisted version.</p>
     *
     * @param tenantId tenant identifier
     * @param executionId execution identifier
     * @param expectedVersion expected record version for optimistic concurrency
     * @param reason normalized cancellation reason
     * @param nowEpochMs current timestamp in epoch milliseconds
     * @return updated cancelled execution when the transition wins optimistic concurrency, otherwise empty
     */
    default Uni<Optional<ExecutionRecord<Object, Object>>> cancelExecution(
        String tenantId,
        String executionId,
        long expectedVersion,
        String reason,
        long nowEpochMs
    ) {
        return Uni.createFrom().failure(new UnsupportedOperationException(
            "ExecutionStateStore provider '" + providerName() + "' does not support execution cancellation"));
    }

    /**
     * Finds executions due for dispatch.
     *
     * @param nowEpochMs current timestamp
     * @param limit max records to return
     * @return due executions
     */
    Uni<List<ExecutionRecord<Object, Object>>> findDueExecutions(long nowEpochMs, int limit);

    /**
     * Finds executions due for dispatch while skipping {@link ExecutionStatus#WAIT_RETRY} records
     * parked on any of {@code excludedWaitRetryCircuitIdentities} before applying {@code limit}.
     *
     * <p>Prevents multi-tenant head-of-line starvation when one held scope accumulates more parked
     * {@code WAIT_RETRY} executions than the sweep page size.</p>
     *
     * @param nowEpochMs current timestamp
     * @param limit max records to return
     * @param excludedWaitRetryCircuitIdentities actively held circuit identities to exclude
     * @return due executions excluding parked records for the supplied held circuit identities
     */
    default Uni<List<ExecutionRecord<Object, Object>>> findDueExecutionsExcludingCircuits(
        long nowEpochMs,
        int limit,
        java.util.Set<String> excludedWaitRetryCircuitIdentities
    ) {
        if (excludedWaitRetryCircuitIdentities == null || excludedWaitRetryCircuitIdentities.isEmpty()) {
            return findDueExecutions(nowEpochMs, limit);
        }
        return Uni.createFrom().failure(new UnsupportedOperationException(
            "ExecutionStateStore provider '" + providerName()
                + "' does not support excluding held circuit identities before limiting due executions"));
    }

    /**
     * Observes the authoritative count of executions currently leased as {@link ExecutionStatus#RUNNING}
     * within the requested tenant and/or pipeline scope.
     *
     * <p>Used by proactive maintenance drain barriers to confirm pre-hold transitions have completed
     * without relying on fixed sleeps. Providers partitioned by tenant should query within
     * {@code tenantId} rather than scanning unrelated tenants.</p>
     *
     * @param tenantId optional tenant scope filter
     * @param pipelineId optional pipeline scope filter
     * @param nowEpochMs caller-supplied observation timestamp in epoch milliseconds
     * @return authoritative in-flight lease observation
     */
    default Uni<InFlightExecutionObservation> observeInFlightExecutions(
        Optional<String> tenantId,
        Optional<String> pipelineId,
        long nowEpochMs
    ) {
        return Uni.createFrom().failure(new UnsupportedOperationException(
            "ExecutionStateStore provider '" + providerName() + "' does not support in-flight execution observation"));
    }
}
