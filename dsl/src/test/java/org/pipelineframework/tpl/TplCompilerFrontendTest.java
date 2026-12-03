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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pipelineframework.config.pipeline.PipelineYamlConfig;
import org.pipelineframework.config.pipeline.PipelineYamlConfigLoader;
import org.pipelineframework.config.pipeline.PipelineYamlConfigLocator;
import org.pipelineframework.config.source.SourceManifest;
import org.pipelineframework.config.template.PipelineIdlStateResolver;
import org.pipelineframework.config.template.PipelineTemplateConfig;
import org.pipelineframework.config.template.PipelineTemplateConfigLoader;
import org.pipelineframework.config.template.PipelineTemplateDialect;
import org.pipelineframework.tpl.TplCompilerFrontend.TplCompilationResult;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Requirements-first tests for The Pipeline Language ({@code .tpl}) frontend (ADR-0096).
 */
class TplCompilerFrontendTest {

    @Test
    void derivesCanonicalStepNamesUsingProcessPrefixAndServiceSuffixRules() {
        assertEquals("Validate Order Request",
            TplNaming.deriveStepName("org.example.ProcessValidateOrderRequestService"));
        assertEquals("Create Pending Approval",
            TplNaming.deriveStepName("ProcessCreatePendingApprovalReactiveService"));
        assertEquals("Score Payment",
            TplNaming.deriveStepName("scorePayment"));
        assertEquals("Execute Approved Actions",
            TplNaming.deriveStepName("execute-approved-actions"));
        assertEquals("validateorderrequest",
            TplNaming.normalizeStepToken("Process Validate Order Request"));
        assertEquals("validateorderrequest",
            TplNaming.normalizeStepToken("ValidateOrderRequestService"));
    }

