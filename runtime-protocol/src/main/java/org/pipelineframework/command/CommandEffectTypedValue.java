package org.pipelineframework.command;

import java.util.Set;

/**
 * Class-independent wire carrier for a typed Command input or output value.
 * Preserves the exact UTF-8 JSON representation across the worker/Coordinator boundary.
 */
public record CommandEffectTypedValue(
    String runtimeType,
    String encoding,
    String jsonValue
) {
    public static final String JSON_ENCODING = "json";
    public static final String PROTOBUF_JSON_ENCODING = "protobuf-json";
    private static final Set<String> SUPPORTED_ENCODINGS = Set.of(JSON_ENCODING, PROTOBUF_JSON_ENCODING);

    public CommandEffectTypedValue {
        runtimeType = CommandEffectProtocolValidation.requireCanonical(runtimeType, "runtimeType");
        encoding = CommandEffectProtocolValidation.requireCanonical(encoding, "encoding");
        if (!SUPPORTED_ENCODINGS.contains(encoding)) {
            throw new IllegalArgumentException("Unsupported Command effect value encoding: " + encoding);
        }
        jsonValue = CommandEffectProtocolValidation.requireText(jsonValue, "jsonValue");
    }
}
