package org.pipelineframework.orchestrator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

class AsyncTransitionProtocolTest {

    @Test
    void validatesAsyncDispatchAndCallbackProtocolEnvelopes() {
        assertEquals("/pipeline/coordinator/transitions/callback", RestTransitionWorkerProtocol.ASYNC_CALLBACK_PATH);
        assertEquals("POST", RestTransitionWorkerProtocol.ASYNC_CALLBACK_METHOD);

        TransitionCommandEnvelope command = new TransitionCommandEnvelope(
            "t1", "exec-1", "orders", "1.0.0", "1.0.0-r1",
            0, -1, 0, ExecutionResultShape.SINGLE, 2L, "tk-1", "trace-1",
            "Order", "JSON", "{}", ExecutionRedriveIntent.REPLAY, -1, Optional.empty());

        AsyncTransitionDispatchEnvelope dispatch = new AsyncTransitionDispatchEnvelope(
            AsyncTransitionDispatchEnvelope.CURRENT_PROTOCOL_VERSION,
            "disp-1",
            "https://lifecycle.example.com" + RestTransitionWorkerProtocol.ASYNC_CALLBACK_PATH,
            "worker-1",
            "entry-1",
            1_000L,
            31_000L,
            "2026-12-14T10:00:00Z",
            "nonce-1",
            "sig-hex",
            command);
        assertEquals("disp-1", dispatch.dispatchId());

        TransitionWireResult wireResult = new TransitionWireResult(
            TransitionWorkerOutcome.COMPLETED, List.of(), null, null, false, false, null);
        AsyncTransitionCallbackEnvelope callback = new AsyncTransitionCallbackEnvelope(
            AsyncTransitionCallbackEnvelope.CURRENT_PROTOCOL_VERSION,
            "disp-1", "t1", "exec-1", "orders", "1.0.0", "1.0.0-r1",
            2L, 0, 0, "tk-1", "worker-1", "entry-1", wireResult);
        assertEquals(2L, callback.executionVersion());

        assertThrows(IllegalArgumentException.class, () -> new AsyncTransitionDispatchEnvelope(
            2, "disp-1", "https://cb", "w1", "e1", 1_000L, 2_000L, "ts", "n", "sig", command));
        assertThrows(IllegalArgumentException.class, () -> new AsyncTransitionDispatchEnvelope(
            1, "disp-1", "https://cb", "w1", "e1", 5_000L, 5_000L, "ts", "n", "sig", command));
        assertThrows(IllegalArgumentException.class, () -> new AsyncTransitionCallbackEnvelope(
            2, "disp-1", "t1", "exec-1", "orders", "1.0.0", "1.0.0-r1",
            2L, 0, 0, "tk-1", "worker-1", "entry-1", wireResult));
    }
}
