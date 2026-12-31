package org.pipelineframework.orchestrator.release;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.pipelineframework.orchestrator.PipelineBundleStepDescriptor;

/** Shared structural and semantic validation for producer and independent release consumers. */
public final class PipelineReleaseDescriptorValidator {
    private static final Pattern DIGEST = Pattern.compile("sha256:[0-9a-f]{64}");
    private static final Pattern ARTIFACT_ID = Pattern.compile("[A-Za-z0-9_.-]+");
    private static final Pattern JAVA_ENTRY_CLASS =
        Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*");
    private static final Pattern NODEJS_HANDLER =
        Pattern.compile("(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9_-]+\\.[A-Za-z_$][A-Za-z0-9_$]*");
    private static final Pattern PYTHON_HANDLER =
        Pattern.compile("(?:[A-Za-z_][A-Za-z0-9_]*[/.])*[A-Za-z_][A-Za-z0-9_]*\\.[A-Za-z_][A-Za-z0-9_]*");

    public void validate(PipelineReleaseDescriptor descriptor) {
        if (descriptor == null) {
            throw new IllegalArgumentException("Pipeline Release Descriptor is required");
        }
        requireText(descriptor.pipelineId(), "pipelineId");
        requireText(descriptor.contractVersion(), "contractVersion");
        requireText(descriptor.releaseVersion(), "releaseVersion");
        String compiledTruthArtifactId = requireText(
            descriptor.compiledTruthArtifactId(), "compiledTruthArtifactId");
        if (descriptor.artifacts().isEmpty()) {
            throw new IllegalArgumentException("Release descriptor must contain at least one artifact");
        }

        Set<String> artifactIds = new HashSet<>();
        PipelineReleaseArtifactDescriptor compiledTruthArtifact = null;
        for (PipelineReleaseArtifactDescriptor artifact : descriptor.artifacts()) {
            if (artifact == null) {
                throw new IllegalArgumentException("Release artifacts must not contain null entries");
            }
            String artifactId = requireText(artifact.artifactId(), "artifactId");
            if (!ARTIFACT_ID.matcher(artifactId).matches()) {
                throw new IllegalArgumentException(
                    "Release artifactId must contain only letters, digits, '.', '_' or '-': " + artifactId);
            }
            if (!artifactIds.add(artifactId)) {
                throw new IllegalArgumentException("Duplicate release artifactId " + artifactId);
            }
            PipelineReleaseArtifactKind kind = PipelineReleaseArtifactKind.fromWireValue(
                requireText(artifact.kind(), "kind"));
            PipelineReleaseArtifactUri uri = PipelineReleaseArtifactUri.parse(artifact.uri());
            validateDigest(artifact.digest());
            validateLocationKind(kind, uri, artifact.digest());
            validateAssociations(artifact);
            if (artifactId.equals(compiledTruthArtifactId)) {
                compiledTruthArtifact = artifact;
                if (!kind.compiledTruthCarrier()) {
                    throw new IllegalArgumentException(
                        "Compiled Truth artifact must be an inspectable JAR or archive");
                }
            }
            if (kind == PipelineReleaseArtifactKind.COMPILED_TRUTH
                && (!artifact.stepIds().isEmpty() || !artifact.capabilities().isEmpty())) {
                throw new IllegalArgumentException(
                    "Compiled Truth-only artifacts must not declare step or capability associations");
            }
        }
        validateDeployment(descriptor);
        if (compiledTruthArtifact == null) {
            throw new IllegalArgumentException(
                "compiledTruthArtifactId does not reference a release artifact: " + compiledTruthArtifactId);
        }
    }

    /** Structural Hosted readiness only. Provider support and binding authorization precede any effects. */
    public void validateHosted(PipelineReleaseDescriptor descriptor) {
        validate(descriptor);
        if (descriptor.deployment() == null) {
            throw new IllegalArgumentException("Hosted delivery requires Release schema 2 deployment information");
        }
    }

