package org.pipelineframework.command;

import java.util.Optional;

/** Coordinator response carrying the exact PersistedSnapshotV3 JSON (or empty for a find miss). */
public record CommandEffectResponse(Optional<String> encodedSnapshotJson) {
    public CommandEffectResponse {
        encodedSnapshotJson = CommandEffectProtocolValidation.optionalNonBlank(
            encodedSnapshotJson, "encodedSnapshotJson");
    }

    public static CommandEffectResponse empty() {
        return new CommandEffectResponse(Optional.empty());
    }

    public static CommandEffectResponse of(String encodedSnapshotJson) {
        return new CommandEffectResponse(Optional.of(
            CommandEffectProtocolValidation.requireText(encodedSnapshotJson, "encodedSnapshotJson")));
    }
}
