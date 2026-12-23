package org.pipelineframework.command;

import java.util.Optional;

final class CommandEffectProtocolValidation {
    private CommandEffectProtocolValidation() {
    }

    static String requireCanonical(String value, String field) {
        if (value == null || value.isBlank() || !value.equals(value.trim())) {
            throw new IllegalArgumentException(field + " must be a non-blank canonical value");
        }
        return value;
    }

    static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }

    static Optional<String> optionalCanonical(Optional<String> value, String field) {
        if (value == null || value.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(requireCanonical(value.get(), field));
    }

    static Optional<String> optionalNonBlank(Optional<String> value, String field) {
        if (value == null || value.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(requireText(value.get(), field));
    }

    static long requireNonNegativeEpochMs(long nowEpochMs) {
        if (nowEpochMs < 0L) {
            throw new IllegalArgumentException("nowEpochMs must not be negative");
        }
        return nowEpochMs;
    }
}
