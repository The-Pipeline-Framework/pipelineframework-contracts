/*
 * Copyright (c) 2026 Mariano Barcia
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.pipelineframework.tpl;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pipelineframework.config.pipeline.PipelineYamlConfigLocator;
import org.pipelineframework.config.pipeline.PipelineYamlDocumentLoader;
import org.pipelineframework.config.source.SourceManifest;
import org.pipelineframework.config.source.SourceSpan;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Focused regression coverage for all CodeRabbit findings and syntax invariants on PR #75.
 */
class TplCodeRabbitRegressionTest {

    @TempDir
    Path tempDir;

    @Test
    void lexerHandlesDurationBoundsOverflowLocaleStrictUnicodeEscapesAndAustereRejections() {
        SourceSpan span = SourceSpan.point("test.tpl", 1, 1);

        assertThrows(TplDiagnosticException.class,
            () -> TplLexer.parseDurationToIso("9223372036854775808s", span));

        assertEquals("PT3S", TplLexer.parseDurationToIso("1s2s", span));
        assertThrows(TplDiagnosticException.class,
            () -> TplLexer.parseDurationToIso("9223372036854775807s9223372036854775807s3s", span));

        assertEquals("PT10000000000000000.001S", TplLexer.parseDurationToIso("10000000000000000s1ms", span));
        assertEquals("PT10000000000000002.5S", TplLexer.parseDurationToIso("10000000000000000s2500ms", span));

        Locale prevFormat = Locale.getDefault(Locale.Category.FORMAT);
        try {
            Locale.setDefault(Locale.Category.FORMAT, Locale.forLanguageTag("ar-EG-u-nu-arab"));
            assertEquals("PT0.005S", TplLexer.parseDurationToIso("5ms", span));
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, prevFormat);
        }

        List<TplToken> ok = TplLexer.tokenize("ok.tpl", "\"\\u0041\"");
        assertEquals("A", ok.get(0).text());
        assertThrows(TplDiagnosticException.class, () -> TplLexer.tokenize("bad.tpl", "\"\\u+041\""));
        assertThrows(TplDiagnosticException.class, () -> TplLexer.tokenize("bad2.tpl", "\"\\u-041\""));

        // Austere lexer rejections: tabs, inconsistent indent, braces, =>, |>, ->, |, ;
        TplDiagnosticException tabErr = assertThrows(TplDiagnosticException.class,
            () -> TplLexer.tokenize("tabs.tpl", "record A\n\tid: string\n"));
        assertTrue(tabErr.getMessage().contains("Tabs are not allowed"), tabErr.getMessage());

        TplDiagnosticException indentErr = assertThrows(TplDiagnosticException.class,
            () -> TplLexer.tokenize("bad-indent.tpl", "record A\n    id: string\n  name: string\n"));
        assertTrue(indentErr.getMessage().contains("Inconsistent indentation"), indentErr.getMessage());

