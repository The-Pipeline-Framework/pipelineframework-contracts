package org.pipelineframework.orchestrator.release;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;

/** Runtime-build-owned package facts; contains no topology, credentials or compiler semantics. */
public record PipelineReleaseRuntimeCapabilities(int schemaVersion, Map<String, Selection> capabilities) {
    public static final String RESOURCE_PATH = "META-INF/tpf/runtime-capabilities.properties";
    public static final String COMMAND_EFFECT_DYNAMODB = "aws:dynamodb:command-effects";
    public static final String COMMAND_EFFECT_COORDINATOR = "tpf:coordinator:command-effects";
    public static final String QUERY_CAPTURE_DYNAMODB = "aws:dynamodb:query-capture";
    public static final int MAX_BYTES = 16 * 1024;
    private static final String COMMAND_EFFECT_PREFIX = "commandEffectStore";
    private static final String QUERY_CAPTURE_PREFIX = "queryCaptureStore";
    private static final String DYNAMO_PROVIDER = "dynamo";
    private static final String COORDINATOR_PROVIDER = "coordinator";
    /** Validates the bounded schema and snapshots selected implementation facts. */
    public PipelineReleaseRuntimeCapabilities {
        if (schemaVersion != 1) throw new IllegalArgumentException("Unsupported runtime capability facts schema");
        capabilities = Map.copyOf(Objects.requireNonNull(capabilities, "Runtime capability facts are required"));
        if (capabilities.size() > 64 || capabilities.keySet().stream().anyMatch(k -> k.isBlank() || k.length() > 128))
            throw new IllegalArgumentException("Invalid runtime capability facts");
    }
    public record Selection(String provider, List<String> selectedBeans, boolean recoverySupported) {
        /** Bounds provider and bean identities; a declared provider alone does not authorize recovery. */
        public Selection {
            if (provider == null || !provider.matches("[a-z][a-z0-9.-]{0,127}"))
                throw new IllegalArgumentException("Runtime capability provider is required");
            selectedBeans = List.copyOf(Objects.requireNonNull(selectedBeans, "Selected runtime beans are required"));
            if (selectedBeans.size() > 16 || selectedBeans.stream().anyMatch(s -> s.length() > 512 || !s.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+")))
                throw new IllegalArgumentException("Invalid selected runtime beans");
        }
    }
    /** Rejects absent, ambiguous, unsupported or non-recoverable selections for a required store. */
    public Selection requireRecoverable(String capability) {
        var selection = capabilities.get(capability);
        String requiredProvider = expectedProvider(capability);
        if (selection == null || !selection.recoverySupported() || selection.selectedBeans().size() != 1
            || (requiredProvider != null && !requiredProvider.equals(selection.provider())))
            throw new IllegalArgumentException("Package does not provide the required recoverable runtime capability " + capability);
        return selection;
    }
    /** Parses bounded unique facts and rejects unsupported or incomplete fields. */
    public static PipelineReleaseRuntimeCapabilities parse(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_BYTES)
            throw new IllegalArgumentException("Bounded runtime capability facts are required");
        var values = new Properties() {
            @Override public synchronized Object put(Object key, Object value) {
                if (containsKey(key)) throw new IllegalArgumentException("Duplicate runtime capability fact");
                return super.put(key, value);
            }
        };
        values.load(new StringReader(new String(bytes, StandardCharsets.UTF_8)));
        var remaining = new HashSet<>(values.stringPropertyNames());
        if (!"1".equals(values.getProperty("schemaVersion")))
            throw new IllegalArgumentException("Unsupported runtime capability facts schema");
        remaining.remove("schemaVersion");
        var selected = new HashMap<String, Selection>();
        parseStore(values, remaining, selected, COMMAND_EFFECT_PREFIX, null);
        parseStore(values, remaining, selected, QUERY_CAPTURE_PREFIX, QUERY_CAPTURE_DYNAMODB);
        if (selected.isEmpty() || !remaining.isEmpty())
            throw new IllegalArgumentException("Unsupported runtime capability facts fields");
        return new PipelineReleaseRuntimeCapabilities(1, selected);
    }

