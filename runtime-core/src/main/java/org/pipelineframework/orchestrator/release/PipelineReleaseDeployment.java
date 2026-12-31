package org.pipelineframework.orchestrator.release;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Physical packaging facts in the immutable Release, never environment values or a semantic step graph.
 * The application execution canary is optional here; a delivery profile may require it.
 * Readers predating optional canaries reject a deployment without one.
 */
public record PipelineReleaseDeployment(
    String profile,
    List<Entry> entries,
    List<Binding> bindings,
    Check check,
    String workerProtocol
) {
    /** Default Java durable REST worker profile. */
    public static final String PROFILE_AWS_DURABLE_JAVA21_REST_WORKER_V1 = "aws-durable-java21-rest-worker-v1";
    /** Class-free Node.js 22 polyglot foreign host profile. */
    public static final String PROFILE_AWS_DURABLE_NODEJS22_POLYGLOT_HOST_V1 = "aws-durable-nodejs22-polyglot-host-v1";
    /** Class-free Python 3.13 polyglot foreign host profile. */
    public static final String PROFILE_AWS_DURABLE_PYTHON313_POLYGLOT_HOST_V1 = "aws-durable-python313-polyglot-host-v1";

    /** Default Coordinator-to-worker protocol for Java REST worker Lambdas. */
    public static final String WORKER_PROTOCOL_REST_V1 = "tpf-rest-worker-v1";
    /** Direct Coordinator-to-foreign-host protocol for class-free polyglot Lambdas. */
    public static final String WORKER_PROTOCOL_POLYGLOT_HOST_V1 = "tpf-polyglot-host-v1";

    /** Supported Node.js 22 Lambda runtime identifier. */
    public static final String RUNTIME_NODEJS22 = "nodejs22.x";
    /** Supported Python 3.13 Lambda runtime identifier. */
    public static final String RUNTIME_PYTHON313 = "python3.13";

    /** Trigger for standard Java durable REST worker entries. */
    public static final String TRIGGER_AWS_DURABLE_REST_WORKER = "AWS_DURABLE_REST_WORKER";
    /** Primary trigger for pure business-function polyglot host entries. */
    public static final String TRIGGER_AWS_DURABLE_POLYGLOT_HOST = "AWS_DURABLE_POLYGLOT_HOST";
    /** Optional sibling trigger for Tier-2 polyglot custom connector host entries. */
    public static final String TRIGGER_AWS_DURABLE_POLYGLOT_CONNECTOR_HOST = "AWS_DURABLE_POLYGLOT_CONNECTOR_HOST";
    /** Optional sibling trigger for polyglot hosted read-query entries. */
    public static final String TRIGGER_AWS_DURABLE_POLYGLOT_READ_QUERY_HOST = "AWS_DURABLE_POLYGLOT_READ_QUERY_HOST";

    public static final Set<String> ALLOWED_POLYGLOT_PROFILES = Set.of(
        PROFILE_AWS_DURABLE_NODEJS22_POLYGLOT_HOST_V1,
        PROFILE_AWS_DURABLE_PYTHON313_POLYGLOT_HOST_V1);

    public static final Set<String> ALLOWED_POLYGLOT_RUNTIMES = Set.of(
        RUNTIME_NODEJS22,
        RUNTIME_PYTHON313);

    public static final Set<String> ALLOWED_WORKER_PROTOCOLS = Set.of(
        WORKER_PROTOCOL_REST_V1,
        WORKER_PROTOCOL_POLYGLOT_HOST_V1);

    public static final Set<String> ALLOWED_POLYGLOT_TRIGGERS = Set.of(
        TRIGGER_AWS_DURABLE_POLYGLOT_HOST,
        TRIGGER_AWS_DURABLE_POLYGLOT_CONNECTOR_HOST,
        TRIGGER_AWS_DURABLE_POLYGLOT_READ_QUERY_HOST);

    /** Preserves compatibility for producers/tests predating the optional {@code workerProtocol} discriminator. */
    public PipelineReleaseDeployment(String profile, List<Entry> entries, List<Binding> bindings, Check check) {
        this(profile, entries, bindings, check, null);
    }

    /** Snapshots physical entries and logical resource requirements without binding environment values. */
    public PipelineReleaseDeployment {
        entries = entries == null ? List.of() : List.copyOf(entries);
        bindings = bindings == null ? List.of() : List.copyOf(bindings);
        workerProtocol = (workerProtocol == null || workerProtocol.isEmpty()) ? null : workerProtocol;
    }

    /** Returns {@code true} when {@code profile} identifies the Node.js 22 class-free polyglot profile. */
    public static boolean isPolyglotNodejs22Profile(String profile) {
        return PROFILE_AWS_DURABLE_NODEJS22_POLYGLOT_HOST_V1.equals(profile);
    }

    /** Returns {@code true} when {@code profile} identifies the Python 3.13 class-free polyglot profile. */
    public static boolean isPolyglotPython313Profile(String profile) {
        return PROFILE_AWS_DURABLE_PYTHON313_POLYGLOT_HOST_V1.equals(profile);
    }

    /** Returns {@code true} when {@code profile} identifies any supported class-free polyglot host profile. */
    public static boolean isPolyglotProfile(String profile) {
        return profile != null && ALLOWED_POLYGLOT_PROFILES.contains(profile);
    }

    /** Returns {@code true} when {@code runtime} is a supported managed polyglot Lambda runtime identifier. */
    public static boolean isPolyglotRuntime(String runtime) {
        return runtime != null && ALLOWED_POLYGLOT_RUNTIMES.contains(runtime);
    }

    /** Returns the expected Lambda runtime identifier for a recognized polyglot profile, or {@code null} otherwise. */
    public static String expectedPolyglotRuntime(String profile) {
        if (PROFILE_AWS_DURABLE_NODEJS22_POLYGLOT_HOST_V1.equals(profile)) {
            return RUNTIME_NODEJS22;
        }
        if (PROFILE_AWS_DURABLE_PYTHON313_POLYGLOT_HOST_V1.equals(profile)) {
            return RUNTIME_PYTHON313;
        }
        return null;
    }

    /** Returns {@code true} when {@code protocol} is a recognized worker protocol discriminator. */
    public static boolean isAllowedWorkerProtocol(String protocol) {
        return protocol != null && ALLOWED_WORKER_PROTOCOLS.contains(protocol);
    }

    /**
     * Resolves the effective worker protocol discriminator, defaulting to {@value #WORKER_PROTOCOL_REST_V1}
     * for non-polyglot profiles and {@value #WORKER_PROTOCOL_POLYGLOT_HOST_V1} for polyglot profiles.
     */
    public String effectiveWorkerProtocol() {
        if (workerProtocol != null && !workerProtocol.isBlank()) {
            return workerProtocol;
        }
        return isPolyglotProfile(profile) ? WORKER_PROTOCOL_POLYGLOT_HOST_V1 : WORKER_PROTOCOL_REST_V1;
    }

    /** packagePath is '.' for the artifact root or one exact nested JAR; no archive discovery heuristic. */
    public record Entry(String entryId, String artifactId, String runtimeId, String packagePath,
                        String entryClass, String trigger, List<String> bindingIds, String entryPackagePath) {
        /** Uses the Compiled Truth package as the entry package when no separate handler JAR is declared. */
        public Entry(String entryId, String artifactId, String runtimeId, String packagePath,
                     String entryClass, String trigger, List<String> bindingIds) {
            this(entryId, artifactId, runtimeId, packagePath, entryClass, trigger, bindingIds, packagePath);
        }
        /** Snapshots bindings and normalizes the optional separate handler location. */
        public Entry {
            bindingIds = bindingIds == null ? List.of() : List.copyOf(bindingIds);
            entryPackagePath = entryPackagePath == null ? packagePath : entryPackagePath;
        }
    }

    /** Logical requirement; authorization and resource/secret values belong to the deployment environment. */
    public record Binding(String bindingId, String capability) {}

    /** Optional application execution canary, distinct from runtime identity or protocol readiness.
     * Payload maps use the existing SerializedTransitionPayload wire envelope. Core does not depend on protocol.
     */
    public record Check(String entryId, Map<String,String> input, Map<String,String> expectedResult, long timeoutMillis) {
        /** Snapshots the declared input/result envelopes without running the readiness check. */
        public Check {
            input = input == null ? Map.of() : Map.copyOf(input);
            expectedResult = expectedResult == null ? Map.of() : Map.copyOf(expectedResult);
        }
    }
}
