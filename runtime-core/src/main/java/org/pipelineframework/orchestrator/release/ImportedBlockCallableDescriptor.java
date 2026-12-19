package org.pipelineframework.orchestrator.release;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Shared sanitized compile-time resolution of one callable exposed by an imported Block. */
public record ImportedBlockCallableDescriptor(
    String sourceStep,
    String alias,
    String requirement,
    String kind,
    String binding,
    String provider,
    int providerVersion,
    String operation,
    int operationVersion,
    String inputType,
    String outputType,
    Map<String, String> trustedArguments,
    String commandIdGenerator,
    String duplicatePolicy,
    Map<String, Object> commandPolicy,
    String connectorConfigurationDigest
) {
    public ImportedBlockCallableDescriptor {
        trustedArguments = Map.copyOf(Objects.requireNonNull(
            trustedArguments, "trusted arguments must not be null"));
        commandPolicy = commandPolicy == null ? Map.of() : immutableMap(commandPolicy);
        connectorConfigurationDigest = connectorConfigurationDigest == null ? "" : connectorConfigurationDigest;
    }

    private static Map<String, Object> immutableMap(Map<String, Object> source) {
        return source.entrySet().stream().collect(java.util.stream.Collectors.toUnmodifiableMap(
            Map.Entry::getKey,
            entry -> immutableValue(entry.getValue())));
    }

    @SuppressWarnings("unchecked")
    private static Object immutableValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            return immutableMap((Map<String, Object>) map);
        }
        if (value instanceof List<?> list) {
            return list.stream().map(ImportedBlockCallableDescriptor::immutableValue).toList();
        }
        return value;
    }
}
