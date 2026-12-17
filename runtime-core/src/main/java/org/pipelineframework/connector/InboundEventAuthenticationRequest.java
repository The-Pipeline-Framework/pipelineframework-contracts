package org.pipelineframework.connector;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Bounded raw inbound event material and release-selected security requirements passed to an
 * application-owned {@link InboundEventAuthenticator}. Contains no credentials from pins.
 */
public record InboundEventAuthenticationRequest(
    InboundEventRequest event,
    String method,
    Map<String, List<String>> headers,
    byte[] body,
    List<ProviderCallbackAuthenticationRequest.SecurityRequirement> security
) {
    public static final int MAX_BODY_BYTES = 1_048_576;

    public InboundEventAuthenticationRequest {
        Objects.requireNonNull(event, "event");
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(headers, "headers");
        Objects.requireNonNull(body, "body");
        if (!List.of("POST", "MESSAGE", "EVENT").contains(method) || body.length > MAX_BODY_BYTES || headers.size() > 64) {
            throw new IllegalArgumentException("inbound event request exceeds supported bounds");
        }
        headers = ProviderCallbackAuthenticationRequest.boundedHeaders(headers);
        body = body.clone();
        security = List.copyOf(Objects.requireNonNull(security, "security"));
    }

    @Override
    public byte[] body() {
        return body.clone();
    }

    @Override
    public String toString() {
        return "InboundEventAuthenticationRequest[redacted]";
    }
}