    @Test
    void restaurantApprovalTplMatchesYamlTemplateModelAndIdlIdentically(@TempDir Path tempDir) throws Exception {
        String yaml = """
            version: 3
            appName: Restaurant Approval
            basePackage: org.pipelineframework.restaurantapproval
            transport: REST
            platform: COMPUTE
            contract: { input: PlaceRestaurantOrderRequest, output: TerminalOrderState }
            types:
              PlaceRestaurantOrderRequest:
                java: org.pipelineframework.restaurantapproval.common.domain.PlaceRestaurantOrderRequest
                fields:
                  - [requestId, uuid]
                  - [customerName, string]
                  - [totalAmount, decimal]
              ValidatedRestaurantOrderRequest:
                java: org.pipelineframework.restaurantapproval.common.domain.ValidatedRestaurantOrderRequest
                fields:
                  - [requestId, uuid]
                  - [validatedAt, timestamp]
              PendingRestaurantApproval:
                java: org.pipelineframework.restaurantapproval.common.domain.PendingRestaurantApproval
                fields:
                  - [orderId, uuid]
                  - [createdAt, timestamp]
              RestaurantOrderAccepted:
                java: org.pipelineframework.restaurantapproval.common.domain.RestaurantOrderAccepted
                fields:
                  - [orderId, uuid]
                  - [note, string]
              RestaurantOrderDeclined:
                java: org.pipelineframework.restaurantapproval.common.domain.RestaurantOrderDeclined
                fields:
                  - [orderId, uuid]
                  - [declineReason, string]
              TerminalOrderState:
                java: org.pipelineframework.restaurantapproval.common.domain.TerminalOrderState
                fields:
                  - [orderId, uuid]
                  - [outcome, string]
              RestaurantDecision:
                java: org.pipelineframework.restaurantapproval.common.domain.RestaurantDecision
                variants:
                  accepted: RestaurantOrderAccepted
                  declined: RestaurantOrderDeclined
            steps:
              - name: Validate Order Request
                service: org.pipelineframework.restaurantapproval.validate_order_request.service.ProcessValidateOrderRequestService
                cardinality: ONE_TO_ONE
                input: PlaceRestaurantOrderRequest
                output: ValidatedRestaurantOrderRequest
                java:
                  input: org.pipelineframework.restaurantapproval.common.domain.PlaceRestaurantOrderRequest
                  output: org.pipelineframework.restaurantapproval.common.domain.ValidatedRestaurantOrderRequest
              - name: Create Pending Approval
                service: org.pipelineframework.restaurantapproval.create_pending_approval.service.ProcessCreatePendingApprovalService
                cardinality: ONE_TO_ONE
                input: ValidatedRestaurantOrderRequest
                output: RestaurantDecision
                java:
                  input: org.pipelineframework.restaurantapproval.common.domain.ValidatedRestaurantOrderRequest
                  output: org.pipelineframework.restaurantapproval.common.domain.RestaurantDecision
                await:
                  operationOutput:
                    type: PendingRestaurantApproval
                    java: org.pipelineframework.restaurantapproval.common.domain.PendingRestaurantApproval
                  timeout: PT30M
                  idempotency:
                    fields: [orderId]
                  correlation:
                    strategy: interactionId
                  transport:
                    type: interaction-api
              - name: Finalize Restaurant Decision
                service: org.pipelineframework.restaurantapproval.finalize_restaurant_decision.service.ProcessFinalizeRestaurantDecisionService
                cardinality: ONE_TO_ONE
                input: RestaurantDecision
                output: TerminalOrderState
                java:
                  input: org.pipelineframework.restaurantapproval.common.domain.RestaurantDecision
                  output: org.pipelineframework.restaurantapproval.common.domain.TerminalOrderState
                terminal: true
            """;

        String tpl = """
            module org.pipelineframework.restaurantapproval
            app "Restaurant Approval" via rest on compute

            import java org.pipelineframework.restaurantapproval.validate_order_request.service.ProcessValidateOrderRequestService
            import java org.pipelineframework.restaurantapproval.create_pending_approval.service.ProcessCreatePendingApprovalService
            import java org.pipelineframework.restaurantapproval.finalize_restaurant_decision.service.ProcessFinalizeRestaurantDecisionService

            java org.pipelineframework.restaurantapproval.common.domain {
              record PlaceRestaurantOrderRequest(requestId: uuid, customerName: string, totalAmount: decimal)
              record ValidatedRestaurantOrderRequest(requestId: uuid, validatedAt: timestamp)
              record PendingRestaurantApproval(orderId: uuid, createdAt: timestamp)
              record RestaurantOrderAccepted(orderId: uuid, note: string)
              record RestaurantOrderDeclined(orderId: uuid, declineReason: string)
              record TerminalOrderState(orderId: uuid, outcome: string)
              union RestaurantDecision = accepted(RestaurantOrderAccepted) | declined(RestaurantOrderDeclined)
            }

            pipeline main: PlaceRestaurantOrderRequest -> TerminalOrderState {
              .map(ProcessValidateOrderRequestService) -> ValidatedRestaurantOrderRequest
              .map(ProcessCreatePendingApprovalService) -> RestaurantDecision
                .await(
                  immediate = PendingRestaurantApproval,
                  timeout = 30m,
                  idempotency = [orderId],
                  correlation = interactionId,
                  transport = interactionApi
                )
              .map(ProcessFinalizeRestaurantDecisionService).terminal
            }
            """;

        Path yamlFile = tempDir.resolve("yaml/pipeline.yaml");
        Path tplFile = tempDir.resolve("tpl/pipeline.tpl");
        Files.createDirectories(yamlFile.getParent());
        Files.createDirectories(tplFile.getParent());
        Files.writeString(yamlFile, yaml);
        Files.writeString(tplFile, tpl);

        PipelineTemplateConfigLoader templateLoader = new PipelineTemplateConfigLoader();
        PipelineTemplateConfig fromYaml = templateLoader.load(yamlFile);
        PipelineTemplateConfig fromTpl = templateLoader.load(tplFile);

        assertEquals(PipelineTemplateDialect.V3, fromTpl.dialect());
        assertEquals(fromYaml.appName(), fromTpl.appName());
        assertEquals(fromYaml.basePackage(), fromTpl.basePackage());
        assertEquals(fromYaml.transport(), fromTpl.transport());
        assertEquals(fromYaml.platform(), fromTpl.platform());
        assertEquals(fromYaml.inputContract(), fromTpl.inputContract());
        assertEquals(fromYaml.outputContract(), fromTpl.outputContract());
        assertEquals(fromYaml.typeModel().definitions(), fromTpl.typeModel().definitions());
        assertEquals(fromYaml.typeModel().javaTypeBindings(), fromTpl.typeModel().javaTypeBindings());
        assertEquals(fromYaml.steps(), fromTpl.steps());

        // OB-1: Verify identical protobuf tag allocation & IDL snapshot state
        PipelineIdlStateResolver idlResolver = new PipelineIdlStateResolver();
        var yamlIdl = idlResolver.resolve(fromYaml, null, true).state();
        var tplIdl = idlResolver.resolve(fromTpl, null, true).state();
        assertEquals(yamlIdl, tplIdl);

        PipelineYamlConfigLoader yamlConfigLoader = new PipelineYamlConfigLoader();
        PipelineYamlConfig cfgYaml = yamlConfigLoader.load(yamlFile);
        PipelineYamlConfig cfgTpl = yamlConfigLoader.load(tplFile);
        assertEquals(cfgYaml.steps(), cfgTpl.steps());
    }

