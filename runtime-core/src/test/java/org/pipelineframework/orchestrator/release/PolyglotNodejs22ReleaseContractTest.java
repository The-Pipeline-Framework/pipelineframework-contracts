package org.pipelineframework.orchestrator.release;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pipelineframework.orchestrator.PipelineBundleCapabilities;
import org.pipelineframework.orchestrator.PipelineBundleStepDescriptor;

class PolyglotNodejs22ReleaseContractTest {

    private static final String SHA_A = "sha256:" + "a".repeat(64);
    private final PipelineReleaseDescriptorValidator validator = new PipelineReleaseDescriptorValidator();

    @Test
    void acceptsPureConnectorAndReadQueryEntriesForClassFreeNodejs22Profile(@TempDir Path temp) throws IOException {
        var artifact = new PipelineReleaseArtifactDescriptor(
            "ts-worker",
            "lambda-zip",
            "file://" + temp.resolve("worker.zip").toAbsolutePath(),
            SHA_A,
            List.of("Validate Order"),
            List.of("local", "rest"));
        var deployment = new PipelineReleaseDeployment(
            PipelineReleaseDeployment.PROFILE_AWS_DURABLE_NODEJS22_POLYGLOT_HOST_V1,
            List.of(
                new PipelineReleaseDeployment.Entry(
                    "ts-worker",
                    "ts-worker",
                    PipelineReleaseDeployment.RUNTIME_NODEJS22,
                    ".",
                    "index.handler",
                    PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_HOST,
                    List.of(),
                    "."),
                new PipelineReleaseDeployment.Entry(
                    "ts-worker-conn",
                    "ts-worker",
                    PipelineReleaseDeployment.RUNTIME_NODEJS22,
                    ".",
                    "connector.handler",
                    PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_CONNECTOR_HOST,
                    List.of(),
                    "."),
                new PipelineReleaseDeployment.Entry(
                    "ts-worker-read",
                    "ts-worker",
                    PipelineReleaseDeployment.RUNTIME_NODEJS22,
                    ".",
                    "read.handler",
                    PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_READ_QUERY_HOST,
                    List.of(),
                    ".")),
            List.of(),
            null,
            PipelineReleaseDeployment.WORKER_PROTOCOL_POLYGLOT_HOST_V1);
        var release = new PipelineReleaseDescriptor(
            PipelineReleaseDescriptor.DEPLOYMENT_SCHEMA_VERSION,
            "order-ts",
            "sha256:" + "1".repeat(64),
            "1.0.0",
            "ts-worker",
            List.of(artifact),
            deployment);

        assertDoesNotThrow(() -> validator.validateHosted(release));
        assertDoesNotThrow(() -> validator.validate(release, classFreeContract()));
        assertEquals(PipelineReleaseDeployment.WORKER_PROTOCOL_POLYGLOT_HOST_V1, deployment.effectiveWorkerProtocol());

        // Verify package verification accepts .mjs handlers + read-queries.json metadata without Java .class files.
        Path zipPath = temp.resolve("worker.zip");
        Path truthDir = temp.resolve("truth");
        Files.createDirectories(truthDir);
        byte[] contractBytes = "{\"schemaVersion\":3}".getBytes(StandardCharsets.UTF_8);
        byte[] readQueriesBytes = "{\"schemaVersion\":1,\"queries\":[]}".getBytes(StandardCharsets.UTF_8);
        Files.write(truthDir.resolve("pipeline-contract.json"), contractBytes);
        Files.write(truthDir.resolve("read-queries.json"), readQueriesBytes);
        writeZip(zipPath, Map.of(
            "index.mjs", "export async function handler() { return { statusCode: 200 }; }\n".getBytes(StandardCharsets.UTF_8),
            "connector.mjs", "export async function handler() { return { statusCode: 200 }; }\n".getBytes(StandardCharsets.UTF_8),
            "read.mjs", "export async function handler() { return { statusCode: 200 }; }\n".getBytes(StandardCharsets.UTF_8),
            "META-INF/pipeline/pipeline-contract.json", contractBytes,
            "META-INF/pipeline/read-queries.json", readQueriesBytes));

        assertDoesNotThrow(() -> new PipelineReleasePackageVerifier().verify(release, Map.of("ts-worker", zipPath), truthDir));

        // Missing handler module fails closed.
        Path brokenZip = temp.resolve("broken.zip");
        writeZip(brokenZip, Map.of(
            "index.mjs", "export const handler = async () => ({});\n".getBytes(StandardCharsets.UTF_8),
            "META-INF/pipeline/pipeline-contract.json", contractBytes,
            "META-INF/pipeline/read-queries.json", readQueriesBytes));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReleasePackageVerifier().verify(release, Map.of("ts-worker", brokenZip), truthDir));