    /** Checks package declarations, references and readiness envelopes without resolving external artifacts. */
    private static void validateDeployment(PipelineReleaseDescriptor descriptor) {
        var deployment = descriptor.deployment();
        if (deployment == null) return;
        String profile = requireText(deployment.profile(), "deployment profile");
        boolean polyglot = PipelineReleaseDeployment.isPolyglotProfile(profile);
        boolean polyglotPython313 = PipelineReleaseDeployment.isPolyglotPython313Profile(profile);
        String expectedPolyglotRuntime = PipelineReleaseDeployment.expectedPolyglotRuntime(profile);
        if (deployment.workerProtocol() != null) {
            String declaredProtocol = requireText(deployment.workerProtocol(), "workerProtocol");
            if (!PipelineReleaseDeployment.isAllowedWorkerProtocol(declaredProtocol)) {
                throw new IllegalArgumentException(
                    "Unsupported workerProtocol '" + declaredProtocol + "'; expected one of "
                        + PipelineReleaseDeployment.ALLOWED_WORKER_PROTOCOLS);
            }
            if (polyglot && !PipelineReleaseDeployment.WORKER_PROTOCOL_POLYGLOT_HOST_V1.equals(declaredProtocol)) {
                throw new IllegalArgumentException(
                    "Profile '" + profile + "' requires workerProtocol '"
                        + PipelineReleaseDeployment.WORKER_PROTOCOL_POLYGLOT_HOST_V1 + "'");
            }
            if (!polyglot && PipelineReleaseDeployment.WORKER_PROTOCOL_POLYGLOT_HOST_V1.equals(declaredProtocol)) {
                throw new IllegalArgumentException(
                    "workerProtocol '" + declaredProtocol + "' is valid only with a polyglot host profile");
            }
        }
        if (deployment.entries().isEmpty() || deployment.entries().size() > 128)
            throw new IllegalArgumentException("Deployment requires 1 to 128 entries");
        if (deployment.bindings().size() > 256) throw new IllegalArgumentException("Deployment exceeds 256 bindings");
        Set<String> bindingIds = new HashSet<>();
        for (var binding : deployment.bindings()) {
            if (!bindingIds.add(requireText(binding.bindingId(), "bindingId")))
                throw new IllegalArgumentException("Duplicate deployment binding");
            requireText(binding.capability(), "binding capability");
        }
        Set<String> entryIds = new HashSet<>();
        Set<String> executableArtifacts = new HashSet<>();
        int primaryPolyglotCount = 0;
        int connectorPolyglotCount = 0;
        int readQueryPolyglotCount = 0;
        for (var entry : deployment.entries()) {
            if (!entryIds.add(requireText(entry.entryId(), "entryId")))
                throw new IllegalArgumentException("Duplicate deployment entry");
            var artifact = descriptor.artifacts().stream().filter(a -> a.artifactId().equals(entry.artifactId()))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown entry artifact " + entry.artifactId()));
            var artifactKind = PipelineReleaseArtifactKind.fromWireValue(artifact.kind());
            if (!artifactKind.supportsJavaEntryAssociation())
                throw new IllegalArgumentException("Entry artifact has no supported package association verifier");
            executableArtifacts.add(entry.artifactId());
            String runtimeId = requireText(entry.runtimeId(), "runtimeId");
            String trigger = requireText(entry.trigger(), "entry trigger");
            if (polyglot) {
                if (artifactKind != PipelineReleaseArtifactKind.LAMBDA_ZIP) {
                    throw new IllegalArgumentException(
                        "Polyglot profile '" + profile + "' requires lambda-zip artifact kind; found " + artifact.kind());
                }
                if (!expectedPolyglotRuntime.equals(runtimeId)) {
                    throw new IllegalArgumentException(
                        "Polyglot profile '" + profile + "' entry runtimeId must be '" + expectedPolyglotRuntime
                            + "'; found '" + runtimeId + "'");
                }
                if (!".".equals(requireText(entry.packagePath(), "packagePath"))
                    || !".".equals(requireText(entry.entryPackagePath(), "entryPackagePath"))) {
                    throw new IllegalArgumentException(
                        "Polyglot profile '" + profile + "' entry packagePath and entryPackagePath must be '.'");
                }
                String entryClass = requireText(entry.entryClass(), "entryClass");
                Pattern handlerPattern = polyglotPython313 ? PYTHON_HANDLER : NODEJS_HANDLER;
                if (!handlerPattern.matcher(entryClass).matches()) {
                    throw new IllegalArgumentException(
                        "Polyglot profile '" + profile + "' entryClass must be a valid Lambda handler '<module>.<export>': "
                            + entryClass);
                }
                if (!PipelineReleaseDeployment.ALLOWED_POLYGLOT_TRIGGERS.contains(trigger)) {
                    throw new IllegalArgumentException(
                        "Unsupported polyglot trigger '" + trigger + "' for profile '" + profile
                            + "'; expected one of " + PipelineReleaseDeployment.ALLOWED_POLYGLOT_TRIGGERS);
                }
                if (PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_HOST.equals(trigger)) {
                    primaryPolyglotCount++;
                } else if (PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_CONNECTOR_HOST.equals(trigger)) {
                    connectorPolyglotCount++;
                } else if (PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_READ_QUERY_HOST.equals(trigger)) {
                    readQueryPolyglotCount++;
                }
            } else {
                validatePackagePath(entry.packagePath());
                validatePackagePath(entry.entryPackagePath());
                if (artifactKind == PipelineReleaseArtifactKind.LAMBDA_ZIP) {
                    validateLambdaEntryPackagePath(entry.entryPackagePath());
                }
                String entryClass = requireText(entry.entryClass(), "entryClass");
                if (!JAVA_ENTRY_CLASS.matcher(entryClass).matches())
                    throw new IllegalArgumentException("entryClass must be a Java binary class name");
                if (PipelineReleaseDeployment.ALLOWED_POLYGLOT_TRIGGERS.contains(trigger)) {
                    throw new IllegalArgumentException(
                        "Polyglot trigger '" + trigger + "' requires one of profiles "
                            + PipelineReleaseDeployment.ALLOWED_POLYGLOT_PROFILES);
                }
            }
            Set<String> used = new HashSet<>();
            for (String id : entry.bindingIds()) {
                if (!bindingIds.contains(id) || !used.add(id)) throw new IllegalArgumentException("Unknown or duplicate entry binding " + id);
            }
        }
        if (polyglot) {
            if (primaryPolyglotCount != 1) {
                throw new IllegalArgumentException(
                    "Polyglot deployment requires exactly one "
                        + PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_HOST + " entry");
            }
            if (connectorPolyglotCount > 1) {
                throw new IllegalArgumentException(
                    "Polyglot deployment permits at most one "
                        + PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_CONNECTOR_HOST + " entry");
            }
            if (readQueryPolyglotCount > 1) {
                throw new IllegalArgumentException(
                    "Polyglot deployment permits at most one "
                        + PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_READ_QUERY_HOST + " entry");
            }
        }
        for (var artifact : descriptor.artifacts()) {
            if (PipelineReleaseArtifactKind.fromWireValue(artifact.kind()).deployable() && !executableArtifacts.contains(artifact.artifactId()))
                throw new IllegalArgumentException("Every executable artifact requires a physical entry");
        }
        var check = deployment.check();
        // Physical packaging does not imply a deterministic application execution canary.
        // A delivery profile may still require one as part of its own support contract.
        if (check == null) return;
        if (!entryIds.contains(check.entryId())) throw new IllegalArgumentException("Execution check must reference an entry");
        if (check.timeoutMillis() <= 0 || check.timeoutMillis() > 600_000) throw new IllegalArgumentException("Execution check timeout must be bounded to 600 seconds");
        validatePayload(check.input());
        validatePayload(check.expectedResult());
    }

