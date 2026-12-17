package org.pipelineframework.connector;

import java.util.Objects;

/**
 * Static descriptor for a release-pinned inbound event trigger published by a Connector provider
 * (e.g., AsyncAPI 3.0 {@code action: receive} or OpenAPI 3.1 {@code webhooks}).
 */
public record ConnectorInboundEventDescriptor(
    String id,
    int majorVersion,
    ConnectorOperationTypeContract typeContract
) {
    public ConnectorInboundEventDescriptor {
        id = ConnectorProviderId.require(id, "inbound event ID");
        if (majorVersion < 1) {
            throw new IllegalArgumentException("inbound event major version must be positive: " + majorVersion);
        }
        typeContract = Objects.requireNonNull(typeContract, "inbound event type contract must not be null");
        if (typeContract.outputType().isPresent()) {
            throw new IllegalArgumentException("inbound event type contract must not declare an output type: " + id);
        }
    }
}
