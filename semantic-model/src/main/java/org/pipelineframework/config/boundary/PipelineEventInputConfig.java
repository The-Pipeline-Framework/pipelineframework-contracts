package org.pipelineframework.config.boundary;

import java.util.Objects;
import java.util.Optional;
import org.pipelineframework.connector.ConnectorBindingName;
import org.pipelineframework.connector.ConnectorProviderId;

/**
 * Pipeline entry trigger configuration bound to a release-pinned Connector inbound event
 * (AsyncAPI 3.0 {@code action: receive} or OpenAPI 3.1 {@code webhooks}).
 */
public record PipelineEventInputConfig(
    String using,
    String event,
    int eventVersion,
    String type,
    String authenticator,
    Optional<String> idempotencyExtractor
) {
    public PipelineEventInputConfig {
        using = ConnectorBindingName.of(requireNonBlank(using, "input.event.using")).value();
        event = ConnectorProviderId.require(requireNonBlank(event, "input.event.event"), "input.event.event");
        if (eventVersion < 1) {
            throw new IllegalArgumentException("input.event.eventVersion must be positive: " + eventVersion);
        }
        type = requireNonBlank(type, "input.event.type");
        authenticator = requireNonBlank(authenticator, "input.event.authenticator");
        idempotencyExtractor = Objects.requireNonNull(idempotencyExtractor, "input.event.idempotencyExtractor")
            .map(String::trim);
        if (idempotencyExtractor.filter(String::isBlank).isPresent()) {
            throw new IllegalArgumentException("input.event.idempotencyExtractor must not be blank when declared");
        }
    }

    private static String requireNonBlank(String value, String label) {
        Objects.requireNonNull(value, label + " must not be null");
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
        return trimmed;
    }
}
