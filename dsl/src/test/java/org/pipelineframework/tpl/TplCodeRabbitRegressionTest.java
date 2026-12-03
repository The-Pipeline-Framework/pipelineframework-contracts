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
 * Focused regression coverage for all 36 CodeRabbit review findings on PR #75.
 */
class TplCodeRabbitRegressionTest {

    @TempDir
    Path tempDir;

    @Test
    void lexerHandlesDurationBoundsOverflowLocaleAndStrictUnicodeEscapes() {
        SourceSpan span = SourceSpan.point("test.tpl", 1, 1);

        // #1 oversized duration component -> TplDiagnosticException
        assertThrows(TplDiagnosticException.class,
            () -> TplLexer.parseDurationToIso("9223372036854775808s", span));

        // #2 repeated unit accumulation overflow -> TplDiagnosticException (valid 1s2s stays allowed)
        assertEquals("PT3S", TplLexer.parseDurationToIso("1s2s", span));
        assertThrows(TplDiagnosticException.class,
            () -> TplLexer.parseDurationToIso("9223372036854775807s9223372036854775807s3s", span));

        // #3 large seconds + millis avoids seconds * 1000L overflow
        assertEquals("PT10000000000000000.001S", TplLexer.parseDurationToIso("10000000000000000s1ms", span));
        assertEquals("PT10000000000000002.5S", TplLexer.parseDurationToIso("10000000000000000s2500ms", span));

        // #4 Locale.ROOT ensures ASCII digits even under Arabic-Indic default locale
        Locale prevFormat = Locale.getDefault(Locale.Category.FORMAT);
        try {
            Locale.setDefault(Locale.Category.FORMAT, Locale.forLanguageTag("ar-EG-u-nu-arab"));
            assertEquals("PT0.005S", TplLexer.parseDurationToIso("5ms", span));
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, prevFormat);
        }

