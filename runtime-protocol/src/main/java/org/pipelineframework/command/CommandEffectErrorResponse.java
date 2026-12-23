package org.pipelineframework.command;

/** Sanitized error payload returned by Coordinator command-effect endpoints (never carries credentials or secrets). */
public record CommandEffectErrorResponse(String code, String message) {
    public static final String CODE_CONFLICT = "CONFLICT";
    public static final String CODE_PAYLOAD_TOO_LARGE = "PAYLOAD_TOO_LARGE";
    public static final String CODE_BAD_REQUEST = "BAD_REQUEST";
    public static final String CODE_NOT_FOUND = "NOT_FOUND";
    public static final String CODE_STORE_UNAVAILABLE = "STORE_UNAVAILABLE";

    public CommandEffectErrorResponse {
        code = CommandEffectProtocolValidation.requireCanonical(code, "code");
        message = CommandEffectProtocolValidation.requireText(message, "message");
    }
}
