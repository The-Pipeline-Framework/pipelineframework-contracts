package org.pipelineframework.orchestrator;

import java.util.Optional;

import io.smallrye.mutiny.Uni;

/**
 * Pluggable SPI backing per-tenant windowed usage rollups and consecutive-failure auto-pause state.
 */
public interface TenantUsageStore {

    default String providerName() {
        return "in-memory";
    }

    default int priority() {
        return 0;
    }

    /**
     * Validates store configuration and resource bindings at startup.
     *
     * @return validation error message when misconfigured, or empty when ready
     */
    default Optional<String> startupValidationError() {
        return Optional.empty();
    }

    /**
     * Reads the current usage snapshot for the specified tenant and UTC usage window.
     *
     * @param tenantId tenant identifier
     * @param usageWindowKey UTC window key (e.g. {@code yyyy-MM})
     * @return current snapshot, or {@link TenantUsageSnapshot#empty(String, String)} when no usage exists yet
     */
    Uni<TenantUsageSnapshot> getWindowUsage(String tenantId, String usageWindowKey);

    /**
     * Records a single authoritative {@link StepUsageRecord}, updating window totals and
     * consecutive-failure auto-pause state.
     *
     * @param record immutable step usage record
     * @param policy active tenant budget policy (used to compute auto-pause trigger &amp; duration)
     * @return resulting usage snapshot and whether the record was newly applied
     */
    Uni<TenantUsageRecordResult> recordStepUsage(StepUsageRecord record, TenantBudgetPolicy policy);

    /**
     * Clears an active consecutive-failure auto-pause and resets the consecutive-failure streak
     * without altering recorded compute, transition, or finished-item totals.
     *
     * @param tenantId tenant identifier
     * @param usageWindowKey UTC window key
     * @param nowEpochMs current UTC epoch milliseconds
     * @return completion signal
     */
    Uni<Void> clearAutoPause(String tenantId, String usageWindowKey, long nowEpochMs);
}