    private static boolean usesPolyglotConnector(PipelineBundleStepDescriptor step) {
        if (step.connector() != null && "polyglot.connector".equals(step.connector().get("provider"))) {
            return true;
        }
        return containsPolyglotConnectorInMap(step.parallel());
    }

    private static boolean containsPolyglotConnectorInMap(Object node) {
        if (node instanceof Map<?, ?> map) {
            if ("polyglot.connector".equals(map.get("provider"))) {
                return true;
            }
            for (Object value : map.values()) {
                if (containsPolyglotConnectorInMap(value)) {
                    return true;
                }
            }
        } else if (node instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                if (containsPolyglotConnectorInMap(item)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Accepts the archive root or an exact safe nested JAR path, including lib/application.jar. */
    private static void validatePackagePath(String value) {
        String path = requireText(value, "packagePath");
        if (!path.equals(".") && (!path.endsWith(".jar") || path.startsWith("/") || path.contains("\\")
            || java.util.Arrays.stream(path.split("/", -1)).anyMatch(v -> v.isEmpty() || v.equals(".") || v.equals(".."))))
            throw new IllegalArgumentException("packagePath must be '.' or a safe exact nested JAR path");
    }

    /** Lambda's Java classloader only searches the ZIP root and direct lib/*.jar archives. */
    private static void validateLambdaEntryPackagePath(String path) {
        if (!path.equals(".") && !(path.startsWith("lib/") && path.indexOf('/', 4) < 0 && path.endsWith(".jar"))) {
            throw new IllegalArgumentException(
                "LAMBDA_ZIP entryPackagePath must be '.' or a direct lib/*.jar archive: " + path);
        }
    }

    /** Restricts readiness data to the existing bounded serialized transition envelope. */
    private static void validatePayload(Map<String,String> payload) {
        if (!payload.keySet().equals(Set.of("payloadTypeId", "payloadEncoding", "payload")))
            throw new IllegalArgumentException("Check payload must use SerializedTransitionPayload wire fields");
        requireText(payload.get("payloadTypeId"), "payloadTypeId");
        requireText(payload.get("payloadEncoding"), "payloadEncoding");
        if (payload.get("payload").getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 1_048_576)
            throw new IllegalArgumentException("Check payload exceeds 1 MiB");
    }

    public void validate(PipelineReleaseDescriptor descriptor, PipelineContractDescriptor contract) {
        validate(descriptor);
        if (contract == null) {
            throw new IllegalArgumentException("Pipeline Contract is required");
        }
        if (!descriptor.pipelineId().equals(contract.pipelineId())) {
            throw new IllegalArgumentException("Release descriptor pipelineId does not match Pipeline Contract");
        }
        if (!descriptor.contractVersion().equals(contract.contractVersion())) {
            throw new IllegalArgumentException("Release descriptor contractVersion does not match Pipeline Contract");
        }
        if (descriptor.deployment() != null) {
            String profile = descriptor.deployment().profile();
            boolean polyglot = PipelineReleaseDeployment.isPolyglotProfile(profile);
            if (polyglot) {
                String expectedRuntime = PipelineReleaseDeployment.expectedPolyglotRuntime(profile);
                if (contract.schemaVersion() < 3 || contract.canonicalTypes().isEmpty()) {
                    throw new IllegalArgumentException(
                        "Polyglot deployment requires a class-free schema v3 contract with canonicalTypes");
                }
                for (PipelineBundleStepDescriptor step : contract.steps()) {
                    if (step.runtimeClass() != null && !step.runtimeClass().isBlank()) {
                        throw new IllegalArgumentException(
                            "Polyglot contract step '" + step.authoredName()
                                + "' must be class-free (runtimeClass absent)");
                    }
                    if (step.clientClass() != null && !step.clientClass().isBlank()) {
                        throw new IllegalArgumentException(
                            "Polyglot contract step '" + step.authoredName()
                                + "' must be class-free (clientClass absent)");
                    }
                    if (step.inputTypeId() == null || step.inputTypeId().isBlank()
                        || step.outputTypeId() == null || step.outputTypeId().isBlank()) {
                        throw new IllegalArgumentException(
                            "Polyglot contract step '" + step.authoredName()
                                + "' must declare inputTypeId and outputTypeId");
                    }
                }
                for (var entry : descriptor.deployment().entries()) {
                    if (!entry.bindingIds().isEmpty()
                        && PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_HOST.equals(entry.trigger())) {
                        throw new IllegalArgumentException(
                            "Pure polyglot function host entry '" + entry.entryId()
                                + "' must not carry bindingIds (move bindings to connector or read-query entry)");
                    }
                    if (!expectedRuntime.equals(entry.runtimeId())) {
                        throw new IllegalArgumentException(
                            "Polyglot profile '" + profile + "' entry runtimeId must be '" + expectedRuntime + "'");
                    }
                }
                boolean hasPolyglotConnectorStep = contract.steps().stream()
                    .anyMatch(PipelineReleaseDescriptorValidator::usesPolyglotConnector);
                if (hasPolyglotConnectorStep) {
                    boolean hasConnectorEntry = descriptor.deployment().entries().stream().anyMatch(entry ->
                        PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_CONNECTOR_HOST.equals(entry.trigger()));
                    if (!hasConnectorEntry) {
                        throw new IllegalArgumentException(
                            "Polyglot contract uses polyglot.connector step(s) but deployment has no "
                                + PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_CONNECTOR_HOST + " entry");
                    }
                }
            } else {
                Set<String> placementModules = contract.placement().present()
                    ? contract.placement().deployedModules()
                    : Set.of();
                Set<String> entryModules = new LinkedHashSet<>();
                for (var entry : descriptor.deployment().entries()) {
                    entryModules.add(entry.runtimeId());
                    if (!placementModules.isEmpty()) {
                        if (!placementModules.contains(entry.runtimeId())) {
                            throw new IllegalArgumentException(
                                "Entry runtimeId '" + entry.runtimeId()
                                    + "' does not match any module in compiled placement " + placementModules);
                        }
                    } else if (!entry.runtimeId().equals(contract.module())) {
                        throw new IllegalArgumentException("Entry runtimeId must reference the compiled module identity: " + contract.module());
                    }
                }
                if (!placementModules.isEmpty() && !entryModules.containsAll(placementModules)) {
                    Set<String> uncovered = new LinkedHashSet<>(placementModules);
                    uncovered.removeAll(entryModules);
                    throw new IllegalArgumentException(
                        "Release deployment entries do not cover compiled placement modules " + uncovered);
                }
            }
        }
        if (contract.steps() == null || contract.steps().isEmpty()) {
            throw new IllegalArgumentException("Pipeline Contract must contain at least one step");
        }

        Map<String, Integer> stepPlacements = new HashMap<>();
        Set<String> contractStepIds = new LinkedHashSet<>();
        for (PipelineBundleStepDescriptor step : contract.steps()) {
            String stepId = requireText(step.authoredName(), "Pipeline Contract step authoredName");
            if (!contractStepIds.add(stepId)) {
                throw new IllegalArgumentException("Duplicate Pipeline Contract step authoredName " + stepId);
            }
            stepPlacements.put(stepId, 0);
        }

        Set<String> knownCapabilities = knownCapabilities(contract);
        Set<String> coveredCapabilities = new HashSet<>();
        for (PipelineReleaseArtifactDescriptor artifact : descriptor.artifacts()) {
            PipelineReleaseArtifactKind kind = PipelineReleaseArtifactKind.fromWireValue(artifact.kind());
            if (!kind.deployable()) {
                continue;
            }
            for (String stepId : artifact.stepIds()) {
                if (!stepPlacements.containsKey(stepId)) {
                    throw new IllegalArgumentException(
                        "Unknown stepId " + stepId + " for release artifact " + artifact.artifactId());
                }
                stepPlacements.compute(stepId, (ignored, count) -> count + 1);
            }
            for (String capability : artifact.capabilities()) {
                if (!knownCapabilities.contains(capability)) {
                    throw new IllegalArgumentException(
                        "Unknown capability " + capability + " for release artifact " + artifact.artifactId());
                }
                coveredCapabilities.add(capability);
            }
        }

        stepPlacements.forEach((stepId, placements) -> {
            if (placements != 1) {
                throw new IllegalArgumentException(
                    "Release step " + stepId + " must be associated with exactly one deployable artifact");
            }
        });
        if (!coveredCapabilities.containsAll(knownCapabilities)) {
            Set<String> missing = new LinkedHashSet<>(knownCapabilities);
            missing.removeAll(coveredCapabilities);
            throw new IllegalArgumentException("Release artifacts do not cover Pipeline Contract capabilities " + missing);
        }
    }

    public void validatePromotable(PipelineReleaseDescriptor descriptor) {
        validate(descriptor);
        for (PipelineReleaseArtifactDescriptor artifact : descriptor.artifacts()) {
            PipelineReleaseArtifactUri uri = PipelineReleaseArtifactUri.parse(artifact.uri());
            if (!uri.promotable()) {
                throw new IllegalArgumentException(
                    "Promotable release artifacts must use maven: or oci: URIs: " + artifact.artifactId());
            }
            uri.maven().ifPresent(coordinates -> {
                if (coordinates.version().toUpperCase(Locale.ROOT).endsWith("-SNAPSHOT")) {
                    throw new IllegalArgumentException(
                        "Promotable Maven artifact URIs must not use SNAPSHOT versions: " + artifact.artifactId());
                }
            });
        }
    }

    private static Set<String> knownCapabilities(PipelineContractDescriptor contract) {
        LinkedHashSet<String> capabilities = new LinkedHashSet<>();
        if (contract.capabilities().localTransitionExecution()) {
            capabilities.add("local");
        }
        capabilities.addAll(contract.capabilities().transitionWorkerProtocols());
        return Set.copyOf(capabilities);
    }

    private static void validateAssociations(PipelineReleaseArtifactDescriptor artifact) {
        Set<String> stepIds = new HashSet<>();
        for (String stepId : artifact.stepIds()) {
            String value = requireText(stepId, "stepId for release artifact " + artifact.artifactId());
            if (!stepIds.add(value)) {
                throw new IllegalArgumentException(
                    "Duplicate stepId " + value + " for release artifact " + artifact.artifactId());
            }
        }
        Set<String> capabilities = new HashSet<>();
        for (String capability : artifact.capabilities()) {
            String value = requireText(capability, "capability for release artifact " + artifact.artifactId());
            if (!capabilities.add(value)) {
                throw new IllegalArgumentException(
                    "Duplicate capability " + value + " for release artifact " + artifact.artifactId());
            }
        }
    }

    private static void validateLocationKind(
        PipelineReleaseArtifactKind kind,
        PipelineReleaseArtifactUri uri,
        String digest
    ) {
        boolean image = kind == PipelineReleaseArtifactKind.CONTAINER_IMAGE
            || kind == PipelineReleaseArtifactKind.LAMBDA_IMAGE;
        if (image != (uri.scheme() == PipelineReleaseArtifactUri.Scheme.OCI)) {
            throw new IllegalArgumentException(
                "OCI image kinds must use oci: URIs and non-image kinds must use file: or maven: URIs");
        }
        uri.ociDigest().ifPresent(value -> {
            if (!value.equals(digest)) {
                throw new IllegalArgumentException("OCI URI digest must match release artifact digest");
            }
        });
    }

    private static void validateDigest(String digest) {
        if (digest == null || !DIGEST.matcher(digest).matches()) {
            throw new IllegalArgumentException("Release artifact digest must use sha256:<64 lowercase hex>");
        }
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        if (!value.equals(value.strip())) {
            throw new IllegalArgumentException(name + " must not have leading or trailing whitespace");
        }
        return value;
    }
}
