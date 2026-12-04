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
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pipelineframework.config.expression.InlineAwaitProjectorContract;
import org.pipelineframework.config.expression.InlineStepContract;
import org.pipelineframework.config.expression.InlineStepKind;
import org.pipelineframework.config.expression.PureExpr;
import org.pipelineframework.config.expression.PureExprCanonicalizer;
import org.pipelineframework.config.parallel.ParallelArmContract;
import org.pipelineframework.config.parallel.ParallelContractCodec;
import org.pipelineframework.config.parallel.ParallelForkJoinContract;
import org.pipelineframework.config.pipeline.PipelineYamlConfig;
import org.pipelineframework.config.pipeline.PipelineYamlConfigLoader;
import org.pipelineframework.config.pipeline.PipelineYamlStep;
import org.pipelineframework.config.template.PipelineTemplateConfig;
import org.pipelineframework.config.template.PipelineTemplateConfigLoader;
import org.pipelineframework.config.template.PipelineTemplateStep;
import org.pipelineframework.orchestrator.PipelineBundleStepDescriptor;

import static org.junit.jupiter.api.Assertions.*;

class TplExpressionsAndParallelTest {

    @TempDir
    Path tempDir;

    // ---- OB-4: Tri-state ADR-0016 presence & nullability checks ----

    @Test
    void ob4RejectsUnguardedOptionalAndNullableDereferenceAndAssignment() {
        String optionalDeref = """
            app "TriState" via local on compute
            record Customer
              name: string
              vip: bool
            record Input
              customer?: Customer
            record Output
              name: string
            pipeline of Output: main
              project Input: Output (name = input.customer.name)
            """;
        TplDiagnosticException ex1 = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", optionalDeref));
        assertTrue(ex1.getMessage().contains("optional or nullable"), ex1.getMessage());

        String nullableDeref = """
            app "TriState" via local on compute
            record Customer
              name: string
            record Input
              customer: Customer?
            record Output
              name: string
            pipeline of Output: main
              project Input: Output (name = input.customer.name)
            """;
        TplDiagnosticException ex2 = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", nullableDeref));
        assertTrue(ex2.getMessage().contains("optional or nullable"), ex2.getMessage());

        String optionalToRequired = """
            app "TriState" via local on compute
            record Input
              note?: string
            record Output
              note: string
            pipeline of Output: main
              project Input: Output (note = input.note)
            """;
        TplDiagnosticException ex3 = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", optionalToRequired));
        assertTrue(ex3.getMessage().contains("Optional-presence"), ex3.getMessage());

        String nullableToNonNull = """
            app "TriState" via local on compute
            record Input
              note: string?
            record Output
              note: string
            pipeline of Output: main
              project Input: Output (note = input.note)
            """;
        TplDiagnosticException ex4 = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", nullableToNonNull));
        assertTrue(ex4.getMessage().contains("Nullable"), ex4.getMessage());

        String nullToNonNull = """
            app "TriState" via local on compute
            record Input
              id: string
            record Output
              note: string
            pipeline of Output: main
              project Input: Output (note = null)
            """;
        TplDiagnosticException ex5 = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", nullToNonNull));
        assertTrue(ex5.getMessage().contains("null"), ex5.getMessage());

        String absentToRequired = """
            app "TriState" via local on compute
            record Input
              id: string
            record Output
              note: string
            pipeline of Output: main
              project Input: Output (note = absent)
            """;
        TplDiagnosticException ex6 = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", absentToRequired));
        assertTrue(ex6.getMessage().contains("absent"), ex6.getMessage());
    }

    @Test
    void ob4AllowsCoalescePresenceNarrowingAndTriStatePassThrough() throws Exception {
        String source = """
            module com.example.tristate
            app "TriStateValid" via local on compute
            record Customer
              name: string
              vip: bool
            record Input
              customer?: Customer?
              note?: string
              tag: string?
            record Output
              customerName: string
              isVip: bool
              note?: string
              tag: string?
              fallbackTag: string
            pipeline of Output: main
              project Input as "Project customer": Output (
                customerName = when (
                  present(input.customer): input.customer.name,
                  otherwise: "guest"
                ),
                isVip = present(input.customer) && input.customer.vip,
                note = input.note,
                tag = input.tag,
                fallbackTag = input.tag ?? input.note ?? "none"
              )
            """;
        Path file = tempDir.resolve("tristate.tpl");
        Files.writeString(file, source);

        PipelineYamlConfig yaml = new PipelineYamlConfigLoader().load(file);
        PipelineTemplateConfig template = new PipelineTemplateConfigLoader().load(file);
        assertEquals(1, yaml.steps().size());
        PipelineYamlStep step = yaml.steps().getFirst();
        assertEquals("expression", step.kind());
        assertTrue(step.inlineExpression().isPresent());
        assertEquals(InlineStepKind.PROJECT, step.inlineExpression().orElseThrow().kind());
        assertEquals("input", step.inlineExpression().orElseThrow().inputParam());
        assertTrue(template.steps().getFirst().inlineExpression().isPresent());
    }

