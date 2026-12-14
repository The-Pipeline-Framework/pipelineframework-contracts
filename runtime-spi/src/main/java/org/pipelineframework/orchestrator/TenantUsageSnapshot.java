package org.pipelineframework.orchestrator;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * Aggregated per-tenant usage counters and consecutive-failure pause state for a single usage window.
 */
public record TenantUsageSnapshot(
    String tenantId,
    String usageWindowKey,
    long workerWallMs,
    long workerMbMs,
    long transitions,
    long finishedItems,
    int consecutiveFailures,
    OptionalLong autoPausedUntilEpochMs,
    long updatedAtEpochMs
) {
    public TenantUsageSnapshot {
        if (Objects.requireNonNull(tenantId, "tenantId must not be null").isBlank()) {
            throw new IllegalArgumentException("tenantId must not be blank");
        }
        if (Objects.requireNonNull(usageWindowKey, "usageWindowKey must not be null").isBlank()) {
            throw new IllegalArgumentException("usageWindowKey must not be blank");
        }
        if (workerWallMs < 0L) {
            throw new IllegalArgumentException("workerWallMs must be non-negative");
        }
        if (workerMbMs < 0L) {
            throw new IllegalArgumentException("workerMbMs must be non-negative");
        }
        if (transitions < 0L) {
            throw new IllegalArgumentException("transitions must be non-negative");
        }
        if (finishedItems < 0L) {
            throw new IllegalArgumentException("finishedItems must be non-negative");
        }
        if (consecutiveFailures < 0) {
            throw new IllegalArgumentException("consecutiveFailures must be non-negative");
        }
        autoPausedUntilEpochMs = Objects.requireNonNull(
            autoPausedUntilEpochMs, "autoPausedUntilEpochMs must not be null");
        if (autoPausedUntilEpochMs.isPresent() && autoPausedUntilEpochMs.getAsLong() < 0L) {
            throw new IllegalArgumentException("autoPausedUntilEpochMs must be non-negative when present");
        }
        if (updatedAtEpochMs < 0L) {
            throw new IllegalArgumentException("updatedAtEpochMs must be non-negative");
        }
    }

    /**
     * Creates an empty snapshot with zero counters for a tenant and window.
     *
     * @param tenantId tenant identifier
     * @param usageWindowKey UTC window key
     * @return zeroed usage snapshot
     */
    public static TenantUsageSnapshot empty(String tenantId, String usageWindowKey) {
        return new TenantUsageSnapshot(tenantId, usageWindowKey, 0L, 0L, 0L, 0L, 0, OptionalLong.empty(), 0L);
    }

    /**
     * Evaluates deterministic windowed compute, item, transition, and auto-pause admission ceilings
     * against the given policy.
     *
     * @param policy active tenant budget policy
     * @param nowEpochMs current Coordinator UTC epoch milliseconds
     * @return canonical {@link ControlPlaneRejectionCode} when admission must be denied, otherwise empty
     */
    public Optional<String> evaluateAdmissionRejection(TenantBudgetPolicy policy, long nowEpochMs) {
        Objects.requireNonNull(policy, "policy must not be null");
        if (policy.admissionState() == TenantAdmissionState.PAUSED) {
            return Optional.of(ControlPlaneRejectionCode.TENANT_EXECUTION_PAUSED);
        }
        if (policy.admissionState() == TenantAdmissionState.THROTTLED_BUDGET_EXCEEDED) {
            return Optional.of(ControlPlaneRejectionCode.THROTTLED_BUDGET_EXCEEDED);
        }
        if (autoPausedUntilEpochMs.isPresent() && nowEpochMs < autoPausedUntilEpochMs.getAsLong()) {
            return Optional.of(ControlPlaneRejectionCode.TENANT_CONSECUTIVE_FAILURE_PAUSED);
        }
        if (policy.maxWindowWorkerWallMs().isPresent()
            && workerWallMs >= policy.maxWindowWorkerWallMs().getAsLong()) {
            return Optional.of(ControlPlaneRejectionCode.THROTTLED_BUDGET_EXCEEDED);
        }
        if (policy.maxWindowWorkerMbMs().isPresent()
            && workerMbMs >= policy.maxWindowWorkerMbMs().getAsLong()) {
            return Optional.of(ControlPlaneRejectionCode.THROTTLED_BUDGET_EXCEEDED);
        }
        if (policy.maxWindowFinishedItems().isPresent()
            && finishedItems >= policy.maxWindowFinishedItems().getAsLong()) {
            return Optional.of(ControlPlaneRejectionCode.THROTTLED_BUDGET_EXCEEDED);
        }
        if (policy.maxWindowTransitions().isPresent()
            && transitions >= policy.maxWindowTransitions().getAsLong()) {
            return Optional.of(ControlPlaneRejectionCode.THROTTLED_BUDGET_EXCEEDED);
        }
        return Optional.empty();
    }
}