        assertThrows(TplDiagnosticException.class, () -> TplLexer.tokenize("brace.tpl", "record A { id: string }"));
        assertThrows(TplDiagnosticException.class, () -> TplLexer.tokenize("fat.tpl", "a => b"));
        assertThrows(TplDiagnosticException.class, () -> TplLexer.tokenize("pipe.tpl", "a |> b"));
        assertThrows(TplDiagnosticException.class, () -> TplLexer.tokenize("arrow.tpl", "a -> b"));
        assertThrows(TplDiagnosticException.class, () -> TplLexer.tokenize("semi.tpl", "module a;"));
    }

    @Test
    void sourceSpanAndSourceManifestEnforceCoordinateAndDigestInvariants() {
        assertThrows(IllegalArgumentException.class, () -> new SourceSpan("pipeline.tpl", 1, 3, 2, 0));
        assertDoesNotThrow(() -> new SourceSpan("pipeline.tpl", 1, 3, 2, 1));

        SourceManifest.Entry e1 = new SourceManifest.Entry("a.tpl", SourceManifest.EntryKind.INCLUDE, "1".repeat(64));
        SourceManifest.Entry e2 = new SourceManifest.Entry("b.tpl", SourceManifest.EntryKind.INCLUDE, "2".repeat(64));

        assertThrows(IllegalArgumentException.class,
            () -> new SourceManifest("root.tpl", List.of(e1), "unrelated"));

        SourceManifest.Entry conflicting = new SourceManifest.Entry("a.tpl", SourceManifest.EntryKind.INCLUDE, "9".repeat(64));
        assertThrows(IllegalArgumentException.class,
            () -> SourceManifest.of("root.tpl", List.of(e1, conflicting)));

        SourceManifest twoEntries = SourceManifest.of("root.tpl", List.of(e1, e2));
        SourceManifest craftedSingle = SourceManifest.of("root.tpl", List.of(
            new SourceManifest.Entry("a.tpl=" + "1".repeat(64) + "\nINCLUDE:b.tpl",
                SourceManifest.EntryKind.INCLUDE, "2".repeat(64))));
        assertNotEquals(twoEntries.combinedDigest(), craftedSingle.combinedDigest());
    }

    @Test
    void namingPreservesConnectorPrefixAndNormalizesProcessPrefixCaseInsensitively() {
        assertEquals("Alpha Checks Run", TplNaming.deriveOperationStepName("alpha", "checks.Run"));
        assertEquals("Beta Checks Run", TplNaming.deriveOperationStepName("beta", "checks.Run"));
        assertEquals("Github Observe Ci", TplNaming.deriveOperationStepName("github", "observe.ci"));

        assertEquals("validate", TplNaming.normalizeStepToken("Process Validate"));
        assertEquals("validate", TplNaming.normalizeStepToken("process validate"));
        assertEquals("validate", TplNaming.normalizeStepToken("ProcessValidate"));
        assertEquals("processing", TplNaming.normalizeStepToken("processing"));
        assertEquals("processing", TplNaming.normalizeStepToken("Processing"));
    }

    @Test
    void locatorAndDocumentLoaderHandleClasspathAmbiguityAndYamlStreamSniffing() throws Exception {
        Path dir = Files.createDirectory(tempDir.resolve("cp-both"));
        Files.writeString(dir.resolve("pipeline.tpl"), "record A\n  id: string\npipeline of A: main\n  echo A\n");
        Files.writeString(dir.resolve("pipeline.yaml"), "version: 3\nbasePackage: com.example\nsteps: []\n");
        try (URLClassLoader loader = new URLClassLoader(new URL[] { dir.toUri().toURL() }, null)) {
            PipelineYamlConfigLocator locator = new PipelineYamlConfigLocator();
            assertThrows(IllegalStateException.class, () -> locator.locateResource(loader));
        }

        String yamlDoc = """
            use case: x
            basePackage: com.example
            steps: []
            """;
        PipelineYamlDocumentLoader loader = new PipelineYamlDocumentLoader();
        Object fromStream = loader.load(new ByteArrayInputStream(yamlDoc.getBytes(StandardCharsets.UTF_8)));
        Object fromReader = loader.load(new StringReader(yamlDoc));
        assertInstanceOf(Map.class, fromStream);
        assertEquals("x", ((Map<?, ?>) fromStream).get("use case"));
        assertEquals("x", ((Map<?, ?>) fromReader).get("use case"));
    }

    @Test
    void moduleResolverRejectsStreamIncludesInConstraintsAndBoundaryOptions() {
        String inConstraint = """
            wrap Code = string (pattern = include("./pat.txt"))
            pipeline of Code: main
              echo Code
            """;
        TplDiagnosticException cErr = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("stream.tpl", inConstraint));
        assertTrue(cErr.getMessage().contains("not supported when loading TPL from a stream"), cErr.getMessage());

        String inBoundary = """
            source inbox = object.s3
            record A
              id: string
            pipeline of A: main
              from inbox (note = include("./note.txt"))
              echo A
            """;
        TplDiagnosticException bErr = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("stream.tpl", inBoundary));
        assertTrue(bErr.getMessage().contains("not supported when loading TPL from a stream"), bErr.getMessage());
    }

    @Test
    void parserHandlesDigitLedImportsConstraintsNestedListsNullableElementsBoundariesSignedIntDepthAndRemovedModifiers() throws Exception {
        Path importDir = Files.createDirectories(tempDir.resolve("imports/types"));
        Files.writeString(importDir.resolve("2.tpl"), "record Two\n  id: string\n");
        Path root = tempDir.resolve("imports/pipeline.tpl");
        Files.writeString(root, """
            import ./types/2.tpl
            pipeline of Two: main
              echo Two
            """);
        assertDoesNotThrow(() -> TplCompilerFrontend.compile(root));

        String fieldConstraints = """
            record R
              x: string (minLength = 1)
              y: string
              z: string (minLength = 1, maxLength = 5)
              w?: string
            pipeline of R: main
              echo R
            """;
        assertDoesNotThrow(() -> TplCompilerFrontend.compileString("constraints.tpl", fieldConstraints));

        String deepList = "record R\n  xs: " + "list<".repeat(5000) + "string" + ">".repeat(5000) + "\n";
        assertThrows(TplDiagnosticException.class, () -> TplParser.parse("deep-list.tpl", deepList));

        assertThrows(TplDiagnosticException.class,
            () -> TplParser.parse("null-elem.tpl", "record R\n  tags: list<string?>\n"));

        assertThrows(TplDiagnosticException.class,
            () -> TplParser.parse("star-field.tpl", "record R\n  tags: string*\n"));

        // Inverted boundary kinds rejected
        assertThrows(TplDiagnosticException.class, () -> TplParser.parse("inv1.tpl", """
            record A
              id: string
            pipeline of A: main
              from checkpoint pub
              echo A
            """));
        assertThrows(TplDiagnosticException.class, () -> TplParser.parse("inv2.tpl", """
            record A
              id: string
            pipeline of A: main
              echo A
              to subscription pub
            """));

        // before/after and legacy 'aspect' keyword rejected cleanly
        TplDiagnosticException beforeErr = assertThrows(TplDiagnosticException.class, () -> TplParser.parse("before.tpl", """
            record A
              id: string
            pipeline of A: main
              echo A before persist
            """));
        assertTrue(beforeErr.getMessage().contains("and <plugin>"), beforeErr.getMessage());

        TplDiagnosticException aspectErr = assertThrows(TplDiagnosticException.class, () -> TplParser.parse("aspect.tpl", """
            aspect persist = com.example.PersistenceService
            """));
        assertTrue(aspectErr.getMessage().contains("plugin"), aspectErr.getMessage());

        // Long.MIN_VALUE parses cleanly; out-of-range throws TplDiagnosticException
        TplAst.TplFile minLongFile = TplParser.parse("min-long.tpl", """
            connector c = acme.c@1 (limit = -9223372036854775808)
            """);
        TplAst.IntVal minVal = assertInstanceOf(TplAst.IntVal.class, minLongFile.connectors().get(0).config().get("limit"));
        assertEquals(Long.MIN_VALUE, minVal.value());
        assertThrows(TplDiagnosticException.class,
            () -> TplParser.parse("over-long.tpl", "connector c = acme.c@1 (limit = 9223372036854775808)\n"));

        // Excessive value nesting rejected with TplDiagnosticException (not StackOverflowError)
        String deepNesting = "connector c = acme.c@1 (v = " + "[".repeat(300) + "1" + "]".repeat(300) + ")\n";
        assertThrows(TplDiagnosticException.class, () -> TplParser.parse("deep-val.tpl", deepNesting));
    }

    @Test
    @SuppressWarnings("unchecked")
    void lowererEnforcesDuplicateIntegrityTypeChecksReservedKeysPositionalArgsVersionsRepeatedAndPlugins() {
        // Duplicate source and publish names rejected
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("dup-src.tpl", """
            source s = object.s3
            source s = object.s3
            record A
              id: string
            pipeline of A: main
              echo A
            """));
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("dup-pub.tpl", """
            publish p = object.s3
            publish p = object.s3
            record A
              id: string
            pipeline of A: main
              echo A
            """));

        // First-stage local pipeline call validates incoming type
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("bad-call-in.tpl", """
            record A
              id: string
            record B
              id: string
            record C
              id: string
            pipeline of C: child
              echo B
            pipeline of C: main
              pipeline A using child
            """));

        // Block alias conflicting with local pipeline rejected
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("alias-clash.tpl", """
            use block acme/child
            record A
              id: string
            pipeline of A: child
              echo A
            pipeline of A: main
              pipeline A using child
            """));

        // Reserved step field in params rejected
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("reserved-key.tpl", """
            record A
              id: string
            pipeline of A: main
              verify A (name = "Different")
            """));

        // Positional args in await transport and call values rejected
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("pos-transport.tpl", """
            record A
              id: string
            pipeline of A: main
              echo A
                await (transport = kafka("events"), correlation = interactionId, timeout = 1h)
            """));
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("pos-call.tpl", """
            connector c = acme.c@1 (policy = custom("raw"))
            record A
              id: string
            pipeline of A: main
              echo A
            """));

        // Terminal arm flow returning wrong type rejected
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("bad-term-out.tpl", """
            record A
              id: string
            record Wrong
              id: string
            record Expected
              id: string
            union U
              a: A
            pipeline of Wrong: produceWrong
              echo A
            pipeline of Expected: main
              match U
                a:
                  pipeline A using produceWrong
                    terminal
            """));

        // Pipeline call whose output contradicts enclosing pipeline output rejected
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("bad-call-out.tpl", """
            record A
              id: string
            record C
              id: string
            record D
              id: string
            pipeline of C: child
              echo A
            pipeline of D: main
              pipeline A using child
            """));

        // Side-effect step whose next stage expects different type rejected
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("bad-se-out.tpl", """
            record A
              id: string
            record B
              id: string
            pipeline of B: main
              audit A (sideEffect = true)
            """));

        // Invalid explicit operationVersion rejected (overflow / non-int)
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("bad-ver-overflow.tpl", """
            connector gh = github.api@1
            record A
              id: string
            pipeline of A: main
              query A (using = "gh", operation = "get", operationVersion = 4294967297)
            """));
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("bad-ver-str.tpl", """
            connector gh = github.api@1
            record A
              id: string
            pipeline of A: main
              query A (using = "gh", operation = "get", operationVersion = "1")
            """));

        // Duplicate union discriminator rejected
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("dup-union.tpl", """
            record A
              id: string
            record B
              id: string
            union U
              ready: A
              ready: B
            pipeline of A: main
              echo A
            """));

        // Optional repeated field keeps presence=OPTIONAL and rejects non-item constraints
        var compiled = TplCompilerFrontend.compileString("opt-rep.tpl", """
            record R
              tags?: list<string>[1..5]
            pipeline of R: main
              echo R
            """);
        Map<String, Object> types = (Map<String, Object>) compiled.document().get("types");
        Map<String, Object> recR = (Map<String, Object>) types.get("R");
        List<Map<String, Object>> fields = (List<Map<String, Object>>) recR.get("fields");
        assertEquals("OPTIONAL", fields.get(0).get("presence"));
        assertEquals("string", fields.get(0).get("repeated"));

        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("bad-rep-constraint.tpl", """
            record R
              tags: list<string> (pattern = "[a-z]+")
            pipeline of R: main
              echo R
            """));

        // Boundary on child pipeline rejected
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("child-boundary.tpl", """
            source inbox = object.s3
            record A
              id: string
            pipeline of A: child
              from inbox
              echo A
            pipeline of A: main
              pipeline A using child
            """));

        // Plugin on step sharing normalized name with unattached step in another pipeline rejected
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("plugin-bleed.tpl", """
            plugin persist = com.example.PersistencePlugin
            record A
              id: string
            pipeline of A: child
              validate A and persist
            pipeline of A: main
              validate A
              pipeline A using child
            """));
    }

    @Test
    @SuppressWarnings("unchecked")
    void round2AndRound3RegressionChecksCoverSniffingEscapesUnionMappingsBoundariesRecurseTerminalVersionsAndIntBoxing() {
        PipelineYamlDocumentLoader loader = new PipelineYamlDocumentLoader();

        // 1. load(stream, null) supplies synthetic source name "<stream>.tpl"
        String simpleTpl = "pipeline of string: main\n  echo string\n";
        Map<String, Object> nullNameDoc = (Map<String, Object>) loader.load(
            new ByteArrayInputStream(simpleTpl.getBytes(StandardCharsets.UTF_8)), null);
        assertEquals(3, nullNameDoc.get("version"));

        // 2. Streaming pipeline header recognized as TPL from anonymous stream & reader
        String streamTpl = "pipeline of string*: main\n  split string\n";
        assertEquals(3, ((Map<?, ?>) loader.load(new ByteArrayInputStream(streamTpl.getBytes(StandardCharsets.UTF_8)))).get("version"));
        assertEquals(3, ((Map<?, ?>) loader.load(new StringReader(streamTpl))).get("version"));

        // 3. Non-TPL YAML starting with 'pipeline foo: bar' stays YAML
        String yamlPipe = "pipeline foo: bar\nbasePackage: com.example\nsteps: []\n";
        assertEquals("bar", ((Map<?, ?>) loader.load(new StringReader(yamlPipe))).get("pipeline foo"));

        // 4. Plain YAML key containing an apostrophe stays YAML
        String yamlApostrophe = "source Bob's: x\n";
        assertEquals("x", ((Map<?, ?>) loader.load(new ByteArrayInputStream(yamlApostrophe.getBytes(StandardCharsets.UTF_8)))).get("source Bob's"));

        // 5. Durations exceeding java.time.Duration range rejected at lex time
        SourceSpan span = SourceSpan.point("dur.tpl", 1, 1);
        assertEquals("PT1H30M", TplLexer.parseDurationToIso("1h30m", span));
        assertThrows(TplDiagnosticException.class, () -> TplLexer.parseDurationToIso("99999999999999999d", span));
        assertThrows(TplDiagnosticException.class, () -> TplLexer.parseDurationToIso("9223372036854775807h", span));

        // 6. Deeply nested match rejected with TplDiagnosticException (not StackOverflowError)
        StringBuilder deepMatch = new StringBuilder("pipeline of A: main\n");
        for (int i = 0; i < 160; i++) {
            deepMatch.append("  ".repeat(2 * i + 1)).append("match U\n");
            deepMatch.append("  ".repeat(2 * i + 2)).append("a:\n");
        }
        deepMatch.append("  ".repeat(321)).append("echo A\n");
        TplDiagnosticException deepEx = assertThrows(TplDiagnosticException.class,
            () -> TplParser.parse("deep-match.tpl", deepMatch.toString()));
        assertTrue(deepEx.getMessage().contains("Nested match exceeds maximum supported depth"), deepEx.getMessage());

        // 7. Escape backslash followed by physical LF reports valid 1-based column
        TplDiagnosticException lfEsc = assertThrows(TplDiagnosticException.class,
            () -> TplParser.parse("lf-esc.tpl", "app \"hello\\\nworld\"\n"));
        assertEquals(1, lfEsc.span().startLine());
        assertTrue(lfEsc.span().startColumn() >= 1, "Expected 1-based column, got: " + lfEsc.span());

        // 8. Union mapping clause preserved through AST and lowering
        var unionMapped = TplCompilerFrontend.compileString("union-map.tpl", """
            record A
              id: string
            union U
              a: A
              mapping rest to com.acme.UDto
            pipeline of U: main
              echo U
            """);
        Map<String, Object> uType = (Map<String, Object>) ((Map<String, Object>) unionMapped.document().get("types")).get("U");
        Map<String, Object> uMappings = (Map<String, Object>) uType.get("mappings");
        assertNotNull(uMappings);
        assertEquals("com.acme.UDto", ((Map<String, Object>) uMappings.get("rest")).get("type"));

        // 9. Subscription & checkpoint boundaries
        var subAndCp = TplCompilerFrontend.compileString("boundaries.tpl", """
            record A
              id: string
            pipeline of A: main
              from subscription orders via com.acme.OrderMapper
              echo A
              to checkpoint done (idempotencyKeyFields = ["id"])
            """);
        Map<String, Object> inMap = (Map<String, Object>) subAndCp.document().get("input");
        Map<String, Object> subMap = (Map<String, Object>) inMap.get("subscription");
        assertEquals("orders", subMap.get("publication"));
        assertEquals("com.acme.OrderMapper", subMap.get("mapper"));
        Map<String, Object> outMap = (Map<String, Object>) subAndCp.document().get("output");
        Map<String, Object> cpMap = (Map<String, Object>) outMap.get("checkpoint");
        assertEquals("done", cpMap.get("publication"));
        assertEquals(List.of("id"), cpMap.get("idempotencyKeyFields"));

        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("bad-sub.tpl", """
            record A
              id: string
            pipeline of A: main
              from subscription orders (extra = 1)
              echo A
            """));
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("bad-cp.tpl", """
            record A
              id: string
            pipeline of A: main
              echo A
              to checkpoint done via com.acme.M
            """));
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("scalar-cp-keys.tpl", """
            record A
              id: string
            pipeline of A: main
              echo A
              to checkpoint done (idempotencyKeyFields = "id")
            """));

        // 10. Boundary options cannot override structural fields
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("override-from.tpl", """
            source inbox = object.s3
            source archive = object.s3
            record A
              id: string
            pipeline of A: main
              from inbox (from = "archive")
              echo A
            """));
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("override-to.tpl", """
            publish out = object.s3
            record A
              id: string
            pipeline of A: main
              echo A
              to out (to = "other")
            """));

        // 11. Duplicate block bindings for same qualified ID rejected
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("dup-block-bind.tpl", """
            use block github/observe as a
              bind x to 1
            use block github/observe as b
              bind x to 2
            record A
              id: string
            pipeline of A: main
              echo A
            """));

        // 12. pipeline <Type> using self validates incoming type against enclosing pipeline input
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("bad-recurse-in.tpl", """
            record A
              id: string
            record B
              id: string
            pipeline of A: main
              convert A
              pipeline B using self
            """));

        // 13. Terminal match arm emits terminal: true on final operation; ordinary arm stays non-terminal
        var termRes = TplCompilerFrontend.compileString("term-arm.tpl", """
            record A
              id: string
            record B
              id: string
            record Out
              id: string
            union U
              a: A
              b: B
            pipeline of Out: main
              match U
                a:
                  fastExit A
                    as "Fast exit"
                    terminal
                b:
                  normalPath B
                    as "Normal path"
            """);
        List<Map<String, Object>> termSteps = (List<Map<String, Object>>) termRes.document().get("steps");
        Map<String, Object> fastExit = termSteps.stream().filter(s -> "Fast exit".equals(s.get("name"))).findFirst().orElseThrow();
        Map<String, Object> normalPath = termSteps.stream().filter(s -> "Normal path".equals(s.get("name"))).findFirst().orElseThrow();
        assertEquals(Boolean.TRUE, fastExit.get("terminal"));
        assertNull(normalPath.get("terminal"));

        // 14. resolveOperationVersion validates named operationVersion/version even when @n is present
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("bad-op-ver.tpl", """
            connector gh = github.api@1
            record A
              id: string
            pipeline of A: main
              query A using gh.get@1 (operationVersion = "bad")
            """));
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("conflict-op-ver.tpl", """
            connector gh = github.api@1
            record A
              id: string
            pipeline of A: main
              query A using gh.get@1 (operationVersion = 2)
            """));

        // 15. 32-bit int literals box as Integer while >32-bit box as Long
        var intBox = TplCompilerFrontend.compileString("int-box.tpl", """
            connector gh = github.api@1 (limit = 1, bigLimit = 2147483648)
            record A
              id: string
            pipeline of A: main
              echo A
            """);
        Map<String, Object> ghCfg = (Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) intBox.document().get("connectors")).get("gh")).get("config");
        assertInstanceOf(Integer.class, ghCfg.get("limit"));
        assertEquals(1, ghCfg.get("limit"));
        assertInstanceOf(Long.class, ghCfg.get("bigLimit"));
        assertEquals(2147483648L, ghCfg.get("bigLimit"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void roundFourCodeRabbitRegressions(@TempDir Path tempDir) throws Exception {
        PipelineYamlDocumentLoader loader = new PipelineYamlDocumentLoader();

        // CR #1: Custom classloader exposing only pipeline.tpl is not blocked by invisible canvas configs
        Path tplOnlyFile = tempDir.resolve("pipeline.tpl");
        Files.writeString(tplOnlyFile, "record A\n  id: string\npipeline of A: main\n  echo A\n");
        java.net.URL tplUrl = tplOnlyFile.toUri().toURL();
        ClassLoader isolatedLoader = new ClassLoader(null) {
            @Override
            public java.net.URL getResource(String name) {
                return "pipeline.tpl".equals(name) ? tplUrl : null;
            }
        };
        assertEquals(java.util.Optional.of(tplUrl),
            new org.pipelineframework.config.pipeline.PipelineYamlConfigLocator().locateResource(isolatedLoader));

        // CR #2: '//' inside a YAML plain key stays YAML
        String yamlUrlKey = "source https://example.org: x\n";
        assertEquals("x", ((Map<?, ?>) loader.load(new StringReader(yamlUrlKey))).get("source https://example.org"));

        // CR #3: Consecutive block comments before code or newline
        var blockComments = TplCompilerFrontend.compileString("block-comments.tpl", """
            /* a */ /* b */
            record A
              id: string
            pipeline of A: main
              /* c */ /* d */ echo A
            """);
        assertEquals(1, ((List<?>) blockComments.document().get("steps")).size());

        // CR #4: Millisecond accumulation converts to seconds without overflowing intermediate ms sum
        SourceSpan span = SourceSpan.point("dur.tpl", 1, 1);
        assertEquals("PT9223372036854775.808S", TplLexer.parseDurationToIso("9223372036854775807ms1ms", span));

        // CR #5: Standalone CR and CRLF line coordinate tracking
        List<TplToken> crTokens = TplLexer.tokenize("cr.tpl", "record A\r  id: string\r");
        TplToken idCr = crTokens.stream().filter(t -> "id".equals(t.text())).findFirst().orElseThrow();
        assertEquals(2, idCr.span().startLine());
        assertEquals(3, idCr.span().startColumn());

        List<TplToken> crlfTokens = TplLexer.tokenize("crlf.tpl", "record A\r\n  id: string\r\n");
        TplToken idCrlf = crlfTokens.stream().filter(t -> "id".equals(t.text())).findFirst().orElseThrow();
        assertEquals(2, idCrlf.span().startLine());
        assertEquals(3, idCrlf.span().startColumn());

        // CR #6: Acyclic import chain deeper than 64 rejected with TplDiagnosticException
        Path deepDir = Files.createDirectories(tempDir.resolve("deep-imports"));
        for (int i = 0; i <= 65; i++) {
            String body = i < 65
                ? "import ./m" + (i + 1) + ".tpl\n"
                : "record Leaf\n  id: string\npipeline of Leaf: main\n  echo Leaf\n";
            Files.writeString(deepDir.resolve("m" + i + ".tpl"), body);
        }
        TplDiagnosticException depthEx = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compile(deepDir.resolve("m0.tpl")));
        assertTrue(depthEx.getMessage().contains("maximum supported depth"), depthEx.getMessage());

        // CR #7: Invalid filesystem path (NUL char) wrapped in TplDiagnosticException at span
        Path nulDir = Files.createDirectories(tempDir.resolve("nul-path"));
        Path nulRoot = nulDir.resolve("root.tpl");
        Files.writeString(nulRoot, "import \"bad\\u0000.tpl\"\nrecord A\n  id: string\npipeline of A: main\n  echo A\n");
        TplDiagnosticException nulEx = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compile(nulRoot));
        assertTrue(nulEx.getMessage().contains("Invalid relative import path"), nulEx.getMessage());

        // CR #8: Literal backslash in path segment rejected on Unix to prevent manifest collisions
        if (java.io.File.separatorChar == '/') {
            Path bsDir = Files.createDirectories(tempDir.resolve("bs-path"));
            Path bsRoot = bsDir.resolve("root.tpl");
            Files.writeString(bsRoot, """
                connector gh = github.api@1 (prompt = include("a\\\\b.txt"))
                record A
                  id: string
                pipeline of A: main
                  echo A
                """);
            TplDiagnosticException bsEx = assertThrows(TplDiagnosticException.class,
                () -> TplCompilerFrontend.compile(bsRoot));
            assertTrue(bsEx.getMessage().contains("backslashes"), bsEx.getMessage());
        }

        // CR #9: Stacked service/reactive suffixes normalize consistently
        assertEquals("validateorder", TplNaming.normalizeStepToken("ProcessValidateOrderServiceReactive"));
        assertEquals("validateorder", TplNaming.normalizeStepToken("ProcessValidateOrderReactiveService"));
        assertEquals("validateorder", TplNaming.normalizeStepToken("Validate Order"));

        // CR #10: Quoted import enforces .tpl suffix
        assertThrows(TplDiagnosticException.class, () -> TplParser.parse("bad-quote-imp.tpl", """
            import "helper.txt"
            record A
              id: string
            pipeline of A: main
              echo A
            """));

        // CR #11: Block capability binding rejects structural overwrite & alias duplicates
        assertThrows(TplDiagnosticException.class, () -> TplParser.parse("bad-bind-kind.tpl", """
            use block acme/mod
              bind x to command store (kind = "query")
            record A
              id: string
            pipeline of A: main
              echo A
            """));
        assertThrows(TplDiagnosticException.class, () -> TplParser.parse("bad-bind-alias.tpl", """
            use block acme/mod
              bind x to command store (id = GenA, commandIdGenerator = GenB)
            record A
              id: string
            pipeline of A: main
              echo A
            """));

        // CR #12: Kebab-case names starting with subscription/checkpoint parsed as object boundaries
        var kebabBounds = TplCompilerFrontend.compileString("kebab-bounds.tpl", """
            source subscription-archive = object.s3 (bucket = "in")
            publish checkpoint-archive = object.s3 (bucket = "out")
            record A
              id: string
            pipeline of A: main
              from subscription-archive
              echo A
              to checkpoint-archive
            """);
        assertNotNull(kebabBounds.document().get("input"));
        assertNotNull(kebabBounds.document().get("output"));

        // CR #13: Duplicate boundary options across parameter groups rejected
        assertThrows(TplDiagnosticException.class, () -> TplParser.parse("dup-bound-opt.tpl", """
            record A
              id: string
            pipeline of A: main
              echo A
              to checkpoint done (idempotencyKeyFields = ["id"]) (idempotencyKeyFields = ["other"])
            """));

        // CR #14: Duplicate await modifier rejected
        assertThrows(TplDiagnosticException.class, () -> TplParser.parse("dup-await.tpl", """
            record A
              id: string
            pipeline of A: main
              echo A
                await A (timeout = 1h, transport = webhook)
                await A (timeout = 2h, transport = webhook)
            """));

        // CR #15: Multi-step scalar chain inside a streaming match arm accepted
        var multiStepStreamArm = TplCompilerFrontend.compileString("stream-arm-chain.tpl", """
            record A
              id: string
            record B
              id: string
            record Out
              id: string
            union U
              a: A
            pipeline of Out*: main
              match U*
                a:
                  first A
                  second B
            """);
        assertEquals(2, ((List<?>) multiStepStreamArm.document().get("steps")).size());

        // CR #16: Recursive call stream shape validated
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("bad-recurse-stream.tpl", """
            record A
              id: string
            pipeline of A: main
              reduce A*
              pipeline A using self
            """));

        // CR #17: Await transport rejects named 'type' argument
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("bad-await-type.tpl", """
            record A
              id: string
            pipeline of A: main
              echo A
                await A (timeout = 1h, transport = kafka(type = "interaction-api"))
            """));

        // CR #18: Terminal match arm stream shape checked against enclosing pipeline output
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("bad-term-stream.tpl", """
            record A
              id: string
            record Out
              id: string
            union U
              a: A
            pipeline of Out: help
              echo A
            pipeline of Out*: main
              match U
                a: terminal
                  pipeline A using help
            """));

        // CR #19: Same-pipeline steps with colliding normalized names cannot silently share a plugin
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("same-pipe-plugin-coll.tpl", """
            plugin persist = org.example.PersistPlugin
            record Order
              id: string
            pipeline of Order: main
              validate Order and persist
              check Order as "Process Validate Order Service"
            """));
    }

    @Test
    @SuppressWarnings("unchecked")
    void roundFiveCodeRabbitRegressionsCoverCrLfLineCommentsNestedBlockCommentsRepeatedTypesAndStructuralConstraints() {
        PipelineYamlDocumentLoader loader = new PipelineYamlDocumentLoader();

        // 1. Line comments terminated by CR, CRLF, and LF (leading and trailing)
        for (String sep : List.of("\r", "\r\n", "\n")) {
            String tplWithComment = "// header comment" + sep
                + "pipeline /* mid /* nested */ comment */ of string: main // line comment" + sep
                + "  echo string // step comment" + sep;
            Map<String, Object> loaded = (Map<String, Object>) loader.load(new StringReader(tplWithComment));
            assertEquals(3, loaded.get("version"));

            String moduleHeader = "// comment" + sep + "module com.acme" + sep + "record A" + sep + "  id: string" + sep;
            Map<String, Object> loadedModule = (Map<String, Object>) loader.load(
                new ByteArrayInputStream(moduleHeader.getBytes(StandardCharsets.UTF_8)));
            assertEquals("com.acme", loadedModule.get("basePackage"));
        }

        // 2. Ordinary and nested block comments before and inside pipeline headers
        String nonNested = "/* simple */ pipeline of string: main\n  echo string\n";
        assertEquals(3, ((Map<?, ?>) loader.load(new StringReader(nonNested))).get("version"));

        String nestedBeforeReal = "/* outer /* inner */ still inside comment */ pipeline /* a /* b */ c */ of string: main\n  echo string\n";
        assertEquals(3, ((Map<?, ?>) loader.load(new StringReader(nestedBeforeReal))).get("version"));
        assertEquals(3, ((Map<?, ?>) loader.load(
            new ByteArrayInputStream(nestedBeforeReal.getBytes(StandardCharsets.UTF_8)))).get("version"));

        String nestedMultiline = "/* outer\n/* inner */\nstill inside comment */\npipeline of string: main\n  echo string\n";
        assertEquals(3, ((Map<?, ?>) loader.load(new StringReader(nestedMultiline))).get("version"));

        // Unterminated nested block comment routes to YAML rather than stopping at inner closing delimiter
        String unterminated = "/* outer /* inner */ basePackage: com.acme";
        Object unterminatedLoaded = loader.load(new StringReader(unterminated));
        assertInstanceOf(Map.class, unterminatedLoaded);
        assertEquals("com.acme", ((Map<?, ?>) unterminatedLoaded).get("/* outer /* inner */ basePackage"));

        // 3. Repeated and nullable type refs rejected on alias, wrap, and union payloads; allowed on repeated fields
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("rep-alias.tpl", """
            alias Tags = list<string>
            record A
              id: string
            pipeline of A: main
              echo A
            """));
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("rep-wrap.tpl", """
            wrap Tags = list<string>
            record A
              id: string
            pipeline of A: main
              echo A
            """));
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("rep-union.tpl", """
            record Item
              id: string
            union Payload
              items: list<Item>
            pipeline of Payload: main
              echo Payload
            """));
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("null-alias.tpl", """
            alias OptText = string?
            record A
              id: string
            pipeline of A: main
              echo A
            """));
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("null-wrap.tpl", """
            wrap OptText = string?
            record A
              id: string
            pipeline of A: main
              echo A
            """));
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("null-union.tpl", """
            record Item
              id: string
            union Payload
              item: Item?
            pipeline of Payload: main
              echo Payload
            """));

        // Repeated record fields preserve their 'repeated' collection key
        var repFieldRes = TplCompilerFrontend.compileString("rep-field.tpl", """
            record Bag
              items: list<string>[1..5]
            pipeline of Bag: main
              echo Bag
            """);
        Map<String, Object> bagType = (Map<String, Object>) ((Map<String, Object>) repFieldRes.document().get("types")).get("Bag");
        List<Map<String, Object>> bagFields = (List<Map<String, Object>>) bagType.get("fields");
        assertEquals("string", bagFields.get(0).get("repeated"));
        assertNull(bagFields.get(0).get("type"));

        // 4. Field-constraint merge rejects structural keys while preserving ordinary constraints
        for (String key : List.of("type", "name", "repeated", "presence", "nullability", "number", "optional", "reserved")) {
            String badField = """
                record R
                  code: string (%s = "bad")
                pipeline of R: main
                  echo R
                """.formatted(key);
            TplDiagnosticException ex = assertThrows(TplDiagnosticException.class,
                () -> TplCompilerFrontend.compileString("bad-field-" + key + ".tpl", badField),
                "Expected rejection for structural field key '" + key + "'");
            assertTrue(ex.getMessage().contains("cannot override structural property"), ex.getMessage());
        }

        TplDiagnosticException badWrap = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("bad-wrap-key.tpl", """
                wrap Code = string (wraps = "int32")
                record A
                  code: Code
                pipeline of A: main
                  echo A
                """));
        assertTrue(badWrap.getMessage().contains("cannot override structural property"), badWrap.getMessage());

        var validConstraints = TplCompilerFrontend.compileString("ok-field-constraint.tpl", """
            record R
              code?: string (minLength = 2, maxLength = 10)
            pipeline of R: main
              echo R
            """);
        Map<String, Object> rType = (Map<String, Object>) ((Map<String, Object>) validConstraints.document().get("types")).get("R");
        Map<String, Object> codeField = ((List<Map<String, Object>>) rType.get("fields")).get(0);
        assertEquals("string", codeField.get("type"));
        assertEquals("OPTIONAL", codeField.get("presence"));
        assertEquals(2, codeField.get("minLength"));
        assertEquals(10, codeField.get("maxLength"));
    }
}