    // ---- OB-5: Decimal precision, totality, purity, route, guard, inline await projector ----

    @Test
    void ob5RejectsImpureCallsRawDivisionZeroDivisorFloatDecimalMixAndNonTotalRoute() {
        String impureNow = """
            app "Impure" via local on compute
            record In
              id: string
            record Out
              ts: string
            pipeline of Out: main
              project In: Out (ts = now())
            """;
        TplDiagnosticException exNow = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", impureNow));
        assertTrue(exNow.getMessage().contains("Unsupported or impure"), exNow.getMessage());

        String rawDiv = """
            app "RawDiv" via local on compute
            record In
              total: decimal
              count: int64
            record Out
              avg: decimal
            pipeline of Out: main
              project In: Out (avg = input.total / input.count)
            """;
        TplDiagnosticException exDiv = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", rawDiv));
        assertTrue(exDiv.getMessage().contains("Raw division '/' is prohibited"), exDiv.getMessage());

        String zeroDiv = """
            app "ZeroDiv" via local on compute
            record In
              total: decimal
            record Out
              avg: decimal
            pipeline of Out: main
              project In: Out (avg = round(input.total / 0, 2, HALF_UP))
            """;
        TplDiagnosticException exZero = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", zeroDiv));
        assertTrue(exZero.getMessage().contains("Division by literal zero"), exZero.getMessage());

        String floatMix = """
            app "FloatMix" via local on compute
            record In
              price: decimal
              ratio: float64
            record Out
              total: decimal
            pipeline of Out: main
              project In: Out (total = input.price * input.ratio)
            """;
        TplDiagnosticException exFloat = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", floatMix));
        assertTrue(exFloat.getMessage().contains("silent precision loss"), exFloat.getMessage());

        String nonTotalRoute = """
            app "NonTotal" via local on compute
            record In
              amount: decimal
            record Ok
              amount: decimal
            union Decision
              ok: Ok
            pipeline of Decision: main
              route In to Decision
                when input.amount > 0.00: ok (amount = input.amount)
            """;
        TplDiagnosticException exRoute = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", nonTotalRoute));
        assertTrue(exRoute.getMessage().contains("otherwise"), exRoute.getMessage());
    }