    @Test
    void allSetNestedBranchingAspectAndTailRecursionLowersToExactV3Topology(@TempDir Path tempDir) throws Exception {
        String typesTpl = """
            java org.productset.app {
              record ApplicationInput(kind: string, rawLines: string)
              record ActionsFixtureInput(fixtureKey: string)
              record FeatureAssemblyStart(planDigest: string, observationId: string)
              record FeatureAssemblyReady(state: string)
              record FeatureAssemblyReport(planDigest: string, passed: list<string>[0..200], issue: string)
              record FeatureAssemblyReceiptWrite(tenant: string, planDigest: string, nodeId: string)
              record ActionsEvidenceReport(verdict: string)
              record MergeHandoffInput(scenario: string)
              record MergeHandoffReport(signal: string)
              record ApplicationResult(completion: ApplicationCompletion)

              union ApplicationChoice =
                | executeActionsFixture(ActionsFixtureInput)
                | featureAssembly(FeatureAssemblyStart)
                | mergeHandoff(MergeHandoffInput)

              union FeatureAssemblyProgress =
                | ready(FeatureAssemblyReady)
                | done(FeatureAssemblyReport)

              union FeatureAssemblyReceiptDecision =
                | receipt(FeatureAssemblyReceiptWrite)
                | assemblyDone(FeatureAssemblyReport)
                | fixtureDone(ActionsEvidenceReport)

              union FeatureAssemblyContinuation =
                | again(ApplicationInput)
                | done(FeatureAssemblyReport)

              union ApplicationCompletion =
                | actionsEvidenceChecked(ActionsEvidenceReport)
                | featureAssemblyChecked(FeatureAssemblyReport)
                | mergeHandoffEvaluated(MergeHandoffReport)
            }

            java org.productset.app.domain {
              record ReceiptCommitted(tenant: string, planDigest: string, nodeId: string)
                @mapping(persistence, org.productset.app.ReceiptEntity, via = org.productset.app.ReceiptEntityMapper)
            }

            java org.productset.actions {
              record ActionsDispatchRequest(workspaceId: string, requiredSuiteIds: list<string>[1..8])
              record ActionsAcknowledgement(runId: int64, runAttempt: int32)
              record WorkflowRunObservation(publicInteractionId: string, runId: int64)
              record ActionsRunReport(workspaceId: string, runId: int64)
              record ResultEvidenceObservation(run: ActionsRunReport, availability: string)
              record ReceiptRead(tenant: string, planDigest: string, readId: string)
              record ReceiptRow(nodeId: string, receipt: string) from ReceiptRows.ReceiptRow
              record ReceiptRows(request: ReceiptRead, rows: list<ReceiptRow>[0..200])
            }
            """;

        String mainTpl = """
            module org.productset.app
            app "All set" via rest on function

            import ./types/allset-types.tpl
            import java org.productset.app.*

            connector actions = github.actions@1
            connector receipts = pvs.receipts@1

            aspect persistence = org.pipelineframework.plugin.persistence.PersistenceService

            pipeline execute-approved-actions: ActionsDispatchRequest -> FeatureAssemblyReceiptDecision {
              .command(actions.dispatch.verified@1, id = ActionsCommandId, duplicates = returnRecorded) -> ActionsRunReport
                .await(
                  immediate = ActionsAcknowledgement,
                  timeout = 30m,
                  correlation = signedResumeToken,
                  callback = completed(endpoint = ActionsCallbackEndpointResolver, auth = ActionsCallbackAuthenticator),
                  completion = WorkflowRunObservation |> ActionsCompletionProjector
                ) as "Dispatch approved Actions workflow with native Await"
              .query(actions.observe.result@1) -> ResultEvidenceObservation
                .capture(workspaceId, runId) as "Observe result artifact"
              .map(ValidateActionsEvidenceService) -> ActionsEvidenceReport as "Validate required result evidence"
              .map(ProjectFeatureAssemblyReceipt) -> FeatureAssemblyReceiptDecision as "Project admitted feature evidence"
            }

            pipeline observe-assembly-retry: FeatureAssemblyStart -> FeatureAssemblyProgress {
              .map(ScopeFeatureAssemblyRetry) -> ReceiptRead
              .query(receipts.observe.receipts@1) -> ReceiptRows
                .capture(tenant, planDigest, readId) as "Load exact feature assembly receipts"
              .map(SelectFeatureAssemblyWork) -> FeatureAssemblyProgress
            }

            pipeline verify-assembly-receipt: ReceiptCommitted -> FeatureAssemblyContinuation {
              .map(ReadCommittedFeatureAssemblyReceipt) -> ReceiptRead
              .query(receipts.observe.receipts@1) -> ReceiptRows
                .capture(tenant, planDigest, readId) as "Load exact feature assembly receipts"
              .map(ContinueFeatureAssembly) -> FeatureAssemblyContinuation
            }

            pipeline main: ApplicationInput -> ApplicationResult {
              .map(RouteApplicationService) -> ApplicationChoice as "Select product workspace action"
              .match -> ApplicationCompletion {
                executeActionsFixture =>
                  .map(PrepareActionsFixtureService) -> ActionsDispatchRequest as "Seal server-owned Actions fixture identity"
                  .call(execute-approved-actions) as "Execute fixture Actions"
                  .match -> ApplicationCompletion {
                    fixtureDone(r) => r
                    assemblyDone(r) => r
                    receipt => .map(EmitFixtureReceiptFallback) -> FeatureAssemblyReport
                  }
                featureAssembly =>
                  .call(observe-assembly-retry) as "Observe trusted feature retry receipts"
                  .match -> ApplicationCompletion {
                    done(report) => report
                    ready =>
                      .map(PrepareFeatureAssemblyNode) -> ActionsDispatchRequest as "Prepare ready feature node"
                      .call(execute-approved-actions) as "Execute and admit selected Actions result"
                      .match -> ApplicationCompletion {
                        assemblyDone(report) => report
                        fixtureDone(report) => report
                        receipt =>
                          .map(EmitFeatureAssemblyReceipt) -> ReceiptCommitted
                            .after(persistence) as "Emit admitted feature receipt"
                          .call(verify-assembly-receipt) as "Read back admitted feature receipt"
                          .match -> ApplicationCompletion {
                            done(report) => report
                            again => terminal(.recurse() as "Continue feature assembly")
                          }
                      }
                  }
                mergeHandoff =>
                  .map(EvaluateMergeHandoffService) -> MergeHandoffReport as "Evaluate accepted merge handoff"
              }
              .map(CompleteApplicationService) -> ApplicationResult as "Complete workspace action"
            }
            """;

        Files.createDirectories(tempDir.resolve("types"));
        Files.writeString(tempDir.resolve("types/allset-types.tpl"), typesTpl);
        Path mainPath = tempDir.resolve("pipeline.tpl");
        Files.writeString(mainPath, mainTpl);

        TplCompilationResult compiled = TplCompilerFrontend.compile(mainPath);
        assertEquals(2, compiled.sourceManifest().entries().size());
        assertTrue(compiled.sourceSpans().stepSpan("main", "Emit admitted feature receipt").isPresent());

        // Loads cleanly through BOTH canonical v3 loaders!
        PipelineTemplateConfig template = new PipelineTemplateConfigLoader().load(mainPath);
        PipelineYamlConfig yamlCfg = new PipelineYamlConfigLoader().load(mainPath);

        assertEquals("All set", template.appName());
        assertEquals(3, yamlCfg.localPipelines().size());
        // Verify tail-recursion hoisting: CompleteApplicationService comes BEFORE Continue feature assembly!
        List<String> rootStepNames = template.steps().stream().map(s -> s.name()).toList();
        int completeIdx = rootStepNames.indexOf("Complete workspace action");
        int recurseIdx = rootStepNames.indexOf("Continue feature assembly");
        assertTrue(completeIdx >= 0 && recurseIdx > completeIdx,
            "Expected 'Continue feature assembly' hoisted after 'Complete workspace action', got: " + rootStepNames);

        // Verify accepts: on FeatureAssemblyReady and ApplicationInput (OB-3)
        var prepareReady = template.steps().stream()
            .filter(s -> "Prepare ready feature node".equals(s.name()))
            .findFirst().orElseThrow();
        assertEquals(List.of("FeatureAssemblyReady"), prepareReady.accepts());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> loweredRootSteps = (List<Map<String, Object>>) compiled.document().get("steps");
        @SuppressWarnings("unchecked")
        Map<String, Object> loweredPrepareReady = loweredRootSteps.stream()
            .filter(s -> "Prepare ready feature node".equals(s.get("name")))
            .findFirst().orElseThrow();
        assertEquals(Map.of("input", "org.productset.app.FeatureAssemblyReady", "output", "org.productset.actions.ActionsDispatchRequest"),
            loweredPrepareReady.get("java"));

        var recurseStep = template.steps().stream()
            .filter(s -> "Continue feature assembly".equals(s.name()))
            .findFirst().orElseThrow();
        assertEquals(java.util.Optional.of("$root"), recurseStep.pipelineReference());
        assertEquals(List.of("ApplicationInput"), recurseStep.accepts());

        // Verify inline .after(persistence) wired cleanly to aspect targetSteps!
        var persistenceAspect = yamlCfg.aspects().stream()
            .filter(a -> "persistence".equals(a.name()))
            .findFirst().orElseThrow();
        assertEquals("AFTER_STEP", persistenceAspect.position());
        assertEquals(List.of("Emit admitted feature receipt"), persistenceAspect.targetSteps());
    }

