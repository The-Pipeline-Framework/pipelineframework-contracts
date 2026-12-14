package org.pipelineframework.orchestrator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;

import org.junit.jupiter.api.Test;

class TenantBudgetAndUsageContractTest {

    @Test
    void computesExactBinaryGbSecondsInIntegerMbMsWithoutFloatDrift() {
        // 512 MiB * 2,000 ms = 1,024,000 MB-ms = exactly 1.0 binary GiB-s
        long mbMs = StepUsageRecord.computeWorkerMbMs(2_000L, 512);
        assertEquals(1_024_000L, mbMs);
        assertEquals(StepUsageRecord.MB_MS_PER_GB_SECOND, mbMs);
        assertEquals(Long.MAX_VALUE, StepUsageRecord.computeWorkerMbMs(Long.MAX_VALUE, 512));
        assertEquals(0L, StepUsageRecord.computeWorkerMbMs(0L, 512));
        assertEquals(0L, StepUsageRecord.computeWorkerMbMs(1_000L, 0));

        StepUsageRecord record = new StepUsageRecord(
            StepUsageRecord.deterministicIdempotencyKey("t1", "exec-1", "k1", 0, "step-return"),
            "t1",
            Optional.of("env-prod"),
            "orders",
            "1.0.0",
            "1.0.0-r1",
            "exec-1",
            0,
            Optional.of("step-a"),
            0,
            "k1",
            1,
            2_000L,
            OptionalInt.of(512),
            mbMs,
            1_024L,
            2_048L,
            StepUsageStatus.COMPLETED,
            1L,
            StepUsageRecord.calendarMonthUtcWindow(Instant.parse("2026-12-14T10:00:00Z").toEpochMilli()),
            Instant.parse("2026-12-14T10:00:00Z").toEpochMilli());

        assertEquals(1.0d, record.workerGbSeconds(), 0.0d);
        assertEquals(3_072L, record.totalPayloadBytes());
        assertEquals("2026-12", record.usageWindowKey());
        assertEquals(
            record.idempotencyKey(),
            StepUsageRecord.deterministicIdempotencyKey("t1", "exec-1", "k1", 0, "step-return"));
        assertNotEquals(
            record.idempotencyKey(),
            StepUsageRecord.deterministicIdempotencyKey("t1", "exec-1", "k1", 1, "step-return"));
        assertNotEquals(
            StepUsageRecord.deterministicIdempotencyKey("t", "a\nb", "c", 0, "step-return"),
            StepUsageRecord.deterministicIdempotencyKey("t", "a", "b\nc", 0, "step-return"));
    }

