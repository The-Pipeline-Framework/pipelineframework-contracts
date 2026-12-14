package org.pipelineframework.orchestrator;

import io.smallrye.mutiny.Uni;

/**
 * Pluggable SPI for publishing authoritative Coordinator {@link StepUsageRecord} observations
 * to downstream metering, structured log, or streaming sinks.
 */
public interface StepUsageSink {

    default String providerName() {
        return "noop";
    }

    default int priority() {
        return 0;
    }

    /**
     * Publishes one immutable step usage record. Implementations must treat duplicate
     * {@link StepUsageRecord#idempotencyKey()} deliveries idempotently.
     *
     * @param record immutable step usage record
     * @return completion signal
     */
    Uni<Void> publish(StepUsageRecord record);
}