    @Test
    void ob5CompilesExactDecimalDivideGuardRouteExplodeAndInlineAwaitProjector() throws Exception {
        String source = """
            module com.example.payments
            app "Payments" via local on compute

            record PaymentReq
              orderId: string
              total: decimal
              installments: int64
            record PaymentPlan
              orderId: string
              perInstallment: decimal
            record PendingApproval
              orderId: string
              perInstallment: decimal
            record ApprovalAnswer
              approved: bool
              reviewer?: string
            record ApprovedPlan
              orderId: string
              perInstallment: decimal
              reviewer: string
            record RejectedPlan
              orderId: string
              reason: string
            union PaymentDecision
              approved: ApprovedPlan
              rejected: RejectedPlan

            pipeline of PaymentDecision: main
              guard PaymentReq (
                when = input.total > 0.00 && input.installments > 0,
                code = "INVALID_PAYMENT",
                reason = concat("invalid order ", input.orderId)
              ) as "Validate payment"
              compute PaymentReq as "Compute installment": PaymentPlan (
                orderId = input.orderId,
                perInstallment = round(input.total / input.installments, 2, HALF_UP)
              )
              request PaymentPlan using RequestApprovalService as "Await approval"
                await PendingApproval (
                  timeout = 24h,
                  transport = interactionApi,
                  completion = ApprovalAnswer using when (
                    answer.approved: approved (
                      orderId = pending.orderId,
                      perInstallment = pending.perInstallment,
                      reviewer = answer.reviewer ?? "auto"
                    ),
                    otherwise: rejected (
                      orderId = pending.orderId,
                      reason = "declined by reviewer"
                    )
                  )
                )
            """;
        Path file = tempDir.resolve("payments.tpl");
        Files.writeString(file, source);

        PipelineYamlConfig yaml = new PipelineYamlConfigLoader().load(file);
        assertEquals(3, yaml.steps().size());

        InlineStepContract guard = yaml.steps().get(0).inlineExpression().orElseThrow();
        assertEquals(InlineStepKind.GUARD, guard.kind());
        assertEquals("INVALID_PAYMENT", guard.rejectSpec().orElseThrow().code());
        assertTrue(guard.canonicalFingerprint().startsWith("sha256:"));

        InlineStepContract project = yaml.steps().get(1).inlineExpression().orElseThrow();
        assertEquals(InlineStepKind.PROJECT, project.kind());
        PureExpr.RecordConstruct rec = assertInstanceOf(PureExpr.RecordConstruct.class, project.body());
        PureExpr.DecimalDivide div = assertInstanceOf(PureExpr.DecimalDivide.class, rec.fields().get("perInstallment"));
        assertEquals(2, div.scale());
        assertEquals(RoundingMode.HALF_UP, div.roundingMode());

        PipelineYamlStep awaitStep = yaml.steps().get(2);
        assertNotNull(awaitStep.awaitConfig());
        InlineAwaitProjectorContract proj = awaitStep.awaitConfig().completion().orElseThrow().inlineProjector().orElseThrow();
        assertEquals("pending", proj.pendingParam());
        assertEquals("answer", proj.answerParam());
        assertEquals("PendingApproval", proj.pendingTypeName());
        assertEquals("ApprovalAnswer", proj.answerTypeName());
        assertEquals("PaymentDecision", proj.outputTypeName());
        assertInstanceOf(PureExpr.WhenExpr.class, proj.body());
    }