    @Test
    void evaluatesBudgetAndRunawayAdmissionCeilingsDeterministically() {
        TenantBudgetPolicy policy = TenantBudgetPolicy.builder("t1")
            .maxWindowWorkerWallMs(10_000L)
            .maxWindowWorkerGbSeconds(10L) // 10 * 1,024,000 = 10,240,000 MB-ms
            .maxWindowFinishedItems(100L)
            .maxWindowTransitions(500L)
            .maxStepsPerExecution(25)
            .maxRetriesPerStep(3)
            .maxConsecutiveFailures(5)
            .consecutiveFailurePauseDuration(Duration.ofMinutes(15))
            .maxInFlightTransitions(4)
            .maxStepTimeout(Duration.ofSeconds(30))
            .maxTransitionPayloadBytes(65_536)
            .defaultWorkerMemoryMb(512)
            .build();

        long now = 1_765_700_000_000L;

        // Under all ceilings
        TenantUsageSnapshot under = new TenantUsageSnapshot(
            "t1", "2026-12", 9_999L, 10_239_999L, 499L, 99L, 4, OptionalLong.empty(), now);
        assertEquals(Optional.empty(), under.evaluateAdmissionRejection(policy, now));

        // Exact windowed workerMbMs ceiling boundary
        TenantUsageSnapshot atMbMs = new TenantUsageSnapshot(
            "t1", "2026-12", 5_000L, 10_240_000L, 10L, 1L, 0, OptionalLong.empty(), now);
        assertEquals(
            Optional.of(ControlPlaneRejectionCode.THROTTLED_BUDGET_EXCEEDED),
            atMbMs.evaluateAdmissionRejection(policy, now));

        // Exact windowed finishedItems ceiling boundary
        TenantUsageSnapshot atItems = new TenantUsageSnapshot(
            "t1", "2026-12", 1_000L, 512_000L, 100L, 100L, 0, OptionalLong.empty(), now);
        assertEquals(
            Optional.of(ControlPlaneRejectionCode.THROTTLED_BUDGET_EXCEEDED),
            atItems.evaluateAdmissionRejection(policy, now));

        // Exact windowed transitions ceiling boundary
        TenantUsageSnapshot atTransitions = new TenantUsageSnapshot(
            "t1", "2026-12", 1_000L, 512_000L, 500L, 0L, 0, OptionalLong.empty(), now);
        assertEquals(
            Optional.of(ControlPlaneRejectionCode.THROTTLED_BUDGET_EXCEEDED),
            atTransitions.evaluateAdmissionRejection(policy, now));

        // Consecutive-failure auto-pause active vs expired
        TenantUsageSnapshot autoPaused = new TenantUsageSnapshot(
            "t1", "2026-12", 1_000L, 512_000L, 5L, 0L, 5, OptionalLong.of(now + 60_000L), now);
        assertEquals(
            Optional.of(ControlPlaneRejectionCode.TENANT_CONSECUTIVE_FAILURE_PAUSED),
            autoPaused.evaluateAdmissionRejection(policy, now));
        assertEquals(
            Optional.empty(),
            autoPaused.evaluateAdmissionRejection(policy, now + 60_000L));

        // Administrative PAUSED state
        TenantBudgetPolicy paused = TenantBudgetPolicy.builder("t1")
            .admissionState(TenantAdmissionState.PAUSED)
            .build();
        assertEquals(
            Optional.of(ControlPlaneRejectionCode.TENANT_EXECUTION_PAUSED),
            under.evaluateAdmissionRejection(paused, now));
    }

    @Test
    void preservesExecutionRecordExecutedTransitionsAndRejectionClassifications() {
        ExecutionRecord<String, String> legacy = new ExecutionRecord<>(
            "t1", "e1", "k1", ExecutionResultShape.SINGLE, ExecutionStatus.QUEUED,
            1L, 0, 0, null, 0L, 0L, null, "in", null, null, null, null, 100L, 100L, 200L);
        assertEquals(0, legacy.executedTransitions());
        ExecutionRecord<String, String> advanced = legacy.withExecutedTransitions(4);
        assertEquals(4, advanced.executedTransitions());
        assertEquals(4, advanced.withStatus(ExecutionStatus.RUNNING, 150L).executedTransitions());

        assertTrue(ControlPlaneRejectionCode.isTransientDeferral(
            ControlPlaneRejectionCode.TENANT_TRANSITION_QUOTA_SATURATED));
        assertTrue(ControlPlaneRejectionCode.isNonRetryablePerimeterRejection(
            ControlPlaneRejectionCode.THROTTLED_BUDGET_EXCEEDED));
        assertTrue(ControlPlaneRejectionCode.isNonRetryablePerimeterRejection(
            ControlPlaneRejectionCode.TRANSITION_PAYLOAD_TOO_LARGE));

        TransitionPayloadTooLargeException ex = new TransitionPayloadTooLargeException("step-return", 65_537L, 65_536);
        assertEquals(ControlPlaneRejectionCode.TRANSITION_PAYLOAD_TOO_LARGE, ex.errorCode());
        assertEquals(65_537L, ex.actualBytes());
        assertEquals(65_536, ex.maxBytes());
        assertThrows(IllegalArgumentException.class, () -> legacy.withExecutedTransitions(-1));
    }
}
