package org.pipelineframework.command;

import java.util.Objects;
import org.pipelineframework.connector.CommandRecoveryBinding;

/** Signed worker request to settle an uncertain DISPATCHING or AMBIGUOUS attempt as SUCCEEDED. */
public record CommandEffectReconcileSucceededRequest(
    String workerId,
    String entryId,
    CommandRecoveryBinding expected,
    CommandEffectStatus expectedStatus,
    CommandEffectTypedValue output,
    CommandOutcomeSnapshot outcome,
    CommandReconciliationReceipt receipt,
    long nowEpochMs
) {
    public CommandEffectReconcileSucceededRequest {
        workerId = CommandEffectProtocolValidation.requireCanonical(workerId, "workerId");
        entryId = CommandEffectProtocolValidation.requireCanonical(entryId, "entryId");
        expected = Objects.requireNonNull(expected, "expected recovery binding must not be null");
        expectedStatus = Objects.requireNonNull(expectedStatus, "expectedStatus must not be null");
        if (expectedStatus != CommandEffectStatus.DISPATCHING && expectedStatus != CommandEffectStatus.AMBIGUOUS) {
            throw new IllegalArgumentException("reconcileSucceeded requires DISPATCHING or AMBIGUOUS expectedStatus");
        }
        output = Objects.requireNonNull(output, "output must not be null");
        outcome = Objects.requireNonNull(outcome, "outcome must not be null");
        receipt = Objects.requireNonNull(receipt, "receipt must not be null");
        nowEpochMs = CommandEffectProtocolValidation.requireNonNegativeEpochMs(nowEpochMs);
    }
}
