package org.pipelineframework.config.pipeline;

import java.util.Objects;
import java.util.Optional;

/** Explicit application callback capability and bean selections. */
public record PipelineYamlAwaitCallback(String name, Optional<String> endpointResolver, String authenticator) {
    public PipelineYamlAwaitCallback(String name, String endpointResolver, String authenticator) {
        this(name, Optional.of(requireNonBlank(endpointResolver, "endpointResolver")), authenticator);
    }

    public PipelineYamlAwaitCallback {
        name = org.pipelineframework.connector.ConnectorProviderId.of(name).value();
        endpointResolver = Objects.requireNonNull(endpointResolver, "endpointResolver").map(String::trim);
        if (endpointResolver.filter(String::isBlank).isPresent()) {
            throw new IllegalArgumentException("callback endpointResolver must not be blank when declared");
        }
        authenticator = requireNonBlank(authenticator, "authenticator");
    }

    private static String requireNonBlank(String value, String label) {
        Objects.requireNonNull(value, label);
        if (value.isBlank()) {
            throw new IllegalArgumentException("callback " + label + " must be declared");
        }
        return value.trim();
    }
}
