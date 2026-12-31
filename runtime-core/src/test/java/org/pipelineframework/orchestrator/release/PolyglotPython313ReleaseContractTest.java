package org.pipelineframework.orchestrator.release;

import static org.junit.jupiter.api.Assertions.*;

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

class PolyglotPython313ReleaseContractTest {

    private static final String SHA_A = "sha256:" + "a".repeat(64);
    private final PipelineReleaseDescriptorValidator validator = new PipelineReleaseDescriptorValidator();

    @Test
    void acceptsPureConnectorAndReadQueryEntriesForClassFreePython313Profile(@TempDir Path temp) throws IOException {
        var artifact = new PipelineReleaseArtifactDescriptor(
            "py-worker",
            "lambda-zip",
            "file://" + temp.resolve("worker.zip").toAbsolutePath(),
            SHA_A,
            List.of("Validate Order"),
            List.of("local", "rest"));
        var deployment = new PipelineReleaseDeployment(
            PipelineReleaseDeployment.PROFILE_AWS_DURABLE_PYTHON313_POLYGLOT_HOST_V1,
            List.of(
                new PipelineReleaseDeployment.Entry(
                    "py-worker",
                    "py-worker",
                    PipelineReleaseDeployment.RUNTIME_PYTHON313,
                    ".",
                    "index.handler",
                    PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_HOST,
                    List.of(),
                    "."),
                new PipelineReleaseDeployment.Entry(
                    "py-worker-conn",
                    "py-worker",
                    PipelineReleaseDeployment.RUNTIME_PYTHON313,
                    ".",
                    "connector.handler",
                    PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_CONNECTOR_HOST,
                    List.of(),
                    "."),
                new PipelineReleaseDeployment.Entry(
                    "py-worker-read",
                    "py-worker",
                    PipelineReleaseDeployment.RUNTIME_PYTHON313,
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
            "order-py",
            "sha256:" + "1".repeat(64),
            "1.0.0",
            "py-worker",
            List.of(artifact),
            deployment);

        assertTrue(PipelineReleaseDeployment.isPolyglotProfile(
            PipelineReleaseDeployment.PROFILE_AWS_DURABLE_PYTHON313_POLYGLOT_HOST_V1));
        assertTrue(PipelineReleaseDeployment.isPolyglotPython313Profile(
            PipelineReleaseDeployment.PROFILE_AWS_DURABLE_PYTHON313_POLYGLOT_HOST_V1));
        assertTrue(PipelineReleaseDeployment.isPolyglotRuntime(PipelineReleaseDeployment.RUNTIME_PYTHON313));
        assertEquals(PipelineReleaseDeployment.RUNTIME_PYTHON313,
            PipelineReleaseDeployment.expectedPolyglotRuntime(
                PipelineReleaseDeployment.PROFILE_AWS_DURABLE_PYTHON313_POLYGLOT_HOST_V1));
        assertDoesNotThrow(() -> validator.validateHosted(release));
        assertDoesNotThrow(() -> validator.validate(release, classFreeContract()));
        assertEquals(PipelineReleaseDeployment.WORKER_PROTOCOL_POLYGLOT_HOST_V1, deployment.effectiveWorkerProtocol());

        Path zipPath = temp.resolve("worker.zip");
        Path truthDir = temp.resolve("truth");
        Files.createDirectories(truthDir);
        byte[] contractBytes = "{\"schemaVersion\":3}".getBytes(StandardCharsets.UTF_8);
        byte[] readQueriesBytes = "{\"schemaVersion\":1,\"queries\":[]}".getBytes(StandardCharsets.UTF_8);
        Files.write(truthDir.resolve("pipeline-contract.json"), contractBytes);
        Files.write(truthDir.resolve("read-queries.json"), readQueriesBytes);
        writeZip(zipPath, Map.of(
            "index.py", "def handler(event, context):\n    return {'statusCode': 200}\n".getBytes(StandardCharsets.UTF_8),
            "connector.py", "handler = create_connector_lambda_handler(Connectors())\n".getBytes(StandardCharsets.UTF_8),
            "read.py", "from app.read_impl import run_read as handler\n".getBytes(StandardCharsets.UTF_8),
            "META-INF/pipeline/pipeline-contract.json", contractBytes,
            "META-INF/pipeline/read-queries.json", readQueriesBytes));

        assertDoesNotThrow(() -> new PipelineReleasePackageVerifier().verify(release, Map.of("py-worker", zipPath), truthDir));

        // Missing handler module fails closed.
        Path brokenZip = temp.resolve("broken.zip");
        writeZip(brokenZip, Map.of(
            "index.py", "def handler(event, context): return {}\n".getBytes(StandardCharsets.UTF_8),
            "META-INF/pipeline/pipeline-contract.json", contractBytes,
            "META-INF/pipeline/read-queries.json", readQueriesBytes));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReleasePackageVerifier().verify(release, Map.of("py-worker", brokenZip), truthDir));

        // Non-empty module missing handler symbol fails closed.
        Path missingSymbolZip = temp.resolve("missing-symbol.zip");
        writeZip(missingSymbolZip, Map.of(
            "index.py", "def other_fn(event, context): return {}\n".getBytes(StandardCharsets.UTF_8),
            "connector.py", "def handler(event, context): return {}\n".getBytes(StandardCharsets.UTF_8),
            "read.py", "def handler(event, context): return {}\n".getBytes(StandardCharsets.UTF_8),
            "META-INF/pipeline/pipeline-contract.json", contractBytes,
            "META-INF/pipeline/read-queries.json", readQueriesBytes));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReleasePackageVerifier().verify(release, Map.of("py-worker", missingSymbolZip), truthDir));

        // read-queries.json presence without read-query entry fails closed.
        var noReadRelease = new PipelineReleaseDescriptor(
            2, "order-py", "sha256:" + "1".repeat(64), "1.0.0", "py-worker", List.of(artifact),
            new PipelineReleaseDeployment(
                PipelineReleaseDeployment.PROFILE_AWS_DURABLE_PYTHON313_POLYGLOT_HOST_V1,
                List.of(deployment.entries().getFirst()), List.of(), null,
                PipelineReleaseDeployment.WORKER_PROTOCOL_POLYGLOT_HOST_V1));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReleasePackageVerifier().verify(noReadRelease, Map.of("py-worker", zipPath), truthDir));