        // #5 strict 4 ASCII hex digits in unicode escapes
        List<TplToken> ok = TplLexer.tokenize("ok.tpl", "\"\\u0041\"");
        assertEquals("A", ok.get(0).text());
        assertThrows(TplDiagnosticException.class, () -> TplLexer.tokenize("bad.tpl", "\"\\u+041\""));
        assertThrows(TplDiagnosticException.class, () -> TplLexer.tokenize("bad2.tpl", "\"\\u-041\""));
    }

    @Test
    void sourceSpanAndSourceManifestEnforceCoordinateAndDigestInvariants() {
        // #30 endColumn < 1 rejected even on later lines
        assertThrows(IllegalArgumentException.class, () -> new SourceSpan("pipeline.tpl", 1, 3, 2, 0));
        assertDoesNotThrow(() -> new SourceSpan("pipeline.tpl", 1, 3, 2, 1));

        SourceManifest.Entry e1 = new SourceManifest.Entry("a.tpl", SourceManifest.EntryKind.INCLUDE, "1".repeat(64));
        SourceManifest.Entry e2 = new SourceManifest.Entry("b.tpl", SourceManifest.EntryKind.INCLUDE, "2".repeat(64));

        // #27 constructor rejects mismatched digest
        assertThrows(IllegalArgumentException.class,
            () -> new SourceManifest("root.tpl", List.of(e1), "unrelated"));

        // #28 conflicting hashes for same (relativePath, kind) rejected
        SourceManifest.Entry conflicting = new SourceManifest.Entry("a.tpl", SourceManifest.EntryKind.INCLUDE, "9".repeat(64));
        assertThrows(IllegalArgumentException.class,
            () -> SourceManifest.of("root.tpl", List.of(e1, conflicting)));

        // #29 unambiguous length-prefixed framing distinguishes delimiter-containing path from two entries
        SourceManifest twoEntries = SourceManifest.of("root.tpl", List.of(e1, e2));
        SourceManifest craftedSingle = SourceManifest.of("root.tpl", List.of(
            new SourceManifest.Entry("a.tpl=" + "1".repeat(64) + "\nINCLUDE:b.tpl",
                SourceManifest.EntryKind.INCLUDE, "2".repeat(64))));
        assertNotEquals(twoEntries.combinedDigest(), craftedSingle.combinedDigest());
    }

    @Test
    void namingPreservesConnectorPrefixAndNormalizesProcessPrefixCaseInsensitively() {
        // #8 keep connector name when operation has capitalized segment
        assertEquals("Alpha Checks Run", TplNaming.deriveOperationStepName("alpha", "checks.Run"));
        assertEquals("Beta Checks Run", TplNaming.deriveOperationStepName("beta", "checks.Run"));
        assertEquals("Github Observe Ci", TplNaming.deriveOperationStepName("github", "observe.ci"));

        // #9 case-insensitive Process prefix with word boundary, preserving 'processing'
        assertEquals("validate", TplNaming.normalizeStepToken("Process Validate"));
        assertEquals("validate", TplNaming.normalizeStepToken("process validate"));
        assertEquals("validate", TplNaming.normalizeStepToken("ProcessValidate"));
        assertEquals("processing", TplNaming.normalizeStepToken("processing"));
        assertEquals("processing", TplNaming.normalizeStepToken("Processing"));
    }

    @Test
    void locatorAndDocumentLoaderHandleClasspathAmbiguityAndYamlStreamSniffing() throws Exception {
        // #31 classpath ambiguity between pipeline.tpl and pipeline.yaml is rejected
        Path dir = Files.createDirectory(tempDir.resolve("cp-both"));
        Files.writeString(dir.resolve("pipeline.tpl"), "record A { id: string }\npipeline main: A -> A { .map(f) -> A }");
        Files.writeString(dir.resolve("pipeline.yaml"), "version: 3\nbasePackage: com.example\nsteps: []\n");
        try (URLClassLoader loader = new URLClassLoader(new URL[] { dir.toUri().toURL() }, null)) {
            PipelineYamlConfigLocator locator = new PipelineYamlConfigLocator();
            assertThrows(IllegalStateException.class, () -> locator.locateResource(loader));
        }

        // #32 YAML document whose first key starts with a TPL keyword ("use case: x") loads as YAML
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
        // #7 stream include inside wrapper constraint
        String inConstraint = """
            wrap Code = string where pattern = include("./pat.txt")
            pipeline main: Code -> Code { .map(f) -> Code }
            """;
        TplDiagnosticException cErr = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("stream.tpl", inConstraint));
        assertTrue(cErr.getMessage().contains("not supported when loading TPL from a stream"), cErr.getMessage());

        // #7 stream include inside pipeline boundary options
        String inBoundary = """
            source inbox = object.s3 {}
            record A { id: string }
            pipeline main: A -> A {
              from inbox { note: include("./note.txt") }
              .map(f) -> A
            }
            """;
        TplDiagnosticException bErr = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("stream.tpl", inBoundary));
        assertTrue(bErr.getMessage().contains("not supported when loading TPL from a stream"), bErr.getMessage());
    }

    @Test
    void parserHandlesDigitLedImportsWhereCommasNestedListsNullableElementsBoundariesTerminalSignedIntAndDepth() throws Exception {
        // #10 bare import path with digit-led segment
        Path importDir = Files.createDirectories(tempDir.resolve("imports/types"));
        Files.writeString(importDir.resolve("2.tpl"), "record Two { id: string }");
        Path root = tempDir.resolve("imports/pipeline.tpl");
        Files.writeString(root, """
            import ./types/2.tpl
            pipeline main: Two -> Two { .map(echo) -> Two }
            """);
        assertDoesNotThrow(() -> TplCompilerFrontend.compile(root));

        // #11 where constraint comma stops before next record field
        String whereFields = """
            record R(x: string where minLength = 1, y: string, z: string where minLength = 1, maxLength = 5, w?: string)
            pipeline main: R -> R { .map(echo) -> R }
            """;
        assertDoesNotThrow(() -> TplCompilerFrontend.compileString("where.tpl", whereFields));

        // #12 deeply nested list<list<...>> fails immediately with TplDiagnosticException (not StackOverflowError)
        String deepList = "record R { xs: " + "list<".repeat(5000) + "string" + ">".repeat(5000) + " }\n";
        assertThrows(TplDiagnosticException.class, () -> TplParser.parse("deep-list.tpl", deepList));

        // #13 nullable list element list<string?> rejected
        assertThrows(TplDiagnosticException.class,
            () -> TplParser.parse("null-elem.tpl", "record R { tags: list<string?> }"));

        // #14 inverted boundary kinds rejected
        assertThrows(TplDiagnosticException.class, () -> TplParser.parse("inv1.tpl", """
            record A { id: string }
            pipeline main: A -> A {
              from checkpoint("pub")
              .map(f) -> A
            }
            """));
        assertThrows(TplDiagnosticException.class, () -> TplParser.parse("inv2.tpl", """
            record A { id: string }
            pipeline main: A -> A {
              .map(f) -> A
              to subscription("pub")
            }
            """));

        // #15 terminal(other) rejects mismatched binding while terminal(x) succeeds
        TplDiagnosticException termErr = assertThrows(TplDiagnosticException.class, () -> TplParser.parse("term.tpl", """
            record A { id: string }
            union U = a(A)
            pipeline main: U -> A {
              .match {
                a(x) => terminal(other)
              }
            }
            """));
        assertTrue(termErr.getMessage().contains("other") && termErr.getMessage().contains("x"),
            "Expected binding mismatch error, got: " + termErr.getMessage());
        assertDoesNotThrow(() -> TplParser.parse("term-ok.tpl", """
            record A { id: string }
            union U = a(A)
            pipeline main: U -> A {
              .match {
                a(x) => terminal(x)
              }
            }
            """));

        // #16 Long.MIN_VALUE parses cleanly; out-of-range throws TplDiagnosticException
        TplAst.TplFile minLongFile = TplParser.parse("min-long.tpl", """
            connector c = acme.c@1 { limit: -9223372036854775808 }
            """);
        TplAst.IntVal minVal = assertInstanceOf(TplAst.IntVal.class, minLongFile.connectors().get(0).config().get("limit"));
        assertEquals(Long.MIN_VALUE, minVal.value());
        assertThrows(TplDiagnosticException.class,
            () -> TplParser.parse("over-long.tpl", "connector c = acme.c@1 { limit: 9223372036854775808 }"));

        // #17 excessive value nesting rejected with TplDiagnosticException (not StackOverflowError)
        String deepNesting = "connector c = acme.c@1 { v: " + "[".repeat(300) + "1" + "]".repeat(300) + " }";
        assertThrows(TplDiagnosticException.class, () -> TplParser.parse("deep-val.tpl", deepNesting));
    }

    @Test
    @SuppressWarnings("unchecked")
    void lowererEnforcesDuplicateIntegrityTypeChecksReservedKeysPositionalArgsVersionsRepeatedAndAspects() {
        // #18 duplicate source and publish names rejected
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("dup-src.tpl", """
            source s = object.s3 {}
            source s = object.s3 {}
            record A { id: string }
            pipeline main: A -> A { .map(f) -> A }
            """));
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("dup-pub.tpl", """
            publish p = object.s3 {}
            publish p = object.s3 {}
            record A { id: string }
            pipeline main: A -> A { .map(f) -> A }
            """));

        // #19 first-stage local .call validates incoming type
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("bad-call-in.tpl", """
            record A { id: string }
            record B { id: string }
            record C { id: string }
            pipeline child: B -> C { .map(f) -> C }
            pipeline main: A -> C { .call(child) }
            """));

        // #20 block alias conflicting with local pipeline rejected
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("alias-clash.tpl", """
            use block acme/child
            record A { id: string }
            pipeline child: A -> A { .map(f) -> A }
            pipeline main: A -> A { .call(child) }
            """));

        // #21 reserved step field in extra named args rejected
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("reserved-key.tpl", """
            record A { id: string }
            pipeline main: A -> A { .map(Verify, name = "Different") -> A }
            """));

        // #22 positional args in await transport and call values rejected
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("pos-transport.tpl", """
            record A { id: string }
            pipeline main: A -> A {
              .map(f) -> A .await(via = kafka("events"), correlation = interactionId, timeout = 1h)
            }
            """));
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("pos-call.tpl", """
            connector c = acme.c@1 { policy: custom("raw") }
            record A { id: string }
            pipeline main: A -> A { .map(f) -> A }
            """));

        // #23 terminal arm flow returning wrong type rejected
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("bad-term-out.tpl", """
            record A { id: string }
            record Wrong { id: string }
            record Expected { id: string }
            union U = a(A)
            pipeline main: U -> Expected {
              .match {
                a => terminal(.map(f) -> Wrong)
              }
            }
            """));

        // #24 .call explicit output annotation contradicting local callee rejected
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("bad-call-out.tpl", """
            record A { id: string }
            record C { id: string }
            record D { id: string }
            pipeline child: A -> C { .map(f) -> C }
            pipeline main: A -> D { .call(child) -> D }
            """));

        // #25 .tap explicit output annotation contradicting input rejected
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("bad-tap-out.tpl", """
            record A { id: string }
            record B { id: string }
            pipeline main: A -> B { .tap(audit) -> B }
            """));

        // #26 invalid explicit operationVersion rejected (overflow / non-int)
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("bad-ver-overflow.tpl", """
            connector gh = github.api@1 {}
            record A { id: string }
            pipeline main: A -> A { .query(using = "gh", operation = "get", operationVersion = 4294967297) -> A }
            """));
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("bad-ver-str.tpl", """
            connector gh = github.api@1 {}
            record A { id: string }
            pipeline main: A -> A { .query(using = "gh", operation = "get", operationVersion = "1") -> A }
            """));

        // #33 duplicate union discriminator rejected
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("dup-union.tpl", """
            record A { id: string }
            record B { id: string }
            union U = ready(A) | ready(B)
            pipeline main: A -> A { .map(f) -> A }
            """));

        // #34 optional repeated field keeps presence=OPTIONAL and rejects non-item constraints
        var compiled = TplCompilerFrontend.compileString("opt-rep.tpl", """
            record R { tags?: list<string>[1..5] }
            pipeline main: R -> R { .map(f) -> R }
            """);
        Map<String, Object> types = (Map<String, Object>) compiled.document().get("types");
        Map<String, Object> recR = (Map<String, Object>) types.get("R");
        List<Map<String, Object>> fields = (List<Map<String, Object>>) recR.get("fields");
        assertEquals("OPTIONAL", fields.get(0).get("presence"));
        assertEquals("string", fields.get(0).get("repeated"));

        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("bad-rep-constraint.tpl", """
            record R { tags: list<string> where pattern = "[a-z]+" }
            pipeline main: R -> R { .map(f) -> R }
            """));

        // #35 boundary on child pipeline rejected
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("child-boundary.tpl", """
            source inbox = object.s3 {}
            record A { id: string }
            pipeline child: A -> A {
              from inbox
              .map(f) -> A
            }
            pipeline main: A -> A { .call(child) }
            """));

        // #36 aspect on step that shares normalized name with unattached step in another pipeline rejected
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("aspect-bleed.tpl", """
            aspect persistence = com.example.PersistencePlugin {}
            record A { id: string }
            pipeline child: A -> A {
              .map(ValidateService) -> A .after(persistence)
            }
            pipeline main: A -> A {
              .map(ValidateService) -> A
              .call(child)
            }
            """));
    }

    @Test
    @SuppressWarnings("unchecked")
    void round2CodeRabbitFixesCoverSplitPipelineHeadersDurationRangeMatchDepthBoundariesAndDuplicateBlockBindings() {
        // Split multiline pipeline header loads as TPL from anonymous stream & reader
        String splitTpl = """
            pipeline main:
              string -> string {
              .map(echo) -> string
            }
            """;
        PipelineYamlDocumentLoader loader = new PipelineYamlDocumentLoader();
        Object fromStream = loader.load(new ByteArrayInputStream(splitTpl.getBytes(StandardCharsets.UTF_8)));
        Object fromReader = loader.load(new StringReader(splitTpl));
        assertEquals(3, ((Map<?, ?>) fromStream).get("version"));
        assertEquals(3, ((Map<?, ?>) fromReader).get("version"));

        // Non-TPL YAML starting with 'pipeline foo: bar' still loads as YAML
        String yamlPipe = """
            pipeline foo: bar
            basePackage: com.example
            steps: []
            """;
        Object yamlResult = loader.load(new StringReader(yamlPipe));
        assertEquals("bar", ((Map<?, ?>) yamlResult).get("pipeline foo"));

        // Durations exceeding java.time.Duration range rejected at lex time with span
        SourceSpan span = SourceSpan.point("dur.tpl", 1, 1);
        assertEquals("PT1H30M", TplLexer.parseDurationToIso("1h30m", span));
        assertThrows(TplDiagnosticException.class, () -> TplLexer.parseDurationToIso("99999999999999999d", span));
        assertThrows(TplDiagnosticException.class, () -> TplLexer.parseDurationToIso("9223372036854775807h", span));

        // Deeply nested .match rejected with TplDiagnosticException (not StackOverflowError)
        String deepMatch = "pipeline main: U -> A {\n"
            + ".match { a => ".repeat(200) + ".map(f) -> A" + " }".repeat(200) + "\n}";
        assertThrows(TplDiagnosticException.class, () -> TplParser.parse("deep-match.tpl", deepMatch));

        // Subscription emits mapper and rejects unsupported as/options; checkpoint emits idempotencyKeyFields and rejects via/as/unknown options
        var subAndCp = TplCompilerFrontend.compileString("boundaries.tpl", """
            record A { id: string }
            pipeline main: A -> A {
              from subscription("orders") via com.acme.OrderMapper
              .map(f) -> A
              to checkpoint("done") { idempotencyKeyFields: ["id"] }
            }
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
            record A { id: string }
            pipeline main: A -> A {
              from subscription("orders") { extra: 1 }
              .map(f) -> A
            }
            """));
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("bad-cp.tpl", """
            record A { id: string }
            pipeline main: A -> A {
              .map(f) -> A
              to checkpoint("done") via com.acme.M
            }
            """));

        // Duplicate bindings for the same block qualified ID rejected
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("dup-block-bind.tpl", """
            use block github/observe as a bind { x = 1 }
            use block github/observe as b bind { x = 2 }
            record A { id: string }
            pipeline main: A -> A { .map(f) -> A }
            """));
    }

    @Test
    @SuppressWarnings("unchecked")
    void round3CodeRabbitFixesCoverSniffingEscapesUnionMappingsBoundariesRecurseTerminalVersionsAndIntBoxing() {
        PipelineYamlDocumentLoader loader = new PipelineYamlDocumentLoader();

        // 1. load(stream, null) supplies synthetic source name "<stream>.tpl"
        String simpleTpl = "pipeline main: string -> string { .map(echo) -> string }";
        Map<String, Object> nullNameDoc = (Map<String, Object>) loader.load(
            new ByteArrayInputStream(simpleTpl.getBytes(StandardCharsets.UTF_8)), null);
        assertEquals(3, nullNameDoc.get("version"));

        // 2. pipeline declaration split BEFORE the colon is recognized as TPL
        String splitBeforeColon = "pipeline main\n  : string -> string {\n  .map(echo) -> string\n}\n";
        Map<String, Object> splitBeforeColonDoc = (Map<String, Object>) loader.load(
            new ByteArrayInputStream(splitBeforeColon.getBytes(StandardCharsets.UTF_8)));
        assertEquals(3, splitBeforeColonDoc.get("version"));

        // 3. YAML arrow value without '{' stays YAML
        String yamlArrow = "pipeline foo: bar -> baz\nsteps: []\n";
        Map<String, Object> yamlArrowDoc = (Map<String, Object>) loader.load(
            new ByteArrayInputStream(yamlArrow.getBytes(StandardCharsets.UTF_8)));
        assertEquals("bar -> baz", yamlArrowDoc.get("pipeline foo"));

        // 4. Plain YAML key containing an apostrophe stays YAML
        String yamlApostrophe = "source Bob's: x\n";
        Map<String, Object> yamlApostropheDoc = (Map<String, Object>) loader.load(
            new ByteArrayInputStream(yamlApostrophe.getBytes(StandardCharsets.UTF_8)));
        assertEquals("x", yamlApostropheDoc.get("source Bob's"));

        // 5. Escape backslash followed by physical LF reports valid 1-based column at '\'
        TplDiagnosticException lfEsc = assertThrows(TplDiagnosticException.class,
            () -> TplParser.parse("lf-esc.tpl", "app \"hello\\\nworld\""));
        assertEquals(1, lfEsc.span().startLine());
        assertTrue(lfEsc.span().startColumn() >= 1, "Expected 1-based column, got: " + lfEsc.span());

        // 6. Union @mapping(...) annotations are preserved through AST and lowering
        var unionMapped = TplCompilerFrontend.compileString("union-map.tpl", """
            record A { id: string }
            union U = a(A) @mapping(rest, com.acme.UDto)
            pipeline main: U -> U { .map(f) -> U }
            """);
        Map<String, Object> uType = (Map<String, Object>) ((Map<String, Object>) unionMapped.document().get("types")).get("U");
        Map<String, Object> uMappings = (Map<String, Object>) uType.get("mappings");
        assertNotNull(uMappings);
        assertEquals("com.acme.UDto", ((Map<String, Object>) uMappings.get("rest")).get("type"));

        // 7. Boundary options cannot override structural fields (from/emits/consumes or to/consumes/emits)
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("override-from.tpl", """
            source inbox = object.s3 {}
            source archive = object.s3 {}
            record A { id: string }
            pipeline main: A -> A {
              from inbox { from: "archive" }
              .map(f) -> A
            }
            """));
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("override-to.tpl", """
            publish out = object.s3 {}
            record A { id: string }
            pipeline main: A -> A {
              .map(f) -> A
              to out { to: "other" }
            }
            """));

        // 8. Checkpoint idempotencyKeyFields must be a list of non-blank strings
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("scalar-cp-keys.tpl", """
            record A { id: string }
            pipeline main: A -> A {
              .map(f) -> A
              to checkpoint("done") { idempotencyKeyFields: "id" }
            }
            """));

        // 9. .recurse() validates incoming type against enclosing pipeline input contract
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("bad-recurse-in.tpl", """
            record A { id: string }
            record B { id: string }
            pipeline main: A -> A {
              .map(convert) -> B
              .recurse()
            }
            """));

        // 10. Terminal match arm emits terminal: true on final operation; ordinary arm stays non-terminal
        var termRes = TplCompilerFrontend.compileString("term-arm.tpl", """
            record A { id: string }
            record B { id: string }
            record Out { id: string }
            union U = a(A) | b(B)
            pipeline main: U -> Out {
              .match {
                a => terminal(.map(fastExit) -> Out as "Fast exit")
                b => .map(normalPath) -> Out as "Normal path"
              }
            }
            """);
        List<Map<String, Object>> termSteps = (List<Map<String, Object>>) termRes.document().get("steps");
        Map<String, Object> fastExit = termSteps.stream().filter(s -> "Fast exit".equals(s.get("name"))).findFirst().orElseThrow();
        Map<String, Object> normalPath = termSteps.stream().filter(s -> "Normal path".equals(s.get("name"))).findFirst().orElseThrow();
        assertEquals(Boolean.TRUE, fastExit.get("terminal"));
        assertNull(normalPath.get("terminal"));

        // 11. resolveOperationVersion validates named operationVersion/version even when @n is present
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("bad-op-ver.tpl", """
            connector gh = github.api@1
            record A { id: string }
            pipeline main: A -> A {
              .query(gh.get@1, operationVersion = "bad") -> A
            }
            """));
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("conflict-op-ver.tpl", """
            connector gh = github.api@1
            record A { id: string }
            pipeline main: A -> A {
              .query(gh.get@1, operationVersion = 2) -> A
            }
            """));

        // 12. 32-bit int literals box as Integer while >32-bit box as Long
        var intBox = TplCompilerFrontend.compileString("int-box.tpl", """
            connector gh = github.api@1 { limit: 1, bigLimit: 2147483648 }
            record A { id: string }
            pipeline main: A -> A { .map(f) -> A }
            """);
        Map<String, Object> ghCfg = (Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) intBox.document().get("connectors")).get("gh")).get("config");
        assertInstanceOf(Integer.class, ghCfg.get("limit"));
        assertEquals(1, ghCfg.get("limit"));
        assertInstanceOf(Long.class, ghCfg.get("bigLimit"));
        assertEquals(2147483648L, ghCfg.get("bigLimit"));
    }
}