    private static void parseStore(
        Properties values,
        HashSet<String> remaining,
        HashMap<String, Selection> selected,
        String prefix,
        String fixedCapability
    ) {
        String provider = values.getProperty(prefix + ".provider");
        if (provider == null) return;
        String recovery = values.getProperty(prefix + ".recoverySupported");
        String beans = values.getProperty(prefix + ".selectedBeans");
        if (beans == null || (!"true".equals(recovery) && !"false".equals(recovery)))
            throw new IllegalArgumentException("Incomplete or invalid runtime capability facts for " + prefix);
        String capability = fixedCapability != null
            ? fixedCapability
            : (COORDINATOR_PROVIDER.equals(provider) ? COMMAND_EFFECT_COORDINATOR : COMMAND_EFFECT_DYNAMODB);
        selected.put(capability, new Selection(provider, beans.isEmpty() ? List.of() : List.of(beans.split(",", -1)),
            Boolean.parseBoolean(recovery)));
        remaining.removeAll(List.of(prefix + ".provider", prefix + ".selectedBeans", prefix + ".recoverySupported"));
    }

    /** Deterministic owner output; no timestamps, escaping or environment values. */
    public byte[] encode() {
        if (capabilities.isEmpty() || capabilities.keySet().stream().anyMatch(capability -> !isStoreCapability(capability)))
            throw new IllegalArgumentException("Unsupported runtime capability output fields");
        boolean hasDynamoCommand = capabilities.containsKey(COMMAND_EFFECT_DYNAMODB);
        boolean hasCoordinatorCommand = capabilities.containsKey(COMMAND_EFFECT_COORDINATOR);
        if (hasDynamoCommand && hasCoordinatorCommand)
            throw new IllegalArgumentException("Cannot encode multiple Command effect store capabilities");
        var output = new StringBuilder("schemaVersion=1\n");
        if (hasCoordinatorCommand) {
            var selected = capabilities.get(COMMAND_EFFECT_COORDINATOR);
            if (!COORDINATOR_PROVIDER.equals(selected.provider()))
                throw new IllegalArgumentException("Coordinator Command effect capability requires coordinator provider");
            appendStore(output, COMMAND_EFFECT_PREFIX, selected);
        } else if (hasDynamoCommand) {
            var selected = capabilities.get(COMMAND_EFFECT_DYNAMODB);
            if (COORDINATOR_PROVIDER.equals(selected.provider()))
                throw new IllegalArgumentException("DynamoDB Command effect capability cannot use coordinator provider");
            appendStore(output, COMMAND_EFFECT_PREFIX, selected);
        }
        var querySelected = capabilities.get(QUERY_CAPTURE_DYNAMODB);
        if (querySelected != null) {
            appendStore(output, QUERY_CAPTURE_PREFIX, querySelected);
        }
        byte[] bytes = output.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) throw new IllegalArgumentException("Runtime capability facts exceed supported size limit");
        return bytes;
    }

    private static void appendStore(StringBuilder output, String prefix, Selection selected) {
        output.append(prefix).append(".provider=").append(selected.provider()).append('\n');
        output.append(prefix).append(".selectedBeans=")
            .append(String.join(",", selected.selectedBeans().stream().sorted().toList())).append('\n');
        output.append(prefix).append(".recoverySupported=").append(selected.recoverySupported()).append('\n');
    }

    private static String expectedProvider(String capability) {
        if (COMMAND_EFFECT_DYNAMODB.equals(capability) || QUERY_CAPTURE_DYNAMODB.equals(capability)) {
            return DYNAMO_PROVIDER;
        }
        if (COMMAND_EFFECT_COORDINATOR.equals(capability)) {
            return COORDINATOR_PROVIDER;
        }
        return null;
    }

    /** Identifies the finite store requirements whose recovery evidence is understood here. */
    static boolean isStoreCapability(String capability) {
        return COMMAND_EFFECT_DYNAMODB.equals(capability)
            || COMMAND_EFFECT_COORDINATOR.equals(capability)
            || QUERY_CAPTURE_DYNAMODB.equals(capability);
    }
}