    @Test
    void classFreePolyglotPipelineWithTapSideEffectAndZeroJavaLeaks(@TempDir Path tempDir) throws Exception {
        String tpl = """
            module com.example.tier3.ingress
            app "Tier3MixedIngressFlow" via local on compute

            connector risk-http = http.client@1 {
              baseUri = "http://127.0.0.1:0/api"
              connection = "risk-api"
              bearerTokenSecret = "risk-api-token"
              operations = {
                "risk.assess": {
                  method: "GET",
                  path: "/risk/{accountId}",
                  queryParams: ["orderSeq", "amount", "expedited"],
                  successStatus: "200"
                }
              }
            }

            record PaymentOrder(orderSeq: int64, accountId: string, amount: decimal, expedited: bool)
            record RiskAssessment(orderSeq: int64, accountId: string, amount: decimal, expedited: bool, riskTier: string)
            record ScoredPayment(orderSeq: int64, accountId: string, amount: decimal, expedited: bool, riskTier: string, score: int32)
            record ExpressSettlement(orderSeq: int64, accountId: string, amount: decimal, channel: string, score: int32)
            record StandardSettlement(orderSeq: int64, accountId: string, amount: decimal, channel: string, score: int32)
            union RoutedSettlement = express(ExpressSettlement) | standard(StandardSettlement)
            record CheckpointDispatch(orderSeq: int64, accountId: string, amount: decimal, branch: string, channel: string, score: int32)

            pipeline main: PaymentOrder -> CheckpointDispatch {
              .query(risk-http.risk.assess@1) -> RiskAssessment as "Assess Risk"
              .map(scorePayment) -> ScoredPayment
              .tap(auditScoredPayment)
              .map(routeSettlement) -> RoutedSettlement
              .map(prepareCheckpointDispatch) -> CheckpointDispatch
            }
            """;

        Path tplFile = tempDir.resolve("pipeline.tpl");
        Files.writeString(tplFile, tpl);

        TplCompilationResult compiled = TplCompilerFrontend.compile(tplFile);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> steps = (List<Map<String, Object>>) compiled.document().get("steps");
        assertEquals(5, steps.size());
        // Zero java: leaks on class-free polyglot steps!
        for (Map<String, Object> step : steps) {
            assertFalse(step.containsKey("java"), "Class-free polyglot step must not leak java binding: " + step);
            assertFalse(step.containsKey("service"), "Class-free polyglot step must not emit service class: " + step);
        }
        assertEquals("SIDE_EFFECT", steps.get(2).get("cardinality"));
        assertEquals("Audit Scored Payment", steps.get(2).get("name"));
        assertEquals("ScoredPayment", steps.get(2).get("input"));
        assertEquals("ScoredPayment", steps.get(2).get("output"));

        PipelineTemplateConfig config = new PipelineTemplateConfigLoader().load(tplFile);
        assertEquals(PipelineTemplateDialect.V3, config.dialect());
        assertEquals(5, config.steps().size());
    }