    @Test
    void ob5CompilesInlineRouteStageAndRejectsInlineFanOut() {
        String source = """
            module com.example.route
            app "StreamRoute" via local on compute

            record Batch
              items: list<Item>
            record Item
              id: string
              amount: decimal
            record LargeItem
              id: string
            record SmallItem
              id: string
            union ClassifiedItem
              large: LargeItem
              small: SmallItem

            pipeline of ClassifiedItem*: main
              expand Batch
              route Item* to ClassifiedItem
                when input.amount >= 100.00: large (id = input.id)
                otherwise: small (id = input.id)
            """;
        TplCompilerFrontend.TplCompilationResult lowered = TplCompilerFrontend.compileString("route.tpl", source);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> steps = (List<Map<String, Object>>) lowered.document().get("steps");
        assertEquals(2, steps.size());
        assertEquals("ONE_TO_MANY", steps.get(0).get("cardinality"));
        assertEquals("ONE_TO_ONE", steps.get(1).get("cardinality"));
        @SuppressWarnings("unchecked")
        Map<String, Object> routeMap = (Map<String, Object>) steps.get(1).get("inlineExpression");
        assertEquals("ROUTE", routeMap.get("kind"));

        String invalidInlineFanOut = """
            app "InvalidFanOut" via local on compute
            record Batch
              items: list<Item>
            record Item
              id: string
            pipeline of Item*: main
              explode Batch: input.items
            """;
        TplDiagnosticException ex = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("fanout.tpl", invalidInlineFanOut));
        assertTrue(ex.getMessage().contains("ONE_TO_ONE"), ex.getMessage());
    }

    // ---- OB-8: Structured parallel/join Fork-Join compile-time safety & lowering ----

    @Test
    void ob8RejectsUnsafeParallelArmsAndLeakedSyntheticJoin() {
        String commandInPar = """
            app "UnsafePar" via local on compute
            connector gh = github.api@1
            record Req
              repo: string
            record A
              ok: bool
            record B
              ok: bool
            record Joined
              a: A
              b: B
            pipeline of Joined: main
              parallel Req
                a: query using gh.read@1
                b: command using gh.write@1
              join Joined
            """;
        TplDiagnosticException exCmd = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", commandInPar));
        assertTrue(exCmd.getMessage().contains("command"), exCmd.getMessage());

        String awaitInPar = """
            app "UnsafeAwaitPar" via local on compute
            record Req
              id: string
            record A
              ok: bool
            record B
              ok: bool
            record Joined
              a: A
              b: B
            pipeline of Joined: main
              parallel Req
                a: fetch using ServiceA
                b:
                  fetch using ServiceB
                    await B (timeout = 1h, transport = webhook)
              join Joined
            """;
        TplDiagnosticException exAwait = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", awaitInPar));
        assertTrue(exAwait.getMessage().contains("await"), exAwait.getMessage());

        String streamInPar = """
            app "UnsafeStreamPar" via local on compute
            record Req
              id: string
            record A
              ok: bool
            record B
              ok: bool
            record Joined
              a: A
              b: B
            pipeline of Joined: main
              parallel Req
                a of A*: expand using ExpandA
                b of B: fetch using ServiceB
              join Joined
            """;
        TplDiagnosticException exStream = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", streamInPar));
        assertTrue(exStream.getMessage().contains("unary"), exStream.getMessage());

        String singleArm = """
            app "SingleArm" via local on compute
            record Req
              id: string
            record A
              ok: bool
            record Joined
              a: A
            pipeline of Joined: main
              parallel Req
                a: fetch using ServiceA
              join Joined
            """;
        TplDiagnosticException exSingle = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", singleArm));
        assertTrue(exSingle.getMessage().contains("at least 2"), exSingle.getMessage());

        String nestedPar = """
            app "NestedPar" via local on compute
            record Req
              id: string
            record A
              ok: bool
            record B
              ok: bool
            record Joined
              a: A
              b: B
            pipeline of Joined: main
              parallel Req
                a:
                  parallel Req
                    x of A: fetch using ServiceA
                    y of B: fetch using ServiceB
                  join Joined
                b: fetch using ServiceB
              join Joined
            """;
        TplDiagnosticException exNested = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", nestedPar));
        assertTrue(exNested.getMessage().contains("Nested 'parallel'"), exNested.getMessage());

        String transitiveCommandCall = """
            app "TransitiveCmd" via local on compute
            connector gh = github.api@1
            record Req
              id: string
            record A
              ok: bool
            record B
              ok: bool
            record Joined
              a: A
              b: B
            pipeline of B: mutate
              command Req using gh.write@1
            pipeline of Joined: main
              parallel Req
                a: query using gh.read@1
                b: pipeline using mutate
              join Joined
            """;
        TplDiagnosticException exTrans = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", transitiveCommandCall));
        assertTrue(exTrans.getMessage().contains("command"), exTrans.getMessage());

        String leakedSyntheticJoin = """
            app "LeakJoin" via local on compute
            record Req
              id: string
            record A
              v: string
            record B
              v: string
            pipeline of A: main
              parallel Req
                a of A: fetch using ServiceA
                b of B: fetch using ServiceB
              join LocalContext
            """;
        TplDiagnosticException exLeak = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", leakedSyntheticJoin));
        assertTrue(exLeak.getMessage().contains("Synthetic parallel join record"), exLeak.getMessage());
    }

    @Test
    void ob8CompilesAllSetStyleParallelForkJoinWithSyntheticJoinAndLocalProject() throws Exception {
        String source = """
            module com.example.allset
            app "AllSetFeatureBrief" via rest on compute

            connector github = polyglot.connector@1

            record FeatureRequest
              repo: string
              featureKey: string
            record SpecDoc
              title: string
            record PullList
              count: int32
            record BranchInfo
              branch: string
            record FeatureBrief
              featureKey: string
              specTitle: string
              openPrCount: int32
              branchName: string

            pipeline of FeatureBrief: main
              parallel FeatureRequest
                spec of SpecDoc: query using github.readSpec@1
                pulls of PullList: query using github.listPulls@1
                branch of BranchInfo: compute: BranchInfo (branch = concat("feat/", input.featureKey))
              join FeatureContext as "Fetch feature context"
              assemble FeatureContext as "Assemble feature brief": FeatureBrief (
                featureKey = input.branch.branch,
                specTitle = input.spec.title,
                openPrCount = input.pulls.count,
                branchName = input.branch.branch
              )
            """;
        Path file = tempDir.resolve("allset-par.tpl");
        Files.writeString(file, source);

        PipelineYamlConfig yaml = new PipelineYamlConfigLoader().load(file);
        PipelineTemplateConfig template = new PipelineTemplateConfigLoader().load(file);

        assertEquals(2, yaml.steps().size());
        PipelineYamlStep parStep = yaml.steps().get(0);
        assertEquals("parallel", parStep.kind());
        ParallelForkJoinContract par = parStep.parallel().orElseThrow();
        assertTrue(par.syntheticJoin());
        assertEquals("FeatureContext", par.joinTypeName());
        assertEquals(3, par.arms().size());
        assertEquals("spec", par.arms().get(0).armName());
        assertEquals("fetch-feature-context.par.spec", par.arms().get(0).armStepId());
        assertEquals("pulls", par.arms().get(1).armName());
        assertEquals("branch", par.arms().get(2).armName());
        assertTrue(template.typeModel().contains(par.joinTypeName()));

        PipelineTemplateStep projectStep = template.steps().get(1);
        assertEquals(par.joinTypeName(), projectStep.inputTypeName());
        assertEquals("FeatureBrief", projectStep.outputTypeName());
        assertTrue(projectStep.inlineExpression().isPresent());
    }

    // ---- CodeRabbit Stack 2 Regression Tests ----

    @Test
    void crTypeCheckerRegressions() {
        // CR #4: route otherwise: null rejected
        String routeNull = """
            app "RouteNull" via local on compute
            record In
              flag: bool
            record Ok
              id: string
            union Decision
              ok: Ok
            pipeline of Decision: main
              route In to Decision
                when input.flag: ok (id = "yes")
                otherwise: null
            """;
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("test.tpl", routeNull));

        // CR #5: int32 overflow rejected, Integer.MAX_VALUE accepted
        String int32Overflow = """
            app "Int32Overflow" via local on compute
            record In
              id: string
            record Out
              n: int32
            pipeline of Out: main
              project In: Out (n = 2147483648)
            """;
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("test.tpl", int32Overflow));

        String int32Max = """
            app "Int32Max" via local on compute
            record In
              id: string
            record Out
              n: int32
            pipeline of Out: main
              project In: Out (n = 2147483647)
            """;
        assertDoesNotThrow(() -> TplCompilerFrontend.compileString("test.tpl", int32Max));

        // CR #6: required primary ?? optional fallback stays required
        String reqCoalesceOpt = """
            app "ReqCoalesce" via local on compute
            record In
              title: string
              backup?: string
            record Out
              label: string
            pipeline of Out: main
              project In: Out (label = input.title ?? input.backup)
            """;
        assertDoesNotThrow(() -> TplCompilerFrontend.compileString("test.tpl", reqCoalesceOpt));

        // CR #7: unary operator on list rejected
        String unaryList = """
            app "UnaryList" via local on compute
            record In
              flags: list<bool>
            record Out
              ok: bool
            pipeline of Out: main
              project In: Out (ok = !input.flags)
            """;
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("test.tpl", unaryList));

        // CR #8: ordered comparison on lists rejected
        String cmpList = """
            app "CmpList" via local on compute
            record In
              a: list<int64>
              b: list<int64>
            record Out
              ok: bool
            pipeline of Out: main
              project In: Out (ok = input.a < input.b)
            """;
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("test.tpl", cmpList));

        // CR #9: list passed to wrapper constructor rejected
        String wrapList = """
            app "WrapList" via local on compute
            wrap Tag = string
            record In
              tags: list<string>
            record Out
              tag: Tag
            pipeline of Out: main
              project In: Out (tag = Tag(input.tags))
            """;
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("test.tpl", wrapList));

        // CR #10: list as needle for `in` rejected
        String inListNeedle = """
            app "InNeedle" via local on compute
            record In
              items: list<string>
            record Out
              ok: bool
            pipeline of Out: main
              project In: Out (ok = input.items in input.items)
            """;
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("test.tpl", inListNeedle));

        // CR #11: repeated field with minItems >= 1 cannot be omitted
        String minItemsOmitted = """
            app "MinItems" via local on compute
            record In
              id: string
            record Out
              id: string
              tags: list<string> (minItems = 1)
            pipeline of Out: main
              project In: Out (id = input.id)
            """;
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("test.tpl", minItemsOmitted));

        // CR #12: narrowing int64 -> int32 rejected
        String narrowInt = """
            app "Narrow" via local on compute
            record In
              big: int64
            record Out
              small: int32
            pipeline of Out: main
              project In: Out (small = input.big)
            """;
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("test.tpl", narrowInt));

        // CR #13: mixed list and scalar in when rejected
        String mixedWhen = """
            app "MixedWhen" via local on compute
            record In
              flag: bool
              one: string
              many: list<string>
            record Out
              val: string
            pipeline of Out: main
              project In: Out (val = when (input.flag: input.many, otherwise: input.one))
            """;
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("test.tpl", mixedWhen));

        // CR #16: absent(...) call works distinct from absent literal
        String absentCall = """
            app "AbsentCall" via local on compute
            record In
              note?: string
            record Out
              missing: bool
              note?: string
            pipeline of Out: main
              project In: Out (missing = absent(input.note), note = absent)
            """;
        assertDoesNotThrow(() -> TplCompilerFrontend.compileString("test.tpl", absentCall));
    }

    @Test
    void crLowererAndParserRegressions() {
        // CR #14: duplicate guard code field rejected
        String dupGuardCode = """
            app "DupGuard" via local on compute
            record In
              ok: bool
            pipeline of In: main
              guard In (when = input.ok, code = "A", code = "B", reason = "bad")
            """;
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("test.tpl", dupGuardCode));

        // CR #18: terminal inline and parallel steps in match arm preserve terminal flag
        String terminalInline = """
            app "TermInline" via local on compute
            record A
              id: string
            record B
              id: string
            record Done
              id: string
            union Choice
              a: A
              b: B
            pipeline of Done: main
              classify Choice
              match Choice
                a: terminal
                  finish A: Done (id = input.id)
                b:
                  finish B: Done (id = input.id)
            """;
        TplCompilerFrontend.TplCompilationResult loweredTerm = TplCompilerFrontend.compileString("term.tpl", terminalInline);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> termSteps = (List<Map<String, Object>>) loweredTerm.document().get("steps");
        assertEquals(Boolean.TRUE, termSteps.get(1).get("terminal"));

        // CR #20: parallel arm cannot populate repeated join field
        String parRepeatedField = """
            app "ParListField" via local on compute
            record Req
              id: string
            record A
              v: string
            record Joined
              a: list<A>
              b: A
            pipeline of Joined: main
              parallel Req
                a of A: fetch using SvcA
                b of A: fetch using SvcB
              join Joined
            """;
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("test.tpl", parRepeatedField));

        // CR #21: join record with required minItems >= 1 list field cannot omit arm
        String parRequiredList = """
            app "ParReqList" via local on compute
            record Req
              id: string
            record A
              v: string
            record Joined
              a: A
              b: A
              extra: list<string> (minItems = 1)
            pipeline of Joined: main
              parallel Req
                a: fetch using SvcA
                b: fetch using SvcB
              join Joined
            """;
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("test.tpl", parRequiredList));

        // CR #32: stream loading rejects include(...) inside project/guard/route await modifiers
        String streamIncludeInProject = """
            app "StreamInc" via local on compute
            record In
              id: string
            record Out
              id: string
            pipeline of Out: main
              project In: Out (id = input.id)
                await Out (timeout = 1h, transport = interactionApi, note = include("asset.txt"))
            """;
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("stream.tpl", streamIncludeInProject));

        // CR #34: same-named parallel arm steps with plugin on only one arm rejected
        String parPluginCollision = """
            app "ParPlugin" via local on compute
            plugin persist = org.example.PersistPlugin
            record Req
              id: string
            record A
              v: string
            record Joined
              a: A
              b: A
            pipeline of Joined: main
              parallel Req
                a: fetch using SvcA and persist as "Load"
                b: fetch using SvcB as "Load"
              join Joined
            """;
        assertThrows(TplDiagnosticException.class, () -> TplCompilerFrontend.compileString("test.tpl", parPluginCollision));
    }

    @Test
    void crCodecCanonicalizerBundleAndTemplateLoaderRegressions() throws Exception {
        // CR #1: ParallelContractCodec rejects non-Boolean syntheticJoin
        Map<String, Object> badSynthetic = new LinkedHashMap<>();
        badSynthetic.put("parentStepName", "Join Step");
        badSynthetic.put("inputTypeName", "Req");
        badSynthetic.put("joinTypeName", "Joined");
        badSynthetic.put("syntheticJoin", "true");
        badSynthetic.put("arms", List.of(
            Map.of("armName", "a", "armStepId", "join-step.par.a", "inputTypeName", "Req", "outputTypeName", "A", "steps", List.of()),
            Map.of("armName", "b", "armStepId", "join-step.par.b", "inputTypeName", "Req", "outputTypeName", "B", "steps", List.of())
        ));
        assertThrows(IllegalArgumentException.class, () -> ParallelContractCodec.fromMap(badSynthetic));

        // CR #30: ParallelForkJoinContract trims names BEFORE computing fingerprint so round-trip succeeds
        ParallelForkJoinContract untrimmed = ParallelForkJoinContract.of(
            "  Join Step  ", "  Req  ", "  Joined  ", false,
            List.of(
                new ParallelArmContract("  a ", " join-step.par.a ", " Req ", " A ", List.of(Map.of("name", "Step A"))),
                new ParallelArmContract(" b ", " join-step.par.b ", " Req ", " B ", List.of(Map.of("name", "Step B")))
            ));
        Map<String, Object> encoded = ParallelContractCodec.toMap(untrimmed);
        ParallelForkJoinContract decoded = ParallelContractCodec.fromMap(encoded);
        assertEquals(untrimmed.canonicalFingerprint(), decoded.canonicalFingerprint());

        // CR #23: PipelineBundleStepDescriptor deeply snapshots nested maps/lists
        Map<String, Object> mutableInline = new LinkedHashMap<>();
        List<Object> nestedList = new ArrayList<>();
        nestedList.add("x");
        mutableInline.put("nested", nestedList);
        PipelineBundleStepDescriptor desc = new PipelineBundleStepDescriptor(
            0, "Step", "expression", "ONE_TO_ONE", "In", "Out",
            null, null, Map.of(), Map.of(), mutableInline, Map.of());
        nestedList.add("mutated");
        assertEquals(List.of("x"), desc.inlineExpression().get("nested"));

        // CR #24–#29: PureExprCanonicalizer strict validation
        assertThrows(IllegalArgumentException.class, () -> PureExprCanonicalizer.fromMap(Map.of(
            "node", "decimalDivide",
            "numerator", Map.of("node", "int", "value", 1),
            "denominator", Map.of("node", "int", "value", 2),
            "scale", Long.MAX_VALUE,
            "roundingMode", "HALF_UP")));
        assertThrows(IllegalArgumentException.class, () -> PureExprCanonicalizer.canonicalJson(
            Map.of("bad", Double.NaN)));
        assertThrows(IllegalArgumentException.class, () -> PureExprCanonicalizer.fromMap(Map.of(
            "node", "int", "value", 1.5d)));
        assertThrows(IllegalArgumentException.class, () -> PureExprCanonicalizer.fromStepMap(Map.of(
            "kind", "PROJECT", "inputParam", "input", "inputTypeName", "In", "outputTypeName", "Out",
            "body", Map.of("node", "var", "name", "input"),
            "reject", "not-a-map")));
        assertThrows(IllegalArgumentException.class, () -> PureExprCanonicalizer.fromStepMap(Map.of(
            "kind", "PROJECT", "inputParam", "input", "inputTypeName", "In", "outputTypeName", "Out",
            "body", Map.of("node", "var", "name", "input"),
            "canonicalFingerprint", 12345)));
        assertThrows(IllegalArgumentException.class, () -> PureExprCanonicalizer.canonicalJson(
            Map.of("bad", "\uD800")));

        // CR #2: PipelineTemplateConfigLoader rejects v2 inlineExpression/parallel and v3 malformed/missing contracts
        String v2InlineYaml = """
            version: 2
            appName: "V2Bad"
            basePackage: "com.example"
            transport: "LOCAL"
            steps:
              - name: "Bad"
                cardinality: "ONE_TO_ONE"
                inputTypeName: "In"
                outputTypeName: "Out"
                inlineExpression:
                  kind: "PROJECT"
            """;
        Path v2File = tempDir.resolve("v2-bad.yaml");
        Files.writeString(v2File, v2InlineYaml);
        assertThrows(IllegalStateException.class, () -> new PipelineTemplateConfigLoader().load(v2File));

        String v3MissingParallel = """
            version: 3
            app: "V3Bad"
            module: "com.example"
            transport: "LOCAL"
            types:
              In:
                fields:
                  - [id, string]
              Out:
                fields:
                  - [id, string]
            steps:
              - name: "Par"
                kind: "parallel"
                cardinality: "ONE_TO_ONE"
                input: "In"
                output: "Out"
            """;
        Path v3File = tempDir.resolve("v3-missing-parallel.yaml");
        Files.writeString(v3File, v3MissingParallel);
        assertThrows(IllegalStateException.class, () -> new PipelineTemplateConfigLoader().load(v3File));
    }
}
