package org.pipelineframework.connector;

import java.util.Objects;

/** Identifies one configured inbound event trigger target during authentication and idempotency extraction. */
public record InboundEventRequest(
    ConnectorBindingName binding,
    ConnectorInboundEventIdentity event,
    int providerMajorVersion
) {
    public InboundEventRequest {
        binding = Objects.requireNonNull(binding, "binding must not be null");
        event = Objects.requireNonNull(event, "event must not be null");
        if (providerMajorVersion < 1) {
            throw new IllegalArgumentException("provider major version must be positive: " + providerMajorVersion);
        }
    }
}