    @Test
    void includeAssetResolvesUtf8AndMutatesManifestDigestWhileRejectingPathEscape(@TempDir Path tempDir) throws Exception {
        Path projectDir = tempDir.resolve("project");
        Path promptsDir = projectDir.resolve("prompts");
        Files.createDirectories(promptsDir);
        Path promptFile = promptsDir.resolve("analysis.md");
        Files.writeString(promptFile, "Extract supplier identity strictly from evidence.");

        Path secretOutside = tempDir.resolve("outside-secret.txt");
        Files.writeString(secretOutside, "TOP_SECRET");

        String validTpl = """
            module com.example.invoice
            app "Invoice Assistant" via rest on compute

            connector llm = hosted.llm@1

            record InvoiceReq(text: string)
            record InvoiceRes(supplier: string)

            pipeline main: InvoiceReq -> InvoiceRes {
              .query(llm.decide@1, config = { instructions: include("./prompts/analysis.md") }) -> InvoiceRes
            }
            """;
        Path tplPath = projectDir.resolve("pipeline.tpl");
        Files.writeString(tplPath, validTpl);

        TplCompilationResult first = TplCompilerFrontend.compile(tplPath);
        SourceManifest firstManifest = first.sourceManifest();
        assertTrue(firstManifest.entries().stream()
            .anyMatch(e -> e.kind() == SourceManifest.EntryKind.INCLUDE && e.relativePath().equals("prompts/analysis.md")));

        // OB-2: Mutating 1 byte in included prompt mutates manifest digest and resolved instruction string
        Files.writeString(promptFile, "Extract supplier identity strictly from evidence!");
        TplCompilationResult second = TplCompilerFrontend.compile(tplPath);
        assertNotEquals(firstManifest.combinedDigest(), second.sourceManifest().combinedDigest());

        PipelineYamlConfig yamlCfg = new PipelineYamlConfigLoader().load(tplPath);
        assertEquals("Extract supplier identity strictly from evidence!",
            yamlCfg.steps().get(0).commandConfig().get("instructions"));

        // OB-2: Path escape outside containment root MUST be rejected with SourceSpan
        String escapingTpl = validTpl.replace("./prompts/analysis.md", "../outside-secret.txt");
        Files.writeString(tplPath, escapingTpl);
        TplDiagnosticException ex = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compile(tplPath));
        assertTrue(ex.getMessage().contains("escapes containment root"), ex.getMessage());
    }

    @Test
    void rejectsNonExhaustiveMatchAndUnannotatedHeterogeneousConvergence() {
        String nonExhaustive = """
            module com.example.bad
            app "Bad" via local
            record A(id: string)
            record B(id: string)
            record Out(id: string)
            union Choice = a(A) | b(B)
            pipeline main: Choice -> Out {
              .match {
                a => .map(handleA) -> Out
              }
            }
            """;
        TplDiagnosticException ex1 = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("bad.tpl", nonExhaustive));
        assertTrue(ex1.getMessage().contains("Non-exhaustive .match"), ex1.getMessage());
        assertTrue(ex1.getMessage().contains("b"), ex1.getMessage());

        String heterogeneous = """
            module com.example.bad
            app "Bad" via local
            record A(id: string)
            record B(id: string)
            record OutA(id: string)
            record OutB(id: string)
            record Final(id: string)
            union Choice = a(A) | b(B)
            pipeline main: Choice -> Final {
              .match {
                a => .map(handleA) -> OutA
                b => .map(handleB) -> OutB
              }
              .map(finish) -> Final
            }
            """;
        TplDiagnosticException ex2 = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("hetero.tpl", heterogeneous));
        assertTrue(ex2.getMessage().contains("Heterogeneous .match"), ex2.getMessage());
    }

    @Test
    void rejectsCyclicImportsAndLocatorAmbiguityBetweenYamlAndTpl(@TempDir Path tempDir) throws Exception {
        // Cyclic import
        Path cycleDir = tempDir.resolve("cycle");
        Files.createDirectories(cycleDir);
        Files.writeString(cycleDir.resolve("a.tpl"), "import ./b.tpl\n");
        Files.writeString(cycleDir.resolve("b.tpl"), "import ./a.tpl\n");
        TplDiagnosticException cycleEx = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compile(cycleDir.resolve("a.tpl")));
        assertTrue(cycleEx.getMessage().contains("Cyclic TPL import"), cycleEx.getMessage());

        // Locator discovery: finds pipeline.tpl, ignores helper *.tpl, rejects pipeline.tpl + pipeline.yaml
        Path modDir = tempDir.resolve("mod");
        Files.createDirectories(modDir.resolve("config"));
        Files.writeString(modDir.resolve("config/pipeline.tpl"), "module com.example\n");
        Files.writeString(modDir.resolve("config/types.tpl"), "record Foo(id: string)\n");

        PipelineYamlConfigLocator locator = new PipelineYamlConfigLocator();
        assertEquals(modDir.resolve("config/pipeline.tpl"), locator.locate(modDir).orElseThrow());

        Files.writeString(modDir.resolve("config/pipeline.yaml"), "version: 3\n");
        IllegalStateException ambig = assertThrows(IllegalStateException.class, () -> locator.locate(modDir));
        assertTrue(ambig.getMessage().contains("Multiple pipeline config files found"), ambig.getMessage());
    }

    @Test
    void csvPaymentsStreamingKafkaAwaitAndObjectBoundariesLowerCleanly(@TempDir Path tempDir) throws Exception {
        String tpl = """
            module org.pipelineframework.csv
            app "csv-payments" via grpc

            import java org.pipelineframework.csv.service.*
            import java org.pipelineframework.csv.common.mapper.CsvPaymentFileObjectMapper
            import java org.pipelineframework.csv.common.mapper.CsvPaymentOutputPublishMapper
            import java org.pipelineframework.csv.common.mapper.CsvPaymentsInputFileGrpcMapper
            import java org.pipelineframework.csv.common.mapper.PaymentOutputGrpcMapper
            import java org.pipelineframework.csv.common.mapper.PaymentRecordRepresentationMapper
            import java org.pipelineframework.csv.common.mapper.PaymentOutputPersistenceMapper

            source csv-payment-files = object.filesystem {
              root = "../input-csv-file-processing-svc/csv"
              prefix = ""
              include = ["*.csv"]
              poll = { enabled: true, interval: 10s, batchSize: 50 }
              identity = { fields: [provider, container, key, etag] }
              payload = { mode: reference }
            }

            publish csv-payment-output-files = object.filesystem {
              root = "../input-csv-file-processing-svc/csv"
              keyTemplate = "{groupKey}.out"
              contentType = "text/csv"
              grouping = { maxOpenGroups: 1 }
            }

            aspect persistence = org.pipelineframework.plugin.persistence.PersistenceService {
              enabledTargets = [GRPC_SERVICE, CLIENT_STEP, GRPC_SERVICE_SIDE_EFFECT_ONLY]
            }

            record CsvPaymentsInputFile(filepath: path, csvFolderPath: path)
            record PaymentRecord(id: uuid, csvId: string, recipient: string, amount: decimal, currency: currency, csvPaymentsInputFilePath: path)
              @mapping(persistence, org.pipelineframework.csv.common.domain.PaymentRecord, via = PaymentRecordRepresentationMapper)
              @mapping(opencsv, org.pipelineframework.csv.common.domain.PaymentRecord, via = PaymentRecordRepresentationMapper)
            record ApprovedPaymentStatus(reference: string, paymentRecord: PaymentRecord)
            record UnapprovedPaymentStatus(reference: string, paymentRecord: PaymentRecord)
            record ApprovedPaymentOutput(csvId: string, fee: decimal)
            record UnapprovedPaymentOutput(csvId: string, fee: decimal)
            record PaymentOutput(csvId: string, fee: decimal)
              @mapping(persistence, org.pipelineframework.csv.common.domain.PaymentOutput, via = PaymentOutputPersistenceMapper)

            union PaymentStatus = approved(ApprovedPaymentStatus) | unapproved(UnapprovedPaymentStatus)
            union PaymentOutputBranch = approved(ApprovedPaymentOutput) | unapproved(UnapprovedPaymentOutput)

            pipeline main: CsvPaymentsInputFile -> PaymentOutput {
              from csv-payment-files via CsvPaymentFileObjectMapper

              .flatMap(ProcessCsvPaymentsInputService) -> PaymentStatus
                .inboundMapper(CsvPaymentsInputFileGrpcMapper)
                .after(persistence)
                .await(
                  immediate = PaymentRecord,
                  timeout = 5m,
                  idempotency = [csvPaymentsInputFilePath, csvId, recipient, amount, currency],
                  correlation = signedResumeToken,
                  transport = kafka(
                    request = { topic: "csv-payments.payment.requests", key: correlationId },
                    response = { topic: "csv-payments.payment.results" },
                    group = "csv-payments-orchestrator"
                  )
                ) as "Process Csv Payments Input"
              .match -> PaymentOutputBranch {
                approved   => .map(ProcessApprovedPaymentStatusService) -> ApprovedPaymentOutput as "Process Approved Payment Status"
                unapproved => .map(ProcessUnapprovedPaymentStatusService) -> UnapprovedPaymentOutput as "Process Unapproved Payment Status"
              }
              .map(ProcessFinalizePaymentOutputService) -> PaymentOutput
                .outboundMapper(PaymentOutputGrpcMapper)
                .after(persistence)
                .terminal as "Finalize Payment Output"

              to csv-payment-output-files via CsvPaymentOutputPublishMapper
            }
            """;

        Path tplPath = tempDir.resolve("pipeline.tpl");
        Files.writeString(tplPath, tpl);

        PipelineTemplateConfig template = new PipelineTemplateConfigLoader().load(tplPath);
        PipelineYamlConfig yamlCfg = new PipelineYamlConfigLoader().load(tplPath);

        assertEquals("csv-payments", template.appName());
        assertEquals("GRPC", template.transport());
        assertEquals(4, template.steps().size());
        assertEquals("ONE_TO_MANY", template.steps().get(0).cardinality());
        assertEquals(java.util.Optional.of("PaymentRecord"), template.steps().get(0).deferredOperationOutputTypeName());
        assertTrue(template.steps().get(3).terminal());
        assertEquals("csv-payment-files", yamlCfg.input().object().source());
        assertEquals("csv-payment-output-files", yamlCfg.output().object().target());
        assertEquals(
            List.of("Process Csv Payments Input", "Finalize Payment Output"),
            yamlCfg.aspects().get(0).targetSteps());
    }

    @Test
    void loadsTplTransparentlyFromRawInputStreamForRuntimeClasspathLoaders() {
        String tpl = """
            // Leading comment before TPL header
            module com.example.stream
            app "StreamApp" via local on compute

            connector fx-api = http.client@1
            record Req(id: string)
            record Res(id: string)

            pipeline main: Req -> Res {
              .query(fx-api.fx.quote@1) -> Res
            }
            """;
        var stream = new java.io.ByteArrayInputStream(tpl.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        PipelineYamlConfig loaded = new PipelineYamlConfigLoader().load(stream);
        assertEquals("com.example.stream", loaded.basePackage());
        assertEquals(1, loaded.steps().size());
        assertTrue(loaded.connectors().containsKey("fx-api"));
    }
}
