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

import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pipelineframework.config.expression.InlineAwaitProjectorContract;
import org.pipelineframework.config.expression.InlineStepContract;
import org.pipelineframework.config.expression.InlineStepKind;
import org.pipelineframework.config.expression.PureExpr;
import org.pipelineframework.config.parallel.ParallelForkJoinContract;
import org.pipelineframework.config.pipeline.PipelineYamlConfig;
import org.pipelineframework.config.pipeline.PipelineYamlConfigLoader;
import org.pipelineframework.config.pipeline.PipelineYamlStep;
import org.pipelineframework.config.template.PipelineTemplateConfig;
import org.pipelineframework.config.template.PipelineTemplateConfigLoader;
import org.pipelineframework.config.template.PipelineTemplateStep;

import static org.junit.jupiter.api.Assertions.*;

class TplExpressionsAndParallelTest {

    @TempDir
    Path tempDir;

    // ---- OB-4: Tri-state ADR-0016 presence & nullability checks ----

    @Test
    void ob4RejectsUnguardedOptionalAndNullableDereferenceAndAssignment() {
        String optionalDeref = """
            app "TriState" via local on compute
            record Customer { name: string, vip: bool }
            record Input { customer?: Customer }
            record Output { name: string }
            pipeline main: Input -> Output {
              .project -> Output { name = it.customer.name }
            }
            """;
        TplDiagnosticException ex1 = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", optionalDeref));
        assertTrue(ex1.getMessage().contains("optional or nullable"), ex1.getMessage());

        String nullableDeref = """
            app "TriState" via local on compute
            record Customer { name: string }
            record Input { customer: Customer? }
            record Output { name: string }
            pipeline main: Input -> Output {
              .project -> Output { name = it.customer.name }
            }
            """;
        TplDiagnosticException ex2 = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", nullableDeref));
        assertTrue(ex2.getMessage().contains("optional or nullable"), ex2.getMessage());

        String optionalToRequired = """
            app "TriState" via local on compute
            record Input { note?: string }
            record Output { note: string }
            pipeline main: Input -> Output {
              .project -> Output { note = it.note }
            }
            """;
        TplDiagnosticException ex3 = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", optionalToRequired));
        assertTrue(ex3.getMessage().contains("Optional-presence"), ex3.getMessage());

        String nullableToNonNull = """
            app "TriState" via local on compute
            record Input { note: string? }
            record Output { note: string }
            pipeline main: Input -> Output {
              .project -> Output { note = it.note }
            }
            """;
        TplDiagnosticException ex4 = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", nullableToNonNull));
        assertTrue(ex4.getMessage().contains("Nullable"), ex4.getMessage());

        String nullToNonNull = """
            app "TriState" via local on compute
            record Input { id: string }
            record Output { note: string }
            pipeline main: Input -> Output {
              .project -> Output { note = null }
            }
            """;
        TplDiagnosticException ex5 = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", nullToNonNull));
        assertTrue(ex5.getMessage().contains("null"), ex5.getMessage());

        String absentToRequired = """
            app "TriState" via local on compute
            record Input { id: string }
            record Output { note: string }
            pipeline main: Input -> Output {
              .project -> Output { note = absent }
            }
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
            record Customer { name: string, vip: bool }
            record Input {
              customer?: Customer?,
              note?: string,
              tag: string?
            }
            record Output {
              customerName: string,
              isVip: bool,
              note?: string,
              tag: string?,
              fallbackTag: string
            }
            pipeline main: Input -> Output {
              .project -> Output {
                customerName = when {
                  present(it.customer) => it.customer.name
                  otherwise => "guest"
                },
                isVip = present(it.customer) && it.customer.vip,
                note = it.note,
                tag = it.tag,
                fallbackTag = it.tag ?? it.note ?? "none"
              } as "Project customer"
            }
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
        assertTrue(template.steps().getFirst().inlineExpression().isPresent());
    }

    // ---- OB-5: Decimal precision, totality, purity, route, guard, inline await projector ----

    @Test
    void ob5RejectsImpureCallsRawDivisionFloatDecimalMixAndNonTotalRoute() {
        String impureNow = """
            app "Impure" via local on compute
            record In { id: string }
            record Out { ts: string }
            pipeline main: In -> Out {
              .project -> Out { ts = now() }
            }
            """;
        TplDiagnosticException exNow = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", impureNow));
        assertTrue(exNow.getMessage().contains("Unsupported or impure"), exNow.getMessage());

        String rawDiv = """
            app "RawDiv" via local on compute
            record In { total: decimal, count: int64 }
            record Out { avg: decimal }
            pipeline main: In -> Out {
              .project -> Out { avg = it.total / it.count }
            }
            """;
        TplDiagnosticException exDiv = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", rawDiv));
        assertTrue(exDiv.getMessage().contains("Raw division '/' is prohibited"), exDiv.getMessage());

        String floatMix = """
            app "FloatMix" via local on compute
            record In { price: decimal, ratio: float64 }
            record Out { total: decimal }
            pipeline main: In -> Out {
              .project -> Out { total = it.price * it.ratio }
            }
            """;
        TplDiagnosticException exFloat = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", floatMix));
        assertTrue(exFloat.getMessage().contains("silent precision loss"), exFloat.getMessage());

        String nonTotalRoute = """
            app "NonTotal" via local on compute
            record In { amount: decimal }
            record Ok { amount: decimal }
            union Decision = ok(Ok)
            pipeline main: In -> Decision {
              .route -> Decision {
                when it.amount > 0.00 => ok { amount = it.amount }
              }
            }
            """;
        TplDiagnosticException exRoute = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", nonTotalRoute));
        assertTrue(exRoute.getMessage().contains("otherwise"), exRoute.getMessage());
    }

    @Test
    void ob5CompilesExactDecimalDivideGuardRouteAndInlineAwaitProjector() throws Exception {
        String source = """
            module com.example.payments
            app "Payments" via local on compute

            record PaymentReq {
              orderId: string,
              total: decimal,
              installments: int64
            }
            record PaymentPlan {
              orderId: string,
              perInstallment: decimal
            }
            record PendingApproval {
              orderId: string,
              perInstallment: decimal
            }
            record ApprovalAnswer {
              approved: bool,
              reviewer?: string
            }
            record ApprovedPlan {
              orderId: string,
              perInstallment: decimal,
              reviewer: string
            }
            record RejectedPlan {
              orderId: string,
              reason: string
            }
            union PaymentDecision = approved(ApprovedPlan) | rejected(RejectedPlan)

            pipeline main: PaymentReq -> PaymentDecision {
              .guard(it.total > 0.00 && it.installments > 0, reject = {
                code: "INVALID_PAYMENT",
                reason: concat("invalid order ", it.orderId)
              }) as "Validate payment"
              .project -> PaymentPlan {
                orderId = it.orderId,
                perInstallment = round(it.total / it.installments, 2, HALF_UP)
              } as "Compute installment"
              .map(RequestApprovalService) -> PaymentDecision as "Await approval"
                .await(
                  immediate = PendingApproval,
                  timeout = 24h,
                  via = interactionApi,
                  completion = ApprovalAnswer |> (pending, answer) => when {
                    answer.approved => approved {
                      orderId = pending.orderId,
                      perInstallment = pending.perInstallment,
                      reviewer = answer.reviewer ?? "auto"
                    }
                    otherwise => rejected {
                      orderId = pending.orderId,
                      reason = "declined by reviewer"
                    }
                  }
                )
            }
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

    // ---- OB-8: Structured .par Fork-Join compile-time safety & lowering ----

    @Test
    void ob8RejectsUnsafeParallelArmsAndLeakedSyntheticJoin() {
        String commandInPar = """
            app "UnsafePar" via local on compute
            connector gh = github.api@1
            record Req { repo: string }
            record A { ok: bool }
            record B { ok: bool }
            record Joined { a: A, b: B }
            pipeline main: Req -> Joined {
              .par -> Joined {
                a = .query(gh.read@1) -> A,
                b = .command(gh.write@1) -> B
              }
            }
            """;
        TplDiagnosticException exCmd = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", commandInPar));
        assertTrue(exCmd.getMessage().contains(".command"), exCmd.getMessage());

        String awaitInPar = """
            app "UnsafeAwaitPar" via local on compute
            record Req { id: string }
            record A { ok: bool }
            record B { ok: bool }
            record Joined { a: A, b: B }
            pipeline main: Req -> Joined {
              .par -> Joined {
                a = .map(ServiceA) -> A,
                b = .map(ServiceB) -> B .await(immediate = B, timeout = 1h, via = webhook)
              }
            }
            """;
        TplDiagnosticException exAwait = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", awaitInPar));
        assertTrue(exAwait.getMessage().contains(".await"), exAwait.getMessage());

        String streamInPar = """
            app "UnsafeStreamPar" via local on compute
            record Req { id: string }
            record A { ok: bool }
            record B { ok: bool }
            record Joined { a: A, b: B }
            pipeline main: Req -> Joined {
              .par -> Joined {
                a = .flatMap(ExpandA) -> A,
                b = .map(ServiceB) -> B
              }
            }
            """;
        TplDiagnosticException exStream = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", streamInPar));
        assertTrue(exStream.getMessage().contains("Streaming"), exStream.getMessage());

        String singleArm = """
            app "SingleArm" via local on compute
            record Req { id: string }
            record A { ok: bool }
            record Joined { a: A }
            pipeline main: Req -> Joined {
              .par -> Joined {
                a = .map(ServiceA) -> A
              }
            }
            """;
        assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", singleArm));

        String transitiveCommandCall = """
            app "TransitiveCmd" via local on compute
            connector gh = github.api@1
            record Req { id: string }
            record A { ok: bool }
            record B { ok: bool }
            record Joined { a: A, b: B }
            pipeline mutate: Req -> B {
              .command(gh.write@1) -> B
            }
            pipeline main: Req -> Joined {
              .par -> Joined {
                a = .query(gh.read@1) -> A,
                b = .call(mutate)
              }
            }
            """;
        TplDiagnosticException exTrans = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", transitiveCommandCall));
        assertTrue(exTrans.getMessage().contains(".command"), exTrans.getMessage());

        String leakedSyntheticJoin = """
            app "LeakJoin" via local on compute
            record Req { id: string }
            record A { v: string }
            record B { v: string }
            pipeline main: Req -> A {
              .par {
                a = .map(ServiceA) -> A,
                b = .map(ServiceB) -> B
              }
            }
            """;
        TplDiagnosticException exLeak = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("test.tpl", leakedSyntheticJoin));
        assertTrue(exLeak.getMessage().contains("Anonymous .par join record"), exLeak.getMessage());
    }

    @Test
    void ob8CompilesAllSetStyleParallelForkJoinWithAnonymousJoinAndLocalProject() throws Exception {
        String source = """
            module com.example.allset
            app "AllSetFeatureBrief" via rest on compute

            connector github = polyglot.connector@1

            record FeatureRequest { repo: string, featureKey: string }
            record SpecDoc { title: string }
            record PullList { count: int32 }
            record BranchInfo { branch: string }
            record FeatureBrief {
              featureKey: string,
              specTitle: string,
              openPrCount: int32,
              branchName: string
            }

            pipeline main: FeatureRequest -> FeatureBrief {
              .par {
                spec = .query(github.readSpec@1) -> SpecDoc,
                pulls = .query(github.listPulls@1) -> PullList,
                branch = .project -> BranchInfo {
                  branch = concat("feat/", it.featureKey)
                }
              } as "Fetch feature context"
              .project -> FeatureBrief {
                featureKey = it.branch.branch,
                specTitle = it.spec.title,
                openPrCount = it.pulls.count,
                branchName = it.branch.branch
              } as "Assemble feature brief"
            }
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
}
