package org.pipelineframework.connector;

import java.util.Objects;

/** Stable cross-artifact identity of a Connector inbound event trigger. */
public record ConnectorInboundEventIdentity(
    ConnectorProviderId providerId,
    String eventId,
    int majorVersion
) implements Comparable<ConnectorInboundEventIdentity> {
    public ConnectorInboundEventIdentity {
        providerId = Objects.requireNonNull(providerId, "connector provider ID must not be null");
        eventId = ConnectorProviderId.require(eventId, "inbound event ID");
        if (majorVersion < 1) {
            throw new IllegalArgumentException("inbound event major version must be positive: " + majorVersion);
        }
    }

    public static ConnectorInboundEventIdentity of(
        ConnectorProviderDescriptor provider,
        ConnectorInboundEventDescriptor event
    ) {
        Objects.requireNonNull(provider, "provider must not be null");
        Objects.requireNonNull(event, "event must not be null");
        return new ConnectorInboundEventIdentity(provider.id(), event.id(), event.majorVersion());
    }

    @Override
    public int compareTo(ConnectorInboundEventIdentity other) {
        int cmp = providerId.compareTo(other.providerId);
        if (cmp != 0) return cmp;
        cmp = eventId.compareTo(other.eventId);
        if (cmp != 0) return cmp;
        return Integer.compare(majorVersion, other.majorVersion);
    }

    @Override
    public String toString() {
        return providerId.value() + ":" + eventId + "@" + majorVersion;
    }
}
