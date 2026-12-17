package org.pipelineframework.connector;

import java.util.Objects;

/** Verified tenant and actor authority returned by an application-owned {@link InboundEventAuthenticator}. */
public record AuthenticatedInboundEvent(String tenantId, String actor) {
    public AuthenticatedInboundEvent {
        tenantId = requireToken(tenantId, "tenantId");
        actor = requireToken(actor, "actor");
    }

    private static String requireToken(String value, String label) {
        String trimmed = Objects.requireNonNull(value, label + " must not be null").trim();
        if (trimmed.isEmpty() || trimmed.length() > 256 || trimmed.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("invalid inbound event " + label);
        }
        return trimmed;
    }
}
