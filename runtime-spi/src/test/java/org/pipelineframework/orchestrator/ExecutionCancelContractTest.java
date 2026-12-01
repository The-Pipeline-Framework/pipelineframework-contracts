package org.pipelineframework.orchestrator;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecutionCancelContractTest {

    @Test
    void cancelledStatusIsTerminalAndActiveStatusesAreNot() {
        assertTrue(ExecutionStatus.CANCELLED.terminal());
        assertTrue(ExecutionStatus.SUCCEEDED.terminal());
        assertTrue(ExecutionStatus.FAILED.terminal());
        assertTrue(ExecutionStatus.DLQ.terminal());
        assertFalse(ExecutionStatus.QUEUED.terminal());
        assertFalse(ExecutionStatus.RUNNING.terminal());
        assertFalse(ExecutionStatus.WAITING_EXTERNAL.terminal());
        assertFalse(ExecutionStatus.WAIT_RETRY.terminal());
        assertFalse(ExecutionStatus.REMOTE_OUTCOME_UNKNOWN.terminal());
    }

    @Test
    void cancelResultValidatesFields() {
        ExecutionCancelResult result = new ExecutionCancelResult(
            "tenant-1",
            "exec-1",
            ExecutionStatus.WAITING_EXTERNAL,
            ExecutionStatus.CANCELLED,
            4L,
            false,
            2,
            "operator requested cancellation"
        );
        assertEquals("tenant-1", result.tenantId());
        assertEquals("exec-1", result.executionId());
        assertEquals(ExecutionStatus.WAITING_EXTERNAL, result.previousStatus());
        assertEquals(ExecutionStatus.CANCELLED, result.status());
        assertEquals(4L, result.version());
        assertFalse(result.alreadyCancelled());
        assertEquals(2, result.cancelledAwaits());
        assertEquals("operator requested cancellation", result.reason());

        assertThrows(IllegalArgumentException.class, () -> new ExecutionCancelResult(
            " ", "exec-1", ExecutionStatus.QUEUED, ExecutionStatus.CANCELLED, 1L, false, 0, "reason"));
        assertThrows(IllegalArgumentException.class, () -> new ExecutionCancelResult(
            "tenant-1", "", ExecutionStatus.QUEUED, ExecutionStatus.CANCELLED, 1L, false, 0, "reason"));
        assertThrows(NullPointerException.class, () -> new ExecutionCancelResult(
            "tenant-1", "exec-1", null, ExecutionStatus.CANCELLED, 1L, false, 0, "reason"));
        assertThrows(NullPointerException.class, () -> new ExecutionCancelResult(
            "tenant-1", "exec-1", ExecutionStatus.QUEUED, null, 1L, false, 0, "reason"));
        assertThrows(IllegalArgumentException.class, () -> new ExecutionCancelResult(
            "tenant-1", "exec-1", ExecutionStatus.QUEUED, ExecutionStatus.CANCELLED, -1L, false, 0, "reason"));
        assertThrows(IllegalArgumentException.class, () -> new ExecutionCancelResult(
            "tenant-1", "exec-1", ExecutionStatus.QUEUED, ExecutionStatus.CANCELLED, 1L, false, -1, "reason"));
        assertThrows(IllegalArgumentException.class, () -> new ExecutionCancelResult(
            "tenant-1", "exec-1", ExecutionStatus.QUEUED, ExecutionStatus.CANCELLED, 1L, false, 0, "  "));
    }
}
