package org.pipelineframework.runtime.core.resilience;

import java.util.Objects;
import java.util.Optional;

/**
 * Stable identity of the logical dependency protected by a circuit.
 *
 * <p>Scope is deliberately not part of this value. It is a policy and implementation guarantee,
 * not a second dependency name.</p>
 */
public record CircuitIdentity(String value) {
    private static final String EXECUTION_SCOPE_PREFIX = "execution:";

    public CircuitIdentity {
        Objects.requireNonNull(value, "value must not be null");
        value = value.trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("value must not be blank");
        }
    }

    /**
     * Decoded tenant and pipeline coordinates for an {@code execution:<tenant>:<pipeline>} circuit identity.
     */
    public record ExecutionScope(String tenantId, String pipelineId) {
        public ExecutionScope {
            tenantId = requireNonBlank(tenantId, "tenantId");
            pipelineId = requireNonBlank(pipelineId, "pipelineId");
        }
    }

    /**
     * Derives a collision-free canonical logical circuit identity for a tenant- and pipeline-scoped
     * durable execution dispatch boundary.
     */
    public static CircuitIdentity forExecutionScope(String tenantId, String pipelineId) {
        String encodedTenant = encodeScopeSegment(tenantId, "tenantId");
        String encodedPipeline = encodeScopeSegment(pipelineId, "pipelineId");
        return new CircuitIdentity(EXECUTION_SCOPE_PREFIX + encodedTenant + ":" + encodedPipeline);
    }

    /**
     * Parses a canonical {@code execution:<tenant>:<pipeline>} identity back into its exact decoded
     * tenant and pipeline coordinates.
     *
     * @return {@link Optional#empty()} when {@code identity} does not use the {@code execution:} prefix
     * @throws IllegalArgumentException when {@code identity} uses the {@code execution:} prefix but is malformed
     */
    public static Optional<ExecutionScope> parseExecutionScope(CircuitIdentity identity) {
        Objects.requireNonNull(identity, "identity must not be null");
        String raw = identity.value();
        if (!raw.startsWith(EXECUTION_SCOPE_PREFIX)) {
            return Optional.empty();
        }
        String remainder = raw.substring(EXECUTION_SCOPE_PREFIX.length());
        int separator = remainder.indexOf(':');
        if (separator <= 0 || separator == remainder.length() - 1 || remainder.indexOf(':', separator + 1) >= 0) {
            throw new IllegalArgumentException(
                "Malformed execution-scoped circuit identity '" + raw + "'; expected execution:<tenant>:<pipeline>");
        }
        String tenantId = decodeScopeSegment(remainder.substring(0, separator), "tenantId");
        String pipelineId = decodeScopeSegment(remainder.substring(separator + 1), "pipelineId");
        if (!forExecutionScope(tenantId, pipelineId).equals(identity)) {
            throw new IllegalArgumentException(
                "Non-canonical execution-scoped circuit identity '" + raw + "'");
        }
        return Optional.of(new ExecutionScope(tenantId, pipelineId));
    }

    private static String encodeScopeSegment(String raw, String name) {
        String trimmed = requireNonBlank(raw, name);
        return trimmed.replace("%", "%25").replace(":", "%3A");
    }

    private static String decodeScopeSegment(String encoded, String name) {
        StringBuilder decoded = new StringBuilder(encoded.length());
        for (int i = 0; i < encoded.length(); i++) {
            char current = encoded.charAt(i);
            if (current != '%') {
                decoded.append(current);
                continue;
            }
            if (i + 2 >= encoded.length()) {
                throw new IllegalArgumentException("Malformed percent escape in execution scope " + name);
            }
            String escape = encoded.substring(i, i + 3);
            if ("%25".equals(escape)) {
                decoded.append('%');
            } else if ("%3A".equals(escape)) {
                decoded.append(':');
            } else {
                throw new IllegalArgumentException(
                    "Unsupported escape '" + escape + "' in execution scope " + name);
            }
            i += 2;
        }
        return requireNonBlank(decoded.toString(), name);
    }

    private static String requireNonBlank(String raw, String name) {
        Objects.requireNonNull(raw, name + " must not be null");
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return trimmed;
    }
}