        // Non-empty module missing exported handler symbol fails closed.
        Path missingExportZip = temp.resolve("missing-export.zip");
        writeZip(missingExportZip, Map.of(
            "index.mjs", "export const other = async () => ({});\n".getBytes(StandardCharsets.UTF_8),
            "connector.mjs", "export async function handler() { return { statusCode: 200 }; }\n".getBytes(StandardCharsets.UTF_8),
            "read.mjs", "export async function handler() { return { statusCode: 200 }; }\n".getBytes(StandardCharsets.UTF_8),
            "META-INF/pipeline/pipeline-contract.json", contractBytes,
            "META-INF/pipeline/read-queries.json", readQueriesBytes));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReleasePackageVerifier().verify(release, Map.of("ts-worker", missingExportZip), truthDir));

        // read-queries.json presence without read-query entry fails closed.
        var noReadRelease = new PipelineReleaseDescriptor(
            2, "order-ts", "sha256:" + "1".repeat(64), "1.0.0", "ts-worker", List.of(artifact),
            new PipelineReleaseDeployment(
                PipelineReleaseDeployment.PROFILE_AWS_DURABLE_NODEJS22_POLYGLOT_HOST_V1,
                List.of(deployment.entries().getFirst()), List.of(), null,
                PipelineReleaseDeployment.WORKER_PROTOCOL_POLYGLOT_HOST_V1));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReleasePackageVerifier().verify(noReadRelease, Map.of("ts-worker", zipPath), truthDir));

        // Store-recovery evidence parity enforced on polyglot entries too.
        var storeRelease = new PipelineReleaseDescriptor(
            2, "order-ts", "sha256:" + "1".repeat(64), "1.0.0", "ts-worker", List.of(artifact),
            new PipelineReleaseDeployment(
                PipelineReleaseDeployment.PROFILE_AWS_DURABLE_NODEJS22_POLYGLOT_HOST_V1,
                List.of(new PipelineReleaseDeployment.Entry(
                    "ts-worker", "ts-worker", PipelineReleaseDeployment.RUNTIME_NODEJS22,
                    ".", "index.handler",
                    PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_HOST,
                    List.of("b-store"), ".")),
                List.of(new PipelineReleaseDeployment.Binding("b-store", PipelineReleaseRuntimeCapabilities.COMMAND_EFFECT_DYNAMODB)),
                null,
                PipelineReleaseDeployment.WORKER_PROTOCOL_POLYGLOT_HOST_V1));
        Path noReadTruth = temp.resolve("truth-no-read");
        Files.createDirectories(noReadTruth);
        Files.write(noReadTruth.resolve("pipeline-contract.json"), contractBytes);
        Path storeZip = temp.resolve("store.zip");
        writeZip(storeZip, Map.of(
            "index.mjs", "export async function handler() { return { statusCode: 200 }; }\n".getBytes(StandardCharsets.UTF_8),
            "META-INF/pipeline/pipeline-contract.json", contractBytes));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReleasePackageVerifier().verify(storeRelease, Map.of("ts-worker", storeZip), noReadTruth));
    }

    @Test
    void rejectsPolyglotConnectorStepWithoutConnectorHostEntry() {
        var artifact = new PipelineReleaseArtifactDescriptor(
            "ts-worker", "lambda-zip", "file:///tmp/worker.zip", SHA_A,
            List.of("Settle"), List.of("local", "rest"));
        var primaryOnly = new PipelineReleaseDescriptor(
            2, "order-ts", "sha256:" + "1".repeat(64), "1.0.0", "ts-worker", List.of(artifact),
            new PipelineReleaseDeployment(
                PipelineReleaseDeployment.PROFILE_AWS_DURABLE_NODEJS22_POLYGLOT_HOST_V1,
                List.of(new PipelineReleaseDeployment.Entry(
                    "ts-worker", "ts-worker", "nodejs22.x", ".", "index.handler",
                    PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_HOST, List.of(), ".")),
                List.of(), null,
                PipelineReleaseDeployment.WORKER_PROTOCOL_POLYGLOT_HOST_V1));
        var connContract = new PipelineContractDescriptor(
            3, "order-ts", "sha256:" + "1".repeat(64), "hash", "FUNCTION", "REST", null, false, "MONOLITH",
            List.of(new PipelineBundleStepDescriptor(0, "Settle", "command", "ONE_TO_ONE",
                "OrderInput", "OrderOutput", "", "", Map.of(), Map.of(), Map.of(), Map.of(),
                Map.of("bindingName", "ledger", "operation", "settle", "provider", "polyglot.connector"))),
            new PipelineBundleCapabilities(true, List.of("rest")),
            Map.of(
                "OrderInput", Map.of("kind", "record", "definitionFingerprint", "fp-in"),
                "OrderOutput", Map.of("kind", "record", "definitionFingerprint", "fp-out")),
            "fp-cat", null, List.of(), List.of(), List.of(), Map.of(), null);
        assertThrows(IllegalArgumentException.class, () -> validator.validate(primaryOnly, connContract));

        // Nested parallel arm with polyglot.connector also requires connector entry.
        var parallelConnContract = new PipelineContractDescriptor(
            3, "order-ts", "sha256:" + "1".repeat(64), "hash", "FUNCTION", "REST", null, false, "MONOLITH",
            List.of(new PipelineBundleStepDescriptor(0, "FanOut", "parallel", "ONE_TO_ONE",
                "OrderInput", "OrderOutput", "", "", Map.of(), Map.of(), Map.of(),
                Map.of("arms", List.of(Map.of("steps", List.of(
                    Map.of("provider", "polyglot.connector", "operation", "lookup"))))))),
            new PipelineBundleCapabilities(true, List.of("rest")),
            Map.of(
                "OrderInput", Map.of("kind", "record", "definitionFingerprint", "fp-in"),
                "OrderOutput", Map.of("kind", "record", "definitionFingerprint", "fp-out")),
            "fp-cat", null, List.of(), List.of(), List.of(), Map.of(), null);
        assertThrows(IllegalArgumentException.class, () -> validator.validate(primaryOnly, parallelConnContract));

        // Non-blank clientClass rejected on class-free polyglot contract.
        var clientClassContract = new PipelineContractDescriptor(
            3, "order-ts", "sha256:" + "1".repeat(64), "hash", "FUNCTION", "REST", null, false, "MONOLITH",
            List.of(new PipelineBundleStepDescriptor(0, "Settle", "internal", "ONE_TO_ONE",
                "OrderInput", "OrderOutput", "", "com.example.Client", Map.of())),
            new PipelineBundleCapabilities(true, List.of("rest")),
            Map.of(
                "OrderInput", Map.of("kind", "record", "definitionFingerprint", "fp-in"),
                "OrderOutput", Map.of("kind", "record", "definitionFingerprint", "fp-out")),
            "fp-cat", null, List.of(), List.of(), List.of(), Map.of(), null);
        assertThrows(IllegalArgumentException.class, () -> validator.validate(primaryOnly, clientClassContract));

        // Non-empty bindingIds rejected on pure *-fn entry.
        var bindingOnPure = new PipelineReleaseDescriptor(
            2, "order-ts", "sha256:" + "1".repeat(64), "1.0.0", "ts-worker", List.of(artifact),
            new PipelineReleaseDeployment(
                PipelineReleaseDeployment.PROFILE_AWS_DURABLE_NODEJS22_POLYGLOT_HOST_V1,
                List.of(new PipelineReleaseDeployment.Entry(
                    "ts-worker", "ts-worker", "nodejs22.x", ".", "index.handler",
                    PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_HOST, List.of("b1"), ".")),
                List.of(new PipelineReleaseDeployment.Binding("b1", "custom.binding")), null,
                PipelineReleaseDeployment.WORKER_PROTOCOL_POLYGLOT_HOST_V1));
        assertThrows(IllegalArgumentException.class, () -> validator.validate(bindingOnPure, classFreeContract()));
    }

    @Test
    void rejectsCommentedOutExportZeroByteMjsAndInvalidReadQueriesJson(@TempDir Path temp) throws IOException {
        var artifact = new PipelineReleaseArtifactDescriptor(
            "ts-worker", "lambda-zip", "file://" + temp.resolve("w.zip").toAbsolutePath(), SHA_A,
            List.of("Validate Order"), List.of("local", "rest"));
        var release = new PipelineReleaseDescriptor(
            2, "order-ts", "sha256:" + "1".repeat(64), "1.0.0", "ts-worker", List.of(artifact),
            new PipelineReleaseDeployment(
                PipelineReleaseDeployment.PROFILE_AWS_DURABLE_NODEJS22_POLYGLOT_HOST_V1,
                List.of(new PipelineReleaseDeployment.Entry(
                    "ts-worker", "ts-worker", "nodejs22.x", ".", "index.handler",
                    PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_HOST, List.of(), ".")),
                List.of(), null,
                PipelineReleaseDeployment.WORKER_PROTOCOL_POLYGLOT_HOST_V1));
        Path truthDir = temp.resolve("truth");
        Files.createDirectories(truthDir);
        byte[] contractBytes = "{\"schemaVersion\":3}".getBytes(StandardCharsets.UTF_8);
        Files.write(truthDir.resolve("pipeline-contract.json"), contractBytes);

        // Commented-out export must fail closed.
        Path commentedZip = temp.resolve("commented.zip");
        writeZip(commentedZip, Map.of(
            "index.mjs", "// export async function handler() {}\n/* export const handler = () => {}; */\n".getBytes(StandardCharsets.UTF_8),
            "META-INF/pipeline/pipeline-contract.json", contractBytes));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReleasePackageVerifier().verify(release, Map.of("ts-worker", commentedZip), truthDir));

        // 0-byte index.mjs must fail closed (never fall through to index.js).
        Path zeroZip = temp.resolve("zero.zip");
        writeZip(zeroZip, Map.of(
            "index.mjs", new byte[0],
            "index.js", "export async function handler() {}\n".getBytes(StandardCharsets.UTF_8),
            "META-INF/pipeline/pipeline-contract.json", contractBytes));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReleasePackageVerifier().verify(release, Map.of("ts-worker", zeroZip), truthDir));

        // Malformed read-queries.json containing substrings "schemaVersion" and "queries" must fail JSON parse.
        var readRelease = new PipelineReleaseDescriptor(
            2, "order-ts", "sha256:" + "1".repeat(64), "1.0.0", "ts-worker", List.of(artifact),
            new PipelineReleaseDeployment(
                PipelineReleaseDeployment.PROFILE_AWS_DURABLE_NODEJS22_POLYGLOT_HOST_V1,
                List.of(
                    release.deployment().entries().getFirst(),
                    new PipelineReleaseDeployment.Entry(
                        "ts-worker-read", "ts-worker", "nodejs22.x", ".", "read.handler",
                        PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_READ_QUERY_HOST, List.of(), ".")),
                List.of(), null,
                PipelineReleaseDeployment.WORKER_PROTOCOL_POLYGLOT_HOST_V1));
        Path badRqTruth = temp.resolve("bad-rq-truth");
        Files.createDirectories(badRqTruth);
        byte[] badRq = "not-json \"schemaVersion\" \"queries\"".getBytes(StandardCharsets.UTF_8);
        Files.write(badRqTruth.resolve("pipeline-contract.json"), contractBytes);
        Files.write(badRqTruth.resolve("read-queries.json"), badRq);
        Path badRqZip = temp.resolve("bad-rq.zip");
        writeZip(badRqZip, Map.of(
            "index.mjs", "export async function handler() {}\n".getBytes(StandardCharsets.UTF_8),
            "read.mjs", "export async function handler() {}\n".getBytes(StandardCharsets.UTF_8),
            "META-INF/pipeline/pipeline-contract.json", contractBytes,
            "META-INF/pipeline/read-queries.json", badRq));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReleasePackageVerifier().verify(readRelease, Map.of("ts-worker", badRqZip), badRqTruth));
    }

    @Test
    void defaultsOmittedWorkerProtocolToRestForLegacyJavaDescriptors() {
        var artifact = new PipelineReleaseArtifactDescriptor(
            "java-worker", "lambda-zip", "maven:org.example:worker:zip:1.0.0", SHA_A,
            List.of("Transform"), List.of("local"));
        var deployment = new PipelineReleaseDeployment(
            PipelineReleaseDeployment.PROFILE_AWS_DURABLE_JAVA21_REST_WORKER_V1,
            List.of(new PipelineReleaseDeployment.Entry(
                "java-worker", "java-worker", "app", ".",
                "io.quarkus.amazon.lambda.http.LambdaHttpHandler",
                PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_REST_WORKER,
                List.of(), ".")),
            List.of(),
            null);
        var release = new PipelineReleaseDescriptor(2, "sample", "contract", "1.0.0", "java-worker",
            List.of(artifact), deployment);
        var javaContract = new PipelineContractDescriptor(
            1, "sample", "contract", "hash", "FUNCTION", "REST", "app", false, "monolith",
            List.of(new PipelineBundleStepDescriptor(0, "Transform", "service", "ONE_TO_ONE",
                "input", "output", "example.Transform", "", Map.of())),
            new PipelineBundleCapabilities(true, List.of()));

        assertNull(deployment.workerProtocol());
        assertEquals(PipelineReleaseDeployment.WORKER_PROTOCOL_REST_V1, deployment.effectiveWorkerProtocol());
        assertDoesNotThrow(() -> validator.validate(release, javaContract));
    }

    @Test
    void rejectsInvalidPolyglotDescriptorsAndMismatchedProtocols() {
        var artifact = new PipelineReleaseArtifactDescriptor(
            "ts-worker", "lambda-zip", "file:///tmp/worker.zip", SHA_A,
            List.of("Validate Order"), List.of("local", "rest"));
        var primary = new PipelineReleaseDeployment.Entry(
            "ts-worker", "ts-worker", "nodejs22.x", ".", "index.handler",
            PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_HOST, List.of(), ".");

        // Wrong workerProtocol on polyglot profile.
        assertThrows(IllegalArgumentException.class, () -> validator.validateHosted(new PipelineReleaseDescriptor(
            2, "order-ts", "sha256:" + "1".repeat(64), "1.0.0", "ts-worker", List.of(artifact),
            new PipelineReleaseDeployment(
                PipelineReleaseDeployment.PROFILE_AWS_DURABLE_NODEJS22_POLYGLOT_HOST_V1,
                List.of(primary), List.of(), null,
                PipelineReleaseDeployment.WORKER_PROTOCOL_REST_V1))));

        // Polyglot workerProtocol on Java profile.
        assertThrows(IllegalArgumentException.class, () -> validator.validateHosted(new PipelineReleaseDescriptor(
            2, "order-ts", "sha256:" + "1".repeat(64), "1.0.0", "ts-worker", List.of(artifact),
            new PipelineReleaseDeployment(
                PipelineReleaseDeployment.PROFILE_AWS_DURABLE_JAVA21_REST_WORKER_V1,
                List.of(new PipelineReleaseDeployment.Entry(
                    "java-worker", "ts-worker", "app", ".", "example.Handler",
                    PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_REST_WORKER, List.of(), ".")),
                List.of(), null,
                PipelineReleaseDeployment.WORKER_PROTOCOL_POLYGLOT_HOST_V1))));

        // Wrong runtimeId.
        assertThrows(IllegalArgumentException.class, () -> validator.validateHosted(new PipelineReleaseDescriptor(
            2, "order-ts", "sha256:" + "1".repeat(64), "1.0.0", "ts-worker", List.of(artifact),
            new PipelineReleaseDeployment(
                PipelineReleaseDeployment.PROFILE_AWS_DURABLE_NODEJS22_POLYGLOT_HOST_V1,
                List.of(new PipelineReleaseDeployment.Entry(
                    "ts-worker", "ts-worker", "java25", ".", "index.handler",
                    PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_HOST, List.of(), ".")),
                List.of(), null))));

        // Invalid JS handler syntax.
        assertThrows(IllegalArgumentException.class, () -> validator.validateHosted(new PipelineReleaseDescriptor(
            2, "order-ts", "sha256:" + "1".repeat(64), "1.0.0", "ts-worker", List.of(artifact),
            new PipelineReleaseDeployment(
                PipelineReleaseDeployment.PROFILE_AWS_DURABLE_NODEJS22_POLYGLOT_HOST_V1,
                List.of(new PipelineReleaseDeployment.Entry(
                    "ts-worker", "ts-worker", "nodejs22.x", ".", "../escape",
                    PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_HOST, List.of(), ".")),
                List.of(), null))));

        // Non-class-free Java contract rejected under polyglot profile.
        var release = new PipelineReleaseDescriptor(
            2, "order-ts", "sha256:" + "1".repeat(64), "1.0.0", "ts-worker", List.of(artifact),
            new PipelineReleaseDeployment(
                PipelineReleaseDeployment.PROFILE_AWS_DURABLE_NODEJS22_POLYGLOT_HOST_V1,
                List.of(primary), List.of(), null));
        var javaStepContract = new PipelineContractDescriptor(
            3, "order-ts", "sha256:" + "1".repeat(64), "hash", "FUNCTION", "REST", null, false, "MONOLITH",
            List.of(new PipelineBundleStepDescriptor(0, "Validate Order", "internal", "ONE_TO_ONE",
                "OrderInput", "OrderOutput", "com.example.OrderStep", "", Map.of())),
            new PipelineBundleCapabilities(true, List.of("rest")),
            Map.of("OrderInput", Map.of("kind", "record")),
            "fp", null, List.of(), List.of(), List.of(), Map.of(), null);
        assertThrows(IllegalArgumentException.class, () -> validator.validate(release, javaStepContract));
    }

    private static PipelineContractDescriptor classFreeContract() {
        return new PipelineContractDescriptor(
            3, "order-ts", "sha256:" + "1".repeat(64), "hash", "FUNCTION", "REST", null, false, "MONOLITH",
            List.of(new PipelineBundleStepDescriptor(0, "Validate Order", "internal", "ONE_TO_ONE",
                "OrderInput", "OrderOutput", "", "", Map.of())),
            new PipelineBundleCapabilities(true, List.of("rest")),
            Map.of(
                "OrderInput", Map.of("kind", "record", "definitionFingerprint", "fp-in"),
                "OrderOutput", Map.of("kind", "record", "definitionFingerprint", "fp-out")),
            "fp-cat", null, List.of(), List.of(), List.of(), Map.of(), null);
    }

    private static void writeZip(Path path, Map<String, byte[]> entries) throws IOException {
        try (var out = new ZipOutputStream(Files.newOutputStream(path))) {
            for (var entry : entries.entrySet()) {
                out.putNextEntry(new ZipEntry(entry.getKey()));
                out.write(entry.getValue());
                out.closeEntry();
            }
        }
    }
}