        // Store-recovery evidence parity enforced on python3.13 entries too.
        var storeRelease = new PipelineReleaseDescriptor(
            2, "order-py", "sha256:" + "1".repeat(64), "1.0.0", "py-worker", List.of(artifact),
            new PipelineReleaseDeployment(
                PipelineReleaseDeployment.PROFILE_AWS_DURABLE_PYTHON313_POLYGLOT_HOST_V1,
                List.of(
                    new PipelineReleaseDeployment.Entry(
                        "py-worker", "py-worker", PipelineReleaseDeployment.RUNTIME_PYTHON313,
                        ".", "index.handler",
                        PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_HOST,
                        List.of(), "."),
                    new PipelineReleaseDeployment.Entry(
                        "py-worker-conn", "py-worker", PipelineReleaseDeployment.RUNTIME_PYTHON313,
                        ".", "connector.handler",
                        PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_CONNECTOR_HOST,
                        List.of("b-store"), ".")),
                List.of(new PipelineReleaseDeployment.Binding("b-store", PipelineReleaseRuntimeCapabilities.COMMAND_EFFECT_DYNAMODB)),
                null,
                PipelineReleaseDeployment.WORKER_PROTOCOL_POLYGLOT_HOST_V1));
        Path noReadTruth = temp.resolve("truth-no-read");
        Files.createDirectories(noReadTruth);
        Files.write(noReadTruth.resolve("pipeline-contract.json"), contractBytes);
        Path storeZip = temp.resolve("store.zip");
        writeZip(storeZip, Map.of(
            "index.py", "def handler(event, context): return {}\n".getBytes(StandardCharsets.UTF_8),
            "connector.py", "def handler(event, context): return {}\n".getBytes(StandardCharsets.UTF_8),
            "META-INF/pipeline/pipeline-contract.json", contractBytes));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReleasePackageVerifier().verify(storeRelease, Map.of("py-worker", storeZip), noReadTruth));
    }

    @Test
    void rejectsCommentedDocstringIndentedAliasedZeroBytePyAndMalformedReadQueries(@TempDir Path temp) throws IOException {
        var artifact = new PipelineReleaseArtifactDescriptor(
            "py-worker", "lambda-zip", "file://" + temp.resolve("w.zip").toAbsolutePath(), SHA_A,
            List.of("Validate Order"), List.of("local", "rest"));
        var release = new PipelineReleaseDescriptor(
            2, "order-py", "sha256:" + "1".repeat(64), "1.0.0", "py-worker", List.of(artifact),
            new PipelineReleaseDeployment(
                PipelineReleaseDeployment.PROFILE_AWS_DURABLE_PYTHON313_POLYGLOT_HOST_V1,
                List.of(new PipelineReleaseDeployment.Entry(
                    "py-worker", "py-worker", PipelineReleaseDeployment.RUNTIME_PYTHON313, ".", "index.handler",
                    PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_HOST, List.of(), ".")),
                List.of(), null,
                PipelineReleaseDeployment.WORKER_PROTOCOL_POLYGLOT_HOST_V1));
        Path truthDir = temp.resolve("truth");
        Files.createDirectories(truthDir);
        byte[] contractBytes = "{\"schemaVersion\":3}".getBytes(StandardCharsets.UTF_8);
        Files.write(truthDir.resolve("pipeline-contract.json"), contractBytes);

        // Commented-out and docstring-only definitions must fail closed.
        for (String sneaky : List.of(
            "# def handler(event, context): pass\n# handler = lambda e, c: {}\n",
            "\"\"\"\ndef handler(event, context):\n    return {}\nhandler = lambda e, c: {}\n\"\"\"\n",
            "'''\ndef handler(event, context): pass\n'''\n",
            "class Box:\n    def handler(self, event, context):\n        return {}\n",
            "from app import handler as something_else\n",
            "if handler == None:\n    pass\n")) {
            Path sneakyZip = temp.resolve("sneaky-" + Math.abs(sneaky.hashCode()) + ".zip");
            writeZip(sneakyZip, Map.of(
                "index.py", sneaky.getBytes(StandardCharsets.UTF_8),
                "META-INF/pipeline/pipeline-contract.json", contractBytes));
            assertThrows(IllegalArgumentException.class,
                () -> new PipelineReleasePackageVerifier().verify(release, Map.of("py-worker", sneakyZip), truthDir),
                "Must reject non-exported Python source:\n" + sneaky);
        }

        // Package __init__.py takes precedence over sibling module .py in Python:
        // 0-byte index/__init__.py MUST fail closed even when index.py defines handler.
        Path zeroPkgZip = temp.resolve("zero-pkg.zip");
        writeZip(zeroPkgZip, Map.of(
            "index/__init__.py", new byte[0],
            "index.py", "def handler(event, context): return {}\n".getBytes(StandardCharsets.UTF_8),
            "META-INF/pipeline/pipeline-contract.json", contractBytes));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReleasePackageVerifier().verify(release, Map.of("py-worker", zeroPkgZip), truthDir));

        // Non-empty index/__init__.py lacking handler MUST fail closed even when index.py defines handler.
        Path shadowingPkgZip = temp.resolve("shadowing-pkg.zip");
        writeZip(shadowingPkgZip, Map.of(
            "index/__init__.py", "VERSION = '1.0'\n".getBytes(StandardCharsets.UTF_8),
            "index.py", "def handler(event, context): return {}\n".getBytes(StandardCharsets.UTF_8),
            "META-INF/pipeline/pipeline-contract.json", contractBytes));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReleasePackageVerifier().verify(release, Map.of("py-worker", shadowingPkgZip), truthDir));

        // 0-byte index.py (without index/__init__.py) MUST fail closed.
        Path zeroModuleZip = temp.resolve("zero-module.zip");
        writeZip(zeroModuleZip, Map.of(
            "index.py", new byte[0],
            "META-INF/pipeline/pipeline-contract.json", contractBytes));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReleasePackageVerifier().verify(release, Map.of("py-worker", zeroModuleZip), truthDir));

        // Module-level indented fallback handlers (try/except, if/else, multi-line import) MUST pass,
        // while defs/assignments nested inside class/def MUST still fail closed.
        for (String validModuleScope : List.of(
            "try:\n    from fast_app import handler\nexcept ImportError:\n    def handler(event, context):\n        return {}\n",
            "if True:\n    handler = lambda event, context: {'statusCode': 200}\n",
            "from app import (\n    helper,\n    handler,\n)\n",
            "import app_mod as handler\n")) {
            Path okZip = temp.resolve("module-scope-" + Math.abs(validModuleScope.hashCode()) + ".zip");
            writeZip(okZip, Map.of(
                "index.py", validModuleScope.getBytes(StandardCharsets.UTF_8),
                "META-INF/pipeline/pipeline-contract.json", contractBytes));
            assertDoesNotThrow(
                () -> new PipelineReleasePackageVerifier().verify(release, Map.of("py-worker", okZip), truthDir),
                "Must accept module-scope handler:\n" + validModuleScope);
        }
        Path nestedDefZip = temp.resolve("nested-def.zip");
        writeZip(nestedDefZip, Map.of(
            "index.py", "def outer():\n    def handler(event, context):\n        return {}\n    handler = lambda e, c: {}\n".getBytes(StandardCharsets.UTF_8),
            "META-INF/pipeline/pipeline-contract.json", contractBytes));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReleasePackageVerifier().verify(release, Map.of("py-worker", nestedDefZip), truthDir));

        // Malformed read-queries.json fails StrictJsonReader.
        var readRelease = new PipelineReleaseDescriptor(
            2, "order-py", "sha256:" + "1".repeat(64), "1.0.0", "py-worker", List.of(artifact),
            new PipelineReleaseDeployment(
                PipelineReleaseDeployment.PROFILE_AWS_DURABLE_PYTHON313_POLYGLOT_HOST_V1,
                List.of(
                    release.deployment().entries().getFirst(),
                    new PipelineReleaseDeployment.Entry(
                        "py-worker-read", "py-worker", PipelineReleaseDeployment.RUNTIME_PYTHON313, ".", "read.handler",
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
            "index.py", "def handler(event, context): return {}\n".getBytes(StandardCharsets.UTF_8),
            "read.py", "def handler(event, context): return {}\n".getBytes(StandardCharsets.UTF_8),
            "META-INF/pipeline/pipeline-contract.json", contractBytes,
            "META-INF/pipeline/read-queries.json", badRq));
        assertThrows(IllegalArgumentException.class,
            () -> new PipelineReleasePackageVerifier().verify(readRelease, Map.of("py-worker", badRqZip), badRqTruth));
    }

    @Test
    void rejectsCrossRuntimeMismatchConnectorGapsClientClassAndBindingLeaks() {
        var artifact = new PipelineReleaseArtifactDescriptor(
            "py-worker", "lambda-zip", "file:///tmp/worker.zip", SHA_A,
            List.of("Settle"), List.of("local", "rest"));
        var primary = new PipelineReleaseDeployment.Entry(
            "py-worker", "py-worker", PipelineReleaseDeployment.RUNTIME_PYTHON313, ".", "index.handler",
            PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_HOST, List.of(), ".");
        var primaryOnly = new PipelineReleaseDescriptor(
            2, "order-py", "sha256:" + "1".repeat(64), "1.0.0", "py-worker", List.of(artifact),
            new PipelineReleaseDeployment(
                PipelineReleaseDeployment.PROFILE_AWS_DURABLE_PYTHON313_POLYGLOT_HOST_V1,
                List.of(primary), List.of(), null,
                PipelineReleaseDeployment.WORKER_PROTOCOL_POLYGLOT_HOST_V1));

        // Cross-runtime mismatch: nodejs22.x under python313 profile and python3.13 under nodejs22 profile.
        assertThrows(IllegalArgumentException.class, () -> validator.validateHosted(new PipelineReleaseDescriptor(
            2, "order-py", "sha256:" + "1".repeat(64), "1.0.0", "py-worker", List.of(artifact),
            new PipelineReleaseDeployment(
                PipelineReleaseDeployment.PROFILE_AWS_DURABLE_PYTHON313_POLYGLOT_HOST_V1,
                List.of(new PipelineReleaseDeployment.Entry(
                    "py-worker", "py-worker", PipelineReleaseDeployment.RUNTIME_NODEJS22, ".", "index.handler",
                    PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_HOST, List.of(), ".")),
                List.of(), null))));
        assertThrows(IllegalArgumentException.class, () -> validator.validateHosted(new PipelineReleaseDescriptor(
            2, "order-ts", "sha256:" + "1".repeat(64), "1.0.0", "py-worker", List.of(artifact),
            new PipelineReleaseDeployment(
                PipelineReleaseDeployment.PROFILE_AWS_DURABLE_NODEJS22_POLYGLOT_HOST_V1,
                List.of(primary), List.of(), null))));

        // Wrong workerProtocol on python313 profile.
        assertThrows(IllegalArgumentException.class, () -> validator.validateHosted(new PipelineReleaseDescriptor(
            2, "order-py", "sha256:" + "1".repeat(64), "1.0.0", "py-worker", List.of(artifact),
            new PipelineReleaseDeployment(
                PipelineReleaseDeployment.PROFILE_AWS_DURABLE_PYTHON313_POLYGLOT_HOST_V1,
                List.of(primary), List.of(), null,
                PipelineReleaseDeployment.WORKER_PROTOCOL_REST_V1))));

        // Invalid Python handler identifiers (path traversal or hyphenated module name).
        for (String badHandler : List.of("../escape.handler", "bad-mod.handler", "index.", ".handler", "index")) {
            assertThrows(IllegalArgumentException.class, () -> validator.validateHosted(new PipelineReleaseDescriptor(
                2, "order-py", "sha256:" + "1".repeat(64), "1.0.0", "py-worker", List.of(artifact),
                new PipelineReleaseDeployment(
                    PipelineReleaseDeployment.PROFILE_AWS_DURABLE_PYTHON313_POLYGLOT_HOST_V1,
                    List.of(new PipelineReleaseDeployment.Entry(
                        "py-worker", "py-worker", PipelineReleaseDeployment.RUNTIME_PYTHON313, ".", badHandler,
                        PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_HOST, List.of(), ".")),
                    List.of(), null))));
        }

        // Top-level & nested parallel arm polyglot.connector require connector entry.
        var parallelConnContract = new PipelineContractDescriptor(
            3, "order-py", "sha256:" + "1".repeat(64), "hash", "FUNCTION", "REST", null, false, "MONOLITH",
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

        // Non-blank clientClass rejected.
        var clientClassContract = new PipelineContractDescriptor(
            3, "order-py", "sha256:" + "1".repeat(64), "hash", "FUNCTION", "REST", null, false, "MONOLITH",
            List.of(new PipelineBundleStepDescriptor(0, "Settle", "internal", "ONE_TO_ONE",
                "OrderInput", "OrderOutput", "", "com.example.Client", Map.of())),
            new PipelineBundleCapabilities(true, List.of("rest")),
            Map.of(
                "OrderInput", Map.of("kind", "record", "definitionFingerprint", "fp-in"),
                "OrderOutput", Map.of("kind", "record", "definitionFingerprint", "fp-out")),
            "fp-cat", null, List.of(), List.of(), List.of(), Map.of(), null);
        assertThrows(IllegalArgumentException.class, () -> validator.validate(primaryOnly, clientClassContract));

        // Pure *-fn entry must carry zero bindingIds.
        var bindingOnPure = new PipelineReleaseDescriptor(
            2, "order-py", "sha256:" + "1".repeat(64), "1.0.0", "py-worker", List.of(artifact),
            new PipelineReleaseDeployment(
                PipelineReleaseDeployment.PROFILE_AWS_DURABLE_PYTHON313_POLYGLOT_HOST_V1,
                List.of(new PipelineReleaseDeployment.Entry(
                    "py-worker", "py-worker", PipelineReleaseDeployment.RUNTIME_PYTHON313, ".", "index.handler",
                    PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_HOST, List.of("b1"), ".")),
                List.of(new PipelineReleaseDeployment.Binding("b1", "custom.binding")), null,
                PipelineReleaseDeployment.WORKER_PROTOCOL_POLYGLOT_HOST_V1));
        assertThrows(IllegalArgumentException.class, () -> validator.validate(bindingOnPure, classFreeContract()));
    }

    private static PipelineContractDescriptor classFreeContract() {
        return new PipelineContractDescriptor(
            3, "order-py", "sha256:" + "1".repeat(64), "hash", "FUNCTION", "REST", null, false, "MONOLITH",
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
