package org.pipelineframework.orchestrator;

import java.util.Objects;

/**
 * Result of recording one {@link StepUsageRecord} into a {@link TenantUsageStore}.
 *
 * @param applied true when this record updated usage totals (false when deduplicated as an already-recorded idempotencyKey)
 * @param snapshot resulting window usage snapshot
 * @param autoPauseTriggered true when this failure crossed {@code maxConsecutiveFailures} and activated auto-pause
 */
public record TenantUsageRecordResult(
    boolean applied,
    TenantUsageSnapshot snapshot,
    boolean autoPauseTriggered
) {
    public TenantUsageRecordResult {
        snapshot = Objects.requireNonNull(snapshot, "snapshot must not be null");
    }
}
