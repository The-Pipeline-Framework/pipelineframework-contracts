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
import org.pipelineframework.config.template.PipelineTemplateTypeDefinition;
import org.pipelineframework.config.template.PipelineTemplateTypeReference;
import org.pipelineframework.tpl.TplCompilerFrontend.TplCompilationResult;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Requirements-first tests for The Pipeline Language ({@code .tpl}) frontend (ADR-0096).
 */
class TplCompilerFrontendTest {

    @Test
    void recognizesRuntimeFirstTplFromReaderAndInputStream() {
        String program = """
            module com.example
            app "Standalone" via rest on function
            record Input
              value: string
            record Output
              value: string
            pipeline of Output: main
              process Input
            """;
        var loader = new PipelineYamlConfigLoader();
        for (String source : List.of(program, "runtime (layout = monolith)\n" + program,
            "runtime(layout = monolith)\n" + program,
            "runtime (layout = monolith) // note: x\n" + program,
            "runtime(layout = monolith)// note: x\n" + program)) {
            assertEquals("com.example", loader.load(new java.io.StringReader(source)).basePackage());
            assertEquals("com.example", loader.load(new java.io.ByteArrayInputStream(
                source.getBytes(java.nio.charset.StandardCharsets.UTF_8))).basePackage());
        }
        var documents = new org.pipelineframework.config.pipeline.PipelineYamlDocumentLoader();
        assertEquals(Map.of("runtime", Map.of("layout", "monolith")),
            documents.load(new java.io.StringReader("runtime: {layout: monolith}\n")));
        assertEquals(Map.of("runtime(a)", "b"),
            documents.load(new java.io.StringReader("runtime(a): b\n")));
        assertEquals(Map.of("runtime(a)//key", "b"),
            documents.load(new java.io.StringReader("runtime(a)//key: b\n")));
    }

    @Test
    void rejectsUnsupportedV3MapShapesBeforeGeneration(@TempDir Path tempDir) throws Exception {
        Path config = tempDir.resolve("pipeline.yaml");
        for (String field : List.of(
            "[attributes, 'map<string, Value>']",
            "[attributes, 'map<string, payload_ref>']",
            "{name: attributes, type: 'map<string, string>', presence: optional}",
            "{name: attributes, type: 'map<string, string>', nullability: nullable}",
            "{name: attributes, repeated: 'map<string, string>'}")) {
            Files.writeString(config, """
                version: 3
                appName: Map shapes
                basePackage: com.example
                transport: LOCAL
                types:
                  Input:
                    fields:
                      - %s
                  Value:
                    fields: [[value, string]]
                steps:
                  - {name: Read input, input: Input, output: Value, cardinality: ONE_TO_ONE}
                """.formatted(field));
            var failure = assertThrows(IllegalStateException.class, () -> new PipelineTemplateConfigLoader().load(config));
            assertTrue(failure.getMessage().contains("unsupported v3 type expression")
                || failure.getMessage().contains("must be required, non-null, and singular"), failure::getMessage);
        }
    }

    @Test
    void parsesRootLayoutAndNormalizesStringMapFields(@TempDir Path tempDir) throws Exception {
        Path tpl = Files.writeString(tempDir.resolve("pipeline.tpl"), """
            module com.acme
            app "Typed Function" via rest on function
            runtime (layout = monolith)
            record Input
              attributes: map<string, string>
              note?: string
            record Output
              summary: string
            pipeline of Output: main
              process Input
            """);

        assertEquals("monolith", TplCompilerFrontend.compile(tpl).rootAst().runtime().orElseThrow().layout());
        var typeModel = new PipelineTemplateConfigLoader().load(tpl).typeModel();
        var input = assertInstanceOf(PipelineTemplateTypeDefinition.RecordType.class,
            typeModel.definition("Input").orElseThrow());
        var map = assertInstanceOf(PipelineTemplateTypeReference.MapType.class, input.fields().getFirst().type());
        assertEquals("string", map.keyType().name());
        assertEquals("string", map.valueType().name());
    }

    @Test
    void rejectsSegmentedAndDuplicateInlineLayoutDeclarations() {
        assertThrows(TplDiagnosticException.class, () -> TplParser.parse("pipeline.tpl",
            "runtime (layout = pipeline-runtime)\n"));
        assertThrows(TplDiagnosticException.class, () -> TplParser.parse("pipeline.tpl",
            "runtime (layout = monolith)\nruntime (layout = modular)\n"));
    }

    @Test
    void derivesCanonicalStepNamesAndConventionalServiceClasses() {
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

        // Verb + Noun convention: Process<Verb><Type>Service
        assertEquals("ProcessValidateOrderService",
            TplNaming.conventionalServiceClassName("validate", "Order"));
        assertEquals("ProcessFinalizeRestaurantDecisionService",
            TplNaming.conventionalServiceClassName("finalize", "RestaurantDecision"));
        assertEquals("ProcessApprovedPaymentStatusService",
            TplNaming.conventionalServiceClassName("process", "ApprovedPaymentStatus"));
        assertEquals("Validate Order",
            TplNaming.deriveVerbTypeStepName("validate", "Order"));
        assertEquals("Approved Payment Status",
            TplNaming.deriveVerbTypeStepName("process", "ApprovedPaymentStatus"));
        assertEquals("Finalize Restaurant Decision",
            TplNaming.deriveVerbTypeStepName("finalize", "RestaurantDecision"));
    }

    @Test
    void preservesUppercaseTransitionsAfterDigitsInServiceNames() {
        assertEquals("ProcessParseByodS3InvocationService",
            TplNaming.conventionalServiceClassName("parse", "ByodS3Invocation"));
        assertEquals("HTTP2Response", TplNaming.toPascalCase("HTTP2Response"));
        assertEquals("S3bucket", TplNaming.toPascalCase("S3bucket"));
        assertEquals("ParseS3Bucket", TplNaming.toPascalCase("parse_s3_bucket"));
        assertEquals("A2bcRecord", TplNaming.syntheticJoinRecordName("A2Bc"));
        assertEquals("A2BcRecord", TplNaming.syntheticJoinRecordName("A2 Bc"));
    }

    @Test
    void resolvesAnExplicitBindingUsingTheHistoricalDigitBoundarySpelling() {
        String source = """
            module com.example
            app "Bindings" via local on compute
            bind ProcessParseByodS3invocationService = java com.legacy.Parser
            bind ProcessParseService = java com.legacy.GenericParser
            record ByodS3Invocation
              value: string
            record Output
              value: string
            pipeline of Output: main
              parse ByodS3Invocation
            """;
        var program = TplCompilerFrontend.compileString("pipeline.tpl", source);
        var steps = (List<?>) program.document().get("steps");
        assertEquals("com.legacy.Parser", ((Map<?, ?>) steps.getFirst()).get("service"));
        var withCorrectedBinding = source.replace("record ByodS3Invocation",
            "bind ProcessParseByodS3InvocationService = java com.example.CorrectedParser\nrecord ByodS3Invocation");
        var corrected = TplCompilerFrontend.compileString("pipeline.tpl", withCorrectedBinding);
        var correctedSteps = (List<?>) corrected.document().get("steps");
        assertEquals("com.example.CorrectedParser", ((Map<?, ?>) correctedSteps.getFirst()).get("service"));
    }

    @Test
    void simpleAustereSequenceWithConventionalServicesAndPluginsCompilesCleanly(@TempDir Path tempDir) throws Exception {
        String tpl = """
            module com.acme.orders
            app "Price Order" via rest on compute

            plugin persist = org.pipelineframework.plugin.persistence.PersistenceService
            plugin cache   = org.pipelineframework.plugin.cache.CacheService

            java com.acme.orders.domain
              record RawOrder
                id:     uuid
                amount: decimal
              record ValidatedOrder
                id:     uuid
                amount: decimal
              record PricedOrder
                id:    uuid
                total: decimal
              record OrderReceipt
                id:     uuid
                status: string

            pipeline of OrderReceipt: priceOrder and persist
              validate RawOrder and persist
              price ValidatedOrder and cache and persist
              publish PricedOrder
            """;

        Path tplFile = tempDir.resolve("pipeline.tpl");
        Files.writeString(tplFile, tpl);

        TplCompilationResult compiled = TplCompilerFrontend.compile(tplFile);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> loweredSteps = (List<Map<String, Object>>) compiled.document().get("steps");
        PipelineTemplateConfig template = new PipelineTemplateConfigLoader().load(tplFile);
        PipelineYamlConfig yamlCfg = new PipelineYamlConfigLoader().load(tplFile);

        assertEquals(PipelineTemplateDialect.V3, template.dialect());
        assertEquals("Price Order", template.appName());
        assertEquals("RawOrder", template.inputContract());
        assertEquals("OrderReceipt", template.outputContract());
        assertEquals(3, template.steps().size());

        assertEquals("Validate Raw Order", template.steps().get(0).name());
        assertEquals("com.acme.orders.ProcessValidateRawOrderService", loweredSteps.get(0).get("service"));
        assertEquals("RawOrder", template.steps().get(0).inputTypeName());
        assertEquals("ValidatedOrder", template.steps().get(0).outputTypeName());

        assertEquals("Price Validated Order", template.steps().get(1).name());
        assertEquals("com.acme.orders.ProcessPriceValidatedOrderService", loweredSteps.get(1).get("service"));
        assertEquals("ValidatedOrder", template.steps().get(1).inputTypeName());
        assertEquals("PricedOrder", template.steps().get(1).outputTypeName());

        assertEquals("Publish Priced Order", template.steps().get(2).name());
        assertEquals("com.acme.orders.ProcessPublishPricedOrderService", loweredSteps.get(2).get("service"));
        assertEquals("PricedOrder", template.steps().get(2).inputTypeName());
        assertEquals("OrderReceipt", template.steps().get(2).outputTypeName());

        // Ingress persist (BEFORE_STEP on step 1) + step persist (AFTER_STEP) + step cache (AFTER_STEP)
        var persistAfter = yamlCfg.aspects().stream().filter(a -> "persist".equals(a.name())).findFirst().orElseThrow();
        assertEquals("AFTER_STEP", persistAfter.position());
        assertEquals(List.of("Validate Raw Order", "Price Validated Order"), persistAfter.targetSteps());

        var persistIngress = yamlCfg.aspects().stream().filter(a -> "persist-ingress".equals(a.name())).findFirst().orElseThrow();
        assertEquals("BEFORE_STEP", persistIngress.position());
        assertEquals(List.of("Validate Raw Order"), persistIngress.targetSteps());

        var cacheAfter = yamlCfg.aspects().stream().filter(a -> "cache".equals(a.name())).findFirst().orElseThrow();
        assertEquals("AFTER_STEP", cacheAfter.position());
        assertEquals(List.of("Price Validated Order"), cacheAfter.targetSteps());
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

            bind ProcessValidateOrderRequestService = java org.pipelineframework.restaurantapproval.validate_order_request.service.ProcessValidateOrderRequestService
            bind ProcessCreatePendingApprovalService = java org.pipelineframework.restaurantapproval.create_pending_approval.service.ProcessCreatePendingApprovalService
            bind ProcessFinalizeRestaurantDecisionService = java org.pipelineframework.restaurantapproval.finalize_restaurant_decision.service.ProcessFinalizeRestaurantDecisionService

            java org.pipelineframework.restaurantapproval.common.domain
              record PlaceRestaurantOrderRequest
                requestId:    uuid
                customerName: string
                totalAmount:  decimal
              record ValidatedRestaurantOrderRequest
                requestId:   uuid
                validatedAt: timestamp
              record PendingRestaurantApproval
                orderId:   uuid
                createdAt: timestamp
              record RestaurantOrderAccepted
                orderId: uuid
                note:    string
              record RestaurantOrderDeclined
                orderId:       uuid
                declineReason: string
              record TerminalOrderState
                orderId: uuid
                outcome: string
              union RestaurantDecision
                accepted: RestaurantOrderAccepted
                declined: RestaurantOrderDeclined

            pipeline of TerminalOrderState: restaurantApproval
              validate PlaceRestaurantOrderRequest using ProcessValidateOrderRequestService
              createPendingApproval ValidatedRestaurantOrderRequest using ProcessCreatePendingApprovalService
                await PendingRestaurantApproval (
                  timeout     = 30m,
                  idempotency = [orderId],
                  correlation = interactionId,
                  transport   = interactionApi
                )
              finalize RestaurantDecision
                terminal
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
    void allSetNestedBranchingPluginAndTailRecursionLowersToExactV3Topology(@TempDir Path tempDir) throws Exception {
        String typesTpl = """
            java org.productset.app
              record ApplicationInput
                kind:     string
                rawLines: string
              record ActionsFixtureInput
                fixtureKey: string
              record FeatureAssemblyStart
                planDigest:    string
                observationId: string
              record FeatureAssemblyReady
                state: string
              record FeatureAssemblyReport
                planDigest: string
                passed:     list<string>[0..200]
                issue:      string
              record FeatureAssemblyReceiptWrite
                tenant:     string
                planDigest: string
                nodeId:     string
              record ActionsEvidenceReport
                verdict: string
              record MergeHandoffInput
                scenario: string
              record MergeHandoffReport
                signal: string
              record ApplicationResult
                completion: ApplicationCompletion

              union ApplicationChoice
                executeActionsFixture: ActionsFixtureInput
                featureAssembly:       FeatureAssemblyStart
                mergeHandoff:          MergeHandoffInput

              union FeatureAssemblyProgress
                ready: FeatureAssemblyReady
                done:  FeatureAssemblyReport

              union FeatureAssemblyReceiptDecision
                receipt:      FeatureAssemblyReceiptWrite
                assemblyDone: FeatureAssemblyReport
                fixtureDone:  ActionsEvidenceReport

              union FeatureAssemblyContinuation
                again: ApplicationInput
                done:  FeatureAssemblyReport

              union ApplicationCompletion
                actionsEvidenceChecked: ActionsEvidenceReport
                featureAssemblyChecked: FeatureAssemblyReport
                mergeHandoffEvaluated:  MergeHandoffReport

            java org.productset.app.domain
              record ReceiptCommitted
                tenant:     string
                planDigest: string
                nodeId:     string
                mapping persistence to org.productset.app.ReceiptEntity via org.productset.app.ReceiptEntityMapper

            java org.productset.actions
              record ActionsDispatchRequest
                workspaceId:      string
                requiredSuiteIds: list<string>[1..8]
              record ActionsAcknowledgement
                runId:      int64
                runAttempt: int32
              record WorkflowRunObservation
                publicInteractionId: string
                runId:               int64
              record ActionsRunReport
                workspaceId: string
                runId:       int64
              record ResultEvidenceObservation
                run:          ActionsRunReport
                availability: string
              record ReceiptRead
                tenant:     string
                planDigest: string
                readId:     string
              record ReceiptRow from ReceiptRows.ReceiptRow
                nodeId:  string
                receipt: string
              record ReceiptRows
                request: ReceiptRead
                rows:    list<ReceiptRow>[0..200]
            """;

        String mainTpl = """
            module org.productset.app
            app "All set" via rest on function

            import ./types/allset-types.tpl

            connector actions  = github.actions@1
            connector receipts = pvs.receipts@1

            plugin persist = org.pipelineframework.plugin.persistence.PersistenceService

            pipeline of FeatureAssemblyReceiptDecision: execute-approved-actions
              command ActionsDispatchRequest using actions.dispatch.verified@1 (id = ActionsCommandId, duplicates = returnRecorded)
                await ActionsAcknowledgement (
                  timeout     = 30m,
                  correlation = signedResumeToken,
                  callback    = completed (endpoint = ActionsCallbackEndpointResolver, auth = ActionsCallbackAuthenticator),
                  completion  = WorkflowRunObservation via ActionsCompletionProjector
                )
                as "Dispatch approved Actions workflow with native Await"
              query ActionsRunReport using actions.observe.result@1 (capture = [workspaceId, runId])
                as "Observe result artifact"
              validate ResultEvidenceObservation using ValidateActionsEvidenceService
                as "Validate required result evidence"
              project ActionsEvidenceReport using ProjectFeatureAssemblyReceipt
                as "Project admitted feature evidence"

            pipeline of FeatureAssemblyProgress: observe-assembly-retry
              scope FeatureAssemblyStart using ScopeFeatureAssemblyRetry
              query ReceiptRead using receipts.observe.receipts@1 (capture = [tenant, planDigest, readId])
                as "Load exact feature assembly receipts"
              select ReceiptRows using SelectFeatureAssemblyWork

            pipeline of FeatureAssemblyContinuation: verify-assembly-receipt
              read ReceiptCommitted using ReadCommittedFeatureAssemblyReceipt
              query ReceiptRead using receipts.observe.receipts@1 (capture = [tenant, planDigest, readId])
                as "Load exact feature assembly receipts"
              continue ReceiptRows using ContinueFeatureAssembly

            pipeline of ApplicationResult: main
              route ApplicationInput using RouteApplicationService
                as "Select product workspace action"
              match ApplicationChoice to ApplicationCompletion
                executeActionsFixture:
                  prepare ActionsFixtureInput using PrepareActionsFixtureService
                    as "Seal server-owned Actions fixture identity"
                  pipeline ActionsDispatchRequest using execute-approved-actions
                    as "Execute fixture Actions"
                  match FeatureAssemblyReceiptDecision to ApplicationCompletion
                    fixtureDone:  bypass
                    assemblyDone: bypass
                    receipt of FeatureAssemblyReport:
                      emit FeatureAssemblyReceiptWrite using EmitFixtureReceiptFallback
                featureAssembly:
                  pipeline FeatureAssemblyStart using observe-assembly-retry
                    as "Observe trusted feature retry receipts"
                  match FeatureAssemblyProgress to ApplicationCompletion
                    done: bypass
                    ready:
                      prepare FeatureAssemblyReady using PrepareFeatureAssemblyNode
                        as "Prepare ready feature node"
                      pipeline ActionsDispatchRequest using execute-approved-actions
                        as "Execute and admit selected Actions result"
                      match FeatureAssemblyReceiptDecision to ApplicationCompletion
                        assemblyDone: bypass
                        fixtureDone:  bypass
                        receipt:
                          emit FeatureAssemblyReceiptWrite using EmitFeatureAssemblyReceipt and persist
                            as "Emit admitted feature receipt"
                          pipeline ReceiptCommitted using verify-assembly-receipt
                            as "Read back admitted feature receipt"
                          match FeatureAssemblyContinuation to ApplicationCompletion
                            done: bypass
                            again:
                              pipeline ApplicationInput using self
                                as "Continue feature assembly"
                                terminal
                mergeHandoff of MergeHandoffReport:
                  evaluate MergeHandoffInput using EvaluateMergeHandoffService
                    as "Evaluate accepted merge handoff"
              complete ApplicationCompletion using CompleteApplicationService
                as "Complete workspace action"
            """;

        Files.createDirectories(tempDir.resolve("types"));
        Files.writeString(tempDir.resolve("types/allset-types.tpl"), typesTpl);
        Path mainPath = tempDir.resolve("pipeline.tpl");
        Files.writeString(mainPath, mainTpl);

        TplCompilationResult compiled = TplCompilerFrontend.compile(mainPath);
        assertEquals(2, compiled.sourceManifest().entries().size());
        assertTrue(compiled.sourceSpans().stepSpan("main", "Emit admitted feature receipt").isPresent());

        PipelineTemplateConfig template = new PipelineTemplateConfigLoader().load(mainPath);
        PipelineYamlConfig yamlCfg = new PipelineYamlConfigLoader().load(mainPath);

        assertEquals("All set", template.appName());
        assertEquals(3, yamlCfg.localPipelines().size());
        List<String> rootStepNames = template.steps().stream().map(s -> s.name()).toList();
        int completeIdx = rootStepNames.indexOf("Complete workspace action");
        int recurseIdx = rootStepNames.indexOf("Continue feature assembly");
        assertTrue(completeIdx >= 0 && recurseIdx > completeIdx,
            "Expected 'Continue feature assembly' hoisted after 'Complete workspace action', got: " + rootStepNames);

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

        var persistenceAspect = yamlCfg.aspects().stream()
            .filter(a -> "persist".equals(a.name()))
            .findFirst().orElseThrow();
        assertEquals("AFTER_STEP", persistenceAspect.position());
        assertEquals(List.of("Emit admitted feature receipt"), persistenceAspect.targetSteps());
    }

    @Test
    void classFreePolyglotPipelineWithSideEffectAndZeroJavaLeaks(@TempDir Path tempDir) throws Exception {
        String tpl = """
            module com.example.tier3.ingress
            app "Tier3MixedIngressFlow" via local on compute

            connector risk-http = http.client@1 (
              baseUri           = "http://127.0.0.1:0/api",
              connection        = "risk-api",
              bearerTokenSecret = "risk-api-token",
              operations        = (
                "risk.assess" = (
                  method        = "GET",
                  path          = "/risk/{accountId}",
                  queryParams   = ["orderSeq", "amount", "expedited"],
                  successStatus = "200"
                )
              )
            )

            record PaymentOrder
              orderSeq:  int64
              accountId: string
              amount:    decimal
              expedited: bool
            record RiskAssessment
              orderSeq:  int64
              accountId: string
              amount:    decimal
              expedited: bool
              riskTier:  string
            record ScoredPayment
              orderSeq:  int64
              accountId: string
              amount:    decimal
              expedited: bool
              riskTier:  string
              score:     int32
            record ExpressSettlement
              orderSeq:  int64
              accountId: string
              amount:    decimal
              channel:   string
              score:     int32
            record StandardSettlement
              orderSeq:  int64
              accountId: string
              amount:    decimal
              channel:   string
              score:     int32
            union RoutedSettlement
              express:  ExpressSettlement
              standard: StandardSettlement
            record CheckpointDispatch
              orderSeq:  int64
              accountId: string
              amount:    decimal
              branch:    string
              channel:   string
              score:     int32

            pipeline of CheckpointDispatch: main
              query PaymentOrder using risk-http.risk.assess@1
                as "Assess Risk"
              score RiskAssessment using scorePayment
              audit ScoredPayment using auditScoredPayment (sideEffect = true)
              route ScoredPayment using routeSettlement
              prepare RoutedSettlement using prepareCheckpointDispatch
            """;

        Path tplFile = tempDir.resolve("pipeline.tpl");
        Files.writeString(tplFile, tpl);

        TplCompilationResult compiled = TplCompilerFrontend.compile(tplFile);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> steps = (List<Map<String, Object>>) compiled.document().get("steps");
        assertEquals(5, steps.size());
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

            record InvoiceReq
              text: string
            record InvoiceRes
              supplier: string

            pipeline of InvoiceRes: main
              query InvoiceReq using llm.decide@1 (config = (instructions = include("./prompts/analysis.md")))
            """;
        Path tplPath = projectDir.resolve("pipeline.tpl");
        Files.writeString(tplPath, validTpl);

        TplCompilationResult first = TplCompilerFrontend.compile(tplPath);
        SourceManifest firstManifest = first.sourceManifest();
        assertTrue(firstManifest.entries().stream()
            .anyMatch(e -> e.kind() == SourceManifest.EntryKind.INCLUDE && e.relativePath().equals("prompts/analysis.md")));

        Files.writeString(promptFile, "Extract supplier identity strictly from evidence!");
        TplCompilationResult second = TplCompilerFrontend.compile(tplPath);
        assertNotEquals(firstManifest.combinedDigest(), second.sourceManifest().combinedDigest());

        PipelineYamlConfig yamlCfg = new PipelineYamlConfigLoader().load(tplPath);
        assertEquals("Extract supplier identity strictly from evidence!",
            yamlCfg.steps().get(0).commandConfig().get("instructions"));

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
            record A
              id: string
            record B
              id: string
            record Out
              id: string
            union Choice
              a: A
              b: B
            pipeline of Out: main
              match Choice
                a: handle A
            """;
        TplDiagnosticException ex1 = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("bad.tpl", nonExhaustive));
        assertTrue(ex1.getMessage().contains("Non-exhaustive match"), ex1.getMessage());
        assertTrue(ex1.getMessage().contains("b"), ex1.getMessage());

        String heterogeneous = """
            module com.example.bad
            app "Bad" via local
            record A
              id: string
            record B
              id: string
            record OutA
              id: string
            record OutB
              id: string
            record Final
              id: string
            union Choice
              a: A
              b: B
            pipeline of Final: main
              match Choice
                a of OutA: handleA A
                b of OutB: handleB B
              finish Final
            """;
        TplDiagnosticException ex2 = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("hetero.tpl", heterogeneous));
        assertTrue(ex2.getMessage().contains("Heterogeneous match"), ex2.getMessage());
    }

    @Test
    void rejectsCyclicImportsAndLocatorAmbiguityBetweenYamlAndTpl(@TempDir Path tempDir) throws Exception {
        Path cycleDir = tempDir.resolve("cycle");
        Files.createDirectories(cycleDir);
        Files.writeString(cycleDir.resolve("a.tpl"), "import ./b.tpl\n");
        Files.writeString(cycleDir.resolve("b.tpl"), "import ./a.tpl\n");
        TplDiagnosticException cycleEx = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compile(cycleDir.resolve("a.tpl")));
        assertTrue(cycleEx.getMessage().contains("Cyclic TPL import"), cycleEx.getMessage());

        Path modDir = tempDir.resolve("mod");
        Files.createDirectories(modDir.resolve("config"));
        Files.writeString(modDir.resolve("config/pipeline.tpl"), "module com.example\n");
        Files.writeString(modDir.resolve("config/types.tpl"), "record Foo\n  id: string\n");

        PipelineYamlConfigLocator locator = new PipelineYamlConfigLocator();
        assertEquals(modDir.resolve("config/pipeline.tpl"), locator.locate(modDir).orElseThrow());

        Files.writeString(modDir.resolve("config/pipeline.yaml"), "version: 3\n");
        IllegalStateException ambig = assertThrows(IllegalStateException.class, () -> locator.locate(modDir));
        assertTrue(ambig.getMessage().contains("Multiple pipeline config files found"), ambig.getMessage());
    }

    @Test
    void csvPaymentsStreamingStarCardinalityKafkaAwaitAndObjectBoundariesLowerCleanly(@TempDir Path tempDir) throws Exception {
        String tpl = """
            module org.pipelineframework.csv
            app "csv-payments" via grpc

            java org.pipelineframework.csv.service
              bind ProcessCsvPaymentsInputService
              bind ProcessApprovedPaymentStatusService
              bind ProcessUnapprovedPaymentStatusService
              bind ProcessFinalizePaymentOutputService

            java org.pipelineframework.csv.common.mapper
              bind CsvPaymentFileObjectMapper
              bind CsvPaymentOutputPublishMapper
              bind CsvPaymentsInputFileGrpcMapper
              bind PaymentOutputGrpcMapper
              bind PaymentRecordRepresentationMapper
              bind PaymentOutputPersistenceMapper

            source csv-payment-files = object.filesystem (
              root     = "../input-csv-file-processing-svc/csv",
              prefix   = "",
              include  = ["*.csv"],
              poll     = (enabled = true, interval = 10s, batchSize = 50),
              identity = (fields = [provider, container, key, etag]),
              payload  = (mode = reference)
            )

            publish csv-payment-output-files = object.filesystem (
              root        = "../input-csv-file-processing-svc/csv",
              keyTemplate = "{groupKey}.out",
              contentType = "text/csv",
              grouping    = (maxOpenGroups = 1)
            )

            plugin persist = org.pipelineframework.plugin.persistence.PersistenceService (
              enabledTargets = [GRPC_SERVICE, CLIENT_STEP, GRPC_SERVICE_SIDE_EFFECT_ONLY]
            )

            record CsvPaymentsInputFile
              filepath:      path
              csvFolderPath: path
            record PaymentRecord
              id:                       uuid
              csvId:                    string
              recipient:                string
              amount:                   decimal
              currency:                 currency
              csvPaymentsInputFilePath: path
              mapping persistence to org.pipelineframework.csv.common.domain.PaymentRecord via PaymentRecordRepresentationMapper
              mapping opencsv     to org.pipelineframework.csv.common.domain.PaymentRecord via PaymentRecordRepresentationMapper
            record ApprovedPaymentStatus
              reference:     string
              paymentRecord: PaymentRecord
            record UnapprovedPaymentStatus
              reference:     string
              paymentRecord: PaymentRecord
            record ApprovedPaymentOutput
              csvId: string
              fee:   decimal
            record UnapprovedPaymentOutput
              csvId: string
              fee:   decimal
            record PaymentOutput
              csvId: string
              fee:   decimal
              mapping persistence to org.pipelineframework.csv.common.domain.PaymentOutput via PaymentOutputPersistenceMapper

            union PaymentStatus
              approved:   ApprovedPaymentStatus
              unapproved: UnapprovedPaymentStatus
            union PaymentOutputBranch
              approved:   ApprovedPaymentOutput
              unapproved: UnapprovedPaymentOutput

            pipeline of PaymentOutput*: main
              from csv-payment-files via CsvPaymentFileObjectMapper
              process CsvPaymentsInputFile using ProcessCsvPaymentsInputService via CsvPaymentsInputFileGrpcMapper and persist
                as "Process Csv Payments Input"
                await PaymentRecord (
                  timeout     = 5m,
                  idempotency = [csvPaymentsInputFilePath, csvId, recipient, amount, currency],
                  correlation = signedResumeToken,
                  transport   = kafka (
                    request  = (topic = "csv-payments.payment.requests", key = correlationId),
                    response = (topic = "csv-payments.payment.results"),
                    group    = "csv-payments-orchestrator"
                  )
                )
              match PaymentStatus* to PaymentOutputBranch*
                approved of ApprovedPaymentOutput:
                  process ApprovedPaymentStatus
                    as "Process Approved Payment Status"
                unapproved of UnapprovedPaymentOutput:
                  process UnapprovedPaymentStatus
                    as "Process Unapproved Payment Status"
              finalize PaymentOutputBranch* using ProcessFinalizePaymentOutputService (outboundMapper = PaymentOutputGrpcMapper) and persist
                as "Finalize Payment Output"
                terminal
              to csv-payment-output-files via CsvPaymentOutputPublishMapper
            """;

        Path tplPath = tempDir.resolve("pipeline.tpl");
        Files.writeString(tplPath, tpl);

        PipelineTemplateConfig template = new PipelineTemplateConfigLoader().load(tplPath);
        PipelineYamlConfig yamlCfg = new PipelineYamlConfigLoader().load(tplPath);

        assertEquals("csv-payments", template.appName());
        assertEquals("GRPC", template.transport());
        assertEquals(4, template.steps().size());
        assertEquals("ONE_TO_MANY", template.steps().get(0).cardinality());
        assertEquals("ONE_TO_ONE", template.steps().get(1).cardinality());
        assertEquals("ONE_TO_ONE", template.steps().get(2).cardinality());
        assertEquals("ONE_TO_ONE", template.steps().get(3).cardinality());
        assertEquals(java.util.Optional.of("PaymentRecord"), template.steps().get(0).deferredOperationOutputTypeName());
        assertTrue(template.steps().get(3).terminal());
        assertEquals("csv-payment-files", yamlCfg.input().object().source());
        assertEquals("csv-payment-output-files", yamlCfg.output().object().target());
        assertEquals(
            List.of("Process Csv Payments Input", "Finalize Payment Output"),
            yamlCfg.aspects().get(0).targetSteps());
    }

    @Test
    void starCardinalityDeducesOneToManyManyToOneAndManyToMany() {
        String tpl = """
            module com.example.stream
            app "Stream Cardinality" via local

            record CsvFile
              path: string
            record Row
              value: string
            record WindowedRow
              value: string
            record BatchSummary
              count: int64

            pipeline of BatchSummary: summarizeCsv
              parse CsvFile
              window Row* (streaming = true)
              summarize WindowedRow*
            """;

        TplCompilationResult res = TplCompilerFrontend.compileString("stream.tpl", tpl);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> steps = (List<Map<String, Object>>) res.document().get("steps");
        assertEquals(3, steps.size());
        assertEquals("ONE_TO_MANY", steps.get(0).get("cardinality"));
        assertEquals("MANY_TO_MANY", steps.get(1).get("cardinality"));
        assertEquals("MANY_TO_ONE", steps.get(2).get("cardinality"));
    }

    @Test
    void loadsTplTransparentlyFromRawInputStreamForRuntimeClasspathLoaders() {
        String tpl = """
            // Leading comment before TPL header
            module com.example.stream
            app "StreamApp" via local on compute

            connector fx-api = http.client@1
            record Req
              id: string
            record Res
              id: string

            pipeline of Res: main
              query Req using fx-api.fx.quote@1
            """;
        var stream = new java.io.ByteArrayInputStream(tpl.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        PipelineYamlConfig loaded = new PipelineYamlConfigLoader().load(stream);
        assertEquals("com.example.stream", loaded.basePackage());
        assertEquals(1, loaded.steps().size());
        assertTrue(loaded.connectors().containsKey("fx-api"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void blockAuthoringWithBindJavaProtocolAliasesAndDottedCapabilitiesLowersCleanly() {
        String graphqlBlock = """
            bind <tpf.graphql.GraphQlQueryRequest> = java org.pipelineframework.connector.graphql.GraphQlQueryRequest
            bind <tpf.graphql.GraphQlMutationRequest> = java org.pipelineframework.connector.graphql.GraphQlMutationRequest
            bind <tpf.graphql.GraphQlResponse> = java org.pipelineframework.connector.graphql.GraphQlResponse
            bind <tpf.graphql.GraphQlResult> = java org.pipelineframework.connector.graphql.GraphQlResult

            bind CanonicalizeGraphQlQueryService = java org.pipelineframework.blocks.graphql.CanonicalizeGraphQlQueryService
            bind CanonicalizeGraphQlMutationService = java org.pipelineframework.blocks.graphql.CanonicalizeGraphQlMutationService
            bind NormalizeGraphQlResponseService = java org.pipelineframework.blocks.graphql.NormalizeGraphQlResponseService

            pipeline of GraphQlResult: graphql-query
              canonicalize GraphQlQueryRequest using CanonicalizeGraphQlQueryService
              query GraphQlQueryRequest using graphql.read/execute.query@1 (capture = [operationKey, variablesJson])
              normalize GraphQlResponse using NormalizeGraphQlResponseService

            pipeline of GraphQlResult: graphql-mutation
              canonicalize GraphQlMutationRequest using CanonicalizeGraphQlMutationService
              command GraphQlMutationRequest using graphql.write/execute.mutation@1
              normalize GraphQlResponse using NormalizeGraphQlResponseService
            """;

        TplCompilationResult res = TplCompilerFrontend.compileString("graphql.tpl", graphqlBlock);
        Map<String, Object> doc = res.document();
        assertEquals(3, doc.get("version"));
        assertFalse(doc.containsKey("appName"));
        assertFalse(doc.containsKey("basePackage"));
        Map<String, Object> pipelines = (Map<String, Object>) doc.get("pipelines");
        assertTrue(pipelines.containsKey("graphql-query"));
        assertTrue(pipelines.containsKey("graphql-mutation"));

        Map<String, Object> queryPipe = (Map<String, Object>) pipelines.get("graphql-query");
        assertEquals("<tpf.graphql.GraphQlQueryRequest>", queryPipe.get("input"));
        assertEquals("<tpf.graphql.GraphQlResult>", queryPipe.get("output"));
        List<Map<String, Object>> querySteps = (List<Map<String, Object>>) queryPipe.get("steps");
        assertEquals(3, querySteps.size());
        assertEquals("org.pipelineframework.blocks.graphql.CanonicalizeGraphQlQueryService", querySteps.get(0).get("service"));
        assertEquals("graphql.read", querySteps.get(1).get("using"));
        assertEquals("execute.query", querySteps.get(1).get("operation"));
        assertEquals(1, querySteps.get(1).get("operationVersion"));
        assertEquals(Map.of("keyFields", List.of("operationKey", "variablesJson")), querySteps.get(1).get("capture"));
        assertEquals(
            Map.of(
                "input", "org.pipelineframework.connector.graphql.GraphQlQueryRequest",
                "output", "org.pipelineframework.connector.graphql.GraphQlResponse"),
            querySteps.get(1).get("java"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void blockDocumentExtractionMappingOptionsStepJavaOverrideAndBlockBindingsLowerCleanly() {
        String docBlock = """
            java org.pipelineframework.blocks.document
              record DocumentFile
                sourceId: string
                fileName: string
                contentType: string
                content: payload_ref
                mapping file to MaterializedDocument (fields = [sourceId, fileName, contentType, content], maxBytes = 10485760)
              record ExtractedDocument
                sourceId: string
                text: string

            bind ExtractDocumentTextService = java org.pipelineframework.blocks.document.ExtractDocumentTextService

            pipeline of ExtractedDocument: document-text-extraction
              extract DocumentFile using ExtractDocumentTextService (java = (input = MaterializedDocument, output = ExtractedDocument))
            """;

        TplCompilationResult docRes = TplCompilerFrontend.compileString("document-text-extraction.tpl", docBlock);
        Map<String, Object> types = (Map<String, Object>) docRes.document().get("types");
        Map<String, Object> docFile = (Map<String, Object>) types.get("DocumentFile");
        Map<String, Object> fileMapping = (Map<String, Object>) ((Map<String, Object>) docFile.get("mappings")).get("file");
        assertEquals("org.pipelineframework.blocks.document.MaterializedDocument", fileMapping.get("type"));
        assertEquals(
            Map.of("fields", List.of("sourceId", "fileName", "contentType", "content"), "maxBytes", 10485760),
            fileMapping.get("options"));
        Map<String, Object> pipe = (Map<String, Object>) ((Map<String, Object>) docRes.document().get("pipelines")).get("document-text-extraction");
        List<Map<String, Object>> steps = (List<Map<String, Object>>) pipe.get("steps");
        assertEquals(
            Map.of(
                "input", "org.pipelineframework.blocks.document.MaterializedDocument",
                "output", "org.pipelineframework.blocks.document.ExtractedDocument"),
            steps.get(0).get("java"));

        String consumerApp = """
            module org.pipelineframework.examples.graphqlproof
            app "GraphQL Block Proof" via local on compute

            bind GraphQlEffectKeyCommandIdGenerator = java org.pipelineframework.connector.graphql.GraphQlEffectKeyCommandIdGenerator
            bind GraphQlAgentState = java org.pipelineframework.blocks.graphql.agent.GraphQlAgentState
            bind GraphQlAgentCompletion = java org.pipelineframework.blocks.graphql.agent.GraphQlAgentCompletion

            connector decision-model = proof.graphql.llm@1 (model = "deterministic-graphql-proof")
            connector primary-graphql = graphql.smallrye@1 (connection = "primary-graphql")

            use block org.pipelineframework.graphql/graphql-agent
              bind llm.decide to decision-model
              bind graphql.read to primary-graphql
              bind graphql.write to primary-graphql (
                id = GraphQlEffectKeyCommandIdGenerator,
                duplicates = return_recorded,
                policy = (requiredExecutionPosture = AUTOMATED, minimumMachineConfirmation = PROVIDER_ACKNOWLEDGED)
              )

            pipeline of GraphQlAgentCompletion: main
              pipeline GraphQlAgentState using graphql-agent terminal
            """;

        TplCompilationResult appRes = TplCompilerFrontend.compileString("pipeline.tpl", consumerApp);
        Map<String, Object> blockBindings = (Map<String, Object>) appRes.document().get("blockBindings");
        Map<String, Object> agentBindings = (Map<String, Object>) blockBindings.get("org.pipelineframework.graphql/graphql-agent");
        assertEquals(Map.of("using", "decision-model"), agentBindings.get("llm.decide"));
        assertEquals(Map.of("using", "primary-graphql"), agentBindings.get("graphql.read"));
        Map<String, Object> writeBind = (Map<String, Object>) agentBindings.get("graphql.write");
        assertEquals("primary-graphql", writeBind.get("using"));
        assertEquals("org.pipelineframework.connector.graphql.GraphQlEffectKeyCommandIdGenerator", writeBind.get("commandIdGenerator"));
        assertEquals("RETURN_RECORDED", writeBind.get("duplicatePolicy"));
        assertFalse(writeBind.containsKey("kind"));

        String siblingBlock = """
            bind ChatState = java org.pipelineframework.blocks.chat.ChatState
            bind ChatPrompt = java org.pipelineframework.blocks.chat.ChatPrompt
            pipeline of ChatPrompt: chat-agent
              pipeline ChatState using chat-context
            """;
        TplCompilationResult sibRes = TplCompilerFrontend.compileString("chat-agent.tpl", siblingBlock);
        assertNotNull(sibRes.document().get("pipelines"));

        TplDiagnosticException ex = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("bad.tpl", "import java com.acme.Foo\n"));
        assertTrue(ex.getMessage().contains("bind <Name> = java"), ex.getMessage());
    }

    @Test
    void lowersHttpPayloadsAndRepresentationsWithFullTemplateLoaderParity(@TempDir Path tempDir) throws Exception {
        String tpl = """
            module org.example
            app "Payload boundaries" via rest on compute

            representation persistence (dialect = postgresql)

            record InvoiceInput
              payload_ref: payload_ref
            record ReceiptOutput
              payload_ref: payload_ref

            source receipts = object.filesystem (binding = files)
            publish invoices = object.filesystem (binding = files)

            payload receipt = download receipts (
              field        = ReceiptOutput.payload_ref,
              contentTypes = ["application/pdf"],
              scope        = "receipt.read"
            )

            payload invoice = upload invoices (
              canonicalType      = InvoiceInput,
              referenceField     = payload_ref,
              contentTypes       = ["application/pdf"],
              maxBytes           = 1024,
              authorizationScope = "invoice.write"
            )
            """;

        Path tplPath = tempDir.resolve("owned-payload-http-generation.tpl");
        Files.writeString(tplPath, tpl);

        PipelineTemplateConfig loaded = new PipelineTemplateConfigLoader().load(tplPath);
        assertEquals("Payload boundaries", loaded.appName());
        assertEquals("org.example", loaded.basePackage());
        assertEquals("REST", loaded.transport());
        assertEquals("COMPUTE", loaded.platform().name());
        assertEquals(0, loaded.steps().size());
        assertEquals(Map.of("dialect", "postgresql"),
            loaded.typeModel().representationProviderConfigurations().get("persistence"));
        assertEquals(2, loaded.httpPayloads().size());

        var receipt = loaded.httpPayloads().get("receipt");
        assertNotNull(receipt);
        assertEquals("ReceiptOutput", receipt.canonicalType());
        assertEquals("payload_ref", receipt.referenceField());
        assertEquals("receipt.read", receipt.authorizationScope());
        assertEquals(List.of("application/pdf"), receipt.contentTypes());

        var invoice = loaded.httpPayloads().get("invoice");
        assertNotNull(invoice);
        assertEquals("InvoiceInput", invoice.canonicalType());
        assertEquals("payload_ref", invoice.referenceField());
        assertEquals(1024L, invoice.maxBytes());
        assertEquals("invoice.write", invoice.authorizationScope());

        // Reject invalid payload direction
        TplDiagnosticException dirEx = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("bad-payload.tpl", "payload bad = stream files ()\n"));
        assertTrue(dirEx.getMessage().contains("'upload' or 'download'"), dirEx.getMessage());
    }

    @Test
    @SuppressWarnings("unchecked")
    void infersVerbBasedJavaServicesWithoutUsingOrRedundantAsClauses() {
        String tpl = """
            module com.acme.clean
            app "Clean Steps" via local on compute

            java com.acme.clean.service
              bind NormalizeGraphQlResponseService
              bind CreateRecordUnapprovedPaymentOutput
              bind ValidateCitationsService
              bind CreateRecord
              bind ProcessFinalizePaymentOutputService

            java com.acme.clean.domain
              record GraphQlResponse
                body: string
              record UnapprovedPaymentStatus
                code: int64
              record UnapprovedPaymentOutput
                code: int64
              record AnswerCandidate
                text: string
              record PaymentOutputBranch
                code: int64
              record PaymentOutput
                code: int64

            pipeline of PaymentOutput: main
              normalize GraphQlResponse
              createRecord UnapprovedPaymentStatus
              validateCitations UnapprovedPaymentOutput
              createRecord AnswerCandidate
              finalize PaymentOutputBranch
            """;
        TplCompilationResult res = TplCompilerFrontend.compileString("clean.tpl", tpl);
        List<Map<String, Object>> steps = (List<Map<String, Object>>) res.document().get("steps");
        assertEquals(5, steps.size());
        assertEquals("com.acme.clean.service.NormalizeGraphQlResponseService", steps.get(0).get("service"));
        assertEquals("Normalize Graph Ql Response", steps.get(0).get("name"));
        assertEquals("com.acme.clean.service.CreateRecordUnapprovedPaymentOutput", steps.get(1).get("service"));
        assertEquals("Create Record Unapproved Payment Output", steps.get(1).get("name"));
        assertEquals("com.acme.clean.service.ValidateCitationsService", steps.get(2).get("service"));
        assertEquals("Validate Citations", steps.get(2).get("name"));
        assertEquals("com.acme.clean.service.CreateRecord", steps.get(3).get("service"));
        assertEquals("Create Record", steps.get(3).get("name"));
        assertEquals("com.acme.clean.service.ProcessFinalizePaymentOutputService", steps.get(4).get("service"));
        assertEquals("Finalize Payment Output", steps.get(4).get("name"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void supportsConvergingMultiEntryUnionsPluginMetadataAndStepSuffixResolution() {
        String tpl = """
            module com.acme.dag
            app "Converging DAG" via local on compute

            plugin persist-before = org.pipelineframework.plugin.persistence.PersistenceService (
              position = BEFORE_STEP,
              order = -100,
              enabledTargets = [LOCAL_CLIENT_STEP]
            )
            plugin review-persistence = org.pipelineframework.plugin.persistence.PersistenceService (
              scope = GLOBAL,
              targetTypes = [ReviewReady]
            )

            java com.acme.dag.step
              bind PrepareInvoiceAnalysisStep
              bind DecideInvoiceApprovalStep
              bind FinalizeDeliveryStep

            java com.acme.dag.domain
              record InvoiceFiles
                id: uuid
              record ReviewReady
                id: uuid
              record NotifyAttempt
                id: uuid
              record DeliveryResult
                id: uuid
              union InvoiceEntry
                invoice: InvoiceFiles
                review: ReviewReady
                notification: NotifyAttempt

            pipeline of DeliveryResult: main
              match InvoiceEntry
                invoice:
                  prepareInvoiceAnalysis InvoiceFiles and persist-before
                review:
                  bypass
                notification:
                  bypass
              decideInvoiceApproval ReviewReady and persist-before
              finalizeDelivery NotifyAttempt terminal
            """;
        TplCompilationResult res = TplCompilerFrontend.compileString("dag.tpl", tpl);
        Map<String, Object> doc = res.document();
        List<Map<String, Object>> steps = (List<Map<String, Object>>) doc.get("steps");
        assertEquals(3, steps.size());
        assertEquals("Prepare Invoice Analysis", steps.get(0).get("name"));
        assertEquals("com.acme.dag.step.PrepareInvoiceAnalysisStep", steps.get(0).get("service"));
        assertEquals("InvoiceEntry", steps.get(0).get("input"));
        assertEquals(List.of("InvoiceFiles"), steps.get(0).get("accepts"));
        assertEquals("ReviewReady", steps.get(0).get("output"));

        assertEquals("Decide Invoice Approval", steps.get(1).get("name"));
        assertEquals("ReviewReady", steps.get(1).get("input"));
        assertEquals("NotifyAttempt", steps.get(1).get("output"));

        assertEquals("Finalize Delivery", steps.get(2).get("name"));
        assertEquals("NotifyAttempt", steps.get(2).get("input"));
        assertEquals("DeliveryResult", steps.get(2).get("output"));

        Map<String, Object> aspects = (Map<String, Object>) doc.get("aspects");
        Map<String, Object> persistBefore = (Map<String, Object>) aspects.get("persist-before");
        assertEquals("STEPS", persistBefore.get("scope"));
        assertEquals("BEFORE_STEP", persistBefore.get("position"));
        assertEquals(-100, persistBefore.get("order"));
        Map<String, Object> reviewPersist = (Map<String, Object>) aspects.get("review-persistence");
        assertEquals("GLOBAL", reviewPersist.get("scope"));
        assertEquals(List.of("ReviewReady"), ((Map<String, Object>) reviewPersist.get("config")).get("targetTypes"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void enforcesStreamSniffingCandidateOrderingProtocolAliasesAndStepTargetDiagnostics() {
        // 1. Stream sniffing recognizes sources starting with bind / payload / representation
        String bindFirst = """
            bind <acme.Req> = java com.acme.Req
            bind <acme.Resp> = java com.acme.Resp
            pipeline of Resp: block-fn
              handle Req using com.acme.HandleService
            """;
        Map<String, Object> sniffed = (Map<String, Object>) new org.pipelineframework.config.pipeline.PipelineYamlDocumentLoader()
            .load(new java.io.ByteArrayInputStream(bindFirst.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertTrue(sniffed.containsKey("pipelines"));

        // 2. Specific austere candidate (CreateInvoice) ranks ahead of verb-only (CreateService)
        List<String> candidates = TplNaming.candidateServiceClassNames("create", "Invoice", "Receipt");
        assertTrue(candidates.indexOf("CreateInvoice") < candidates.indexOf("CreateService"),
            "Expected CreateInvoice before CreateService in " + candidates);
        assertTrue(candidates.indexOf("CreateReceipt") < candidates.indexOf("CreateService"),
            "Expected CreateReceipt before CreateService in " + candidates);

        // 3. Rejects lowercase unqualified identifier after `using java`
        String badUsingJava = """
            module com.acme.bad
            app "Bad" via local
            record A
              id: string
            record B
              id: string
            pipeline of B: main
              handle A using java handler
            """;
        TplDiagnosticException badJavaEx = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("bad-java.tpl", badUsingJava));
        assertTrue(badJavaEx.getMessage().contains("using java"), badJavaEx.getMessage());

        // 4. Query step with params derives name from resolved connector + operation (not "Execute")
        String queryWithParams = """
            module com.acme.q
            app "Q" via local
            connector gh = github.api@1
            record A
              id: string
            record B
              id: string
            pipeline of B: main
              query A using gh.get (capture = [id])
            """;
        Map<String, Object> qDoc = TplCompilerFrontend.compileString("q.tpl", queryWithParams).document();
        Map<String, Object> qStep = ((List<Map<String, Object>>) qDoc.get("steps")).get(0);
        assertEquals("Gh Get", qStep.get("name"));
        assertEquals("gh", qStep.get("using"));
        assertEquals("get", qStep.get("operation"));

        // 5. Rejects protocol alias colliding with a local type name
        String collidingAlias = """
            module com.acme.col
            app "Col" via local
            bind <acme.Remote> as Item = java com.acme.Remote
            record Item
              id: string
            pipeline of Item: main
              handle Item
            """;
        TplDiagnosticException colEx = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("col.tpl", collidingAlias));
        assertTrue(colEx.getMessage().contains("collides with protocol type alias"), colEx.getMessage());

        // 6. Rejects incomplete step java = (input = ...) when output has no Java binding
        String incompleteJava = """
            module com.acme.inc
            app "Inc" via local
            record A
              id: string
            record B
              id: string
            pipeline of B: main
              handle A (java = (input = com.acme.Input))
            """;
        TplDiagnosticException incEx = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("inc.tpl", incompleteJava));
        assertTrue(incEx.getMessage().contains("Incomplete 'java' override"), incEx.getMessage());

        // 7. Normalizes protocol aliases in await named parameters and completion payload
        String awaitAlias = """
            module com.acme.aw
            app "Aw" via local
            bind <acme.Ack> = java com.acme.Ack
            bind <acme.Done> = java com.acme.Done
            java com.acme.aw
              record Req
                id: string
              record Res
                id: string
            pipeline of Res: main
              command Req using submit (id = com.acme.IdGen, duplicates = return_recorded)
                await (immediate = Ack, timeout = 5m, completion = Done via com.acme.DoneProjector)
            """;
        Map<String, Object> awDoc = TplCompilerFrontend.compileString("aw.tpl", awaitAlias).document();
        Map<String, Object> awStep = ((List<Map<String, Object>>) awDoc.get("steps")).get(0);
        Map<String, Object> awaitMap = (Map<String, Object>) awStep.get("await");
        Map<String, Object> opOut = (Map<String, Object>) awaitMap.get("operationOutput");
        assertEquals("<acme.Ack>", opOut.get("type"));
        assertEquals("com.acme.Ack", opOut.get("java"));
        Map<String, Object> comp = (Map<String, Object>) awaitMap.get("completion");
        assertEquals("<acme.Done>", comp.get("type"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void enforcesPerAlternativeStreamingTerminalLiveTypesBypassCarrierAndCommentAwareSniffing(@TempDir Path tempDir) throws Exception {
        // 1. Per-alternative streaming shape: scalar B retained alongside streaming C* must reject batch B*
        String mixedStreamBypass = """
            module com.acme.stream
            app "Stream" via local
            record A
              id: string
            record B
              id: string
            record C
              id: string
            union Choice
              a: A
              b: B

            pipeline of C*: expand
              spread A

            pipeline of C*: main
              seed Choice (sideEffect = true)
              match Choice
                a: bypass
                b: bypass
              pipeline A using expand
              batch B* (streaming = true)
            """;
        TplDiagnosticException mixedEx = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("mixed.tpl", mixedStreamBypass));
        assertTrue(mixedEx.getMessage().contains("non-streaming"), mixedEx.getMessage());

        // Scalar B step consuming retained scalar B alongside streaming C* succeeds when producing C*
        String scalarBToStream = """
            module com.acme.streamok
            app "StreamOk" via local
            record A
              id: string
            record B
              id: string
            record C
              id: string
            union Choice
              a: A
              b: B

            pipeline of C*: expand
              spread A

            pipeline of C*: main
              seed Choice (sideEffect = true)
              match Choice
                a: bypass
                b: bypass
              pipeline A using expand
              expandB B
            """;
        Map<String, Object> okStreamDoc = TplCompilerFrontend.compileString("ok.tpl", scalarBToStream).document();
        assertNotNull(okStreamDoc.get("pipelines"));
        List<Map<String, Object>> okSteps = (List<Map<String, Object>>) okStreamDoc.get("steps");
        assertEquals("ONE_TO_MANY", okSteps.get(okSteps.size() - 1).get("cardinality"));

        // 1b. Rejects explicit streaming target union when all arms are non-streaming
        String fakeStreamTarget = """
            module com.acme.fakestream
            app "FakeStream" via local
            record A
              id: string
            record B
              id: string
            union Choice
              a: A
              b: B

            pipeline of Choice*: main
              match Choice to Choice*
                a: bypass
                b: bypass
            """;
        TplDiagnosticException fakeStreamEx = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("fake.tpl", fakeStreamTarget));
        assertTrue(fakeStreamEx.getMessage().contains("requires a streaming arm result"), fakeStreamEx.getMessage());

        // 1c. Rejects consuming streaming union U* when a scalar payload B of U is also live alongside unrelated D
        String mixedUnionAndPayload = """
            module com.acme.mixedu
            app "MixedU" via local
            record A
              id: string
            record B
              id: string
            record D
              id: string
            union Choice
              a: A
              b: B
            union Tri
              a: A
              b: B
              d: D

            pipeline of Choice*: toChoiceStream
              spread A

            pipeline of Choice*: main
              seed Tri (sideEffect = true)
              match Tri
                a: bypass
                b: bypass
                d: bypass
              pipeline A using toChoiceStream
              consume Choice* (streaming = true)
            """;
        TplDiagnosticException mixedUEx = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("mixedu.tpl", mixedUnionAndPayload));
        assertTrue(mixedUEx.getMessage().contains("mixes streaming ('*') and non-streaming alternatives"), mixedUEx.getMessage());

        // 2. Terminal arm exit validates EVERY surviving liveType, not only typeName()
        String leakyTerminalArm = """
            module com.acme.term
            app "Term" via local
            record A
              id: string
            record B
              id: string
            record Result
              id: string
            union Inner
              a: A
              b: B
            union Outer
              inner: Inner
              done: Result

            pipeline of Result: main
              match Outer
                inner: terminal
                  match Inner
                    a: bypass
                    b: bypass
                  finish A
                done: terminal
            """;
        TplDiagnosticException termEx = assertThrows(TplDiagnosticException.class,
            () -> TplCompilerFrontend.compileString("term.tpl", leakyTerminalArm));
        assertTrue(termEx.getMessage().contains("'B'"), termEx.getMessage());

        // 3. Bypass-only match preserves entry union carrier + selector so PipelineTemplateConfigLoader accepts it
        String bypassOnlyEntry = """
            module com.acme.bypass
            app "Bypass" via local
            record A
              id: string
            record B
              id: string
            record Result
              id: string
            union Choice
              a: A
              b: B

            pipeline of Result: main
              match Choice
                a: bypass
                b: bypass
              transform A
              finish B
            """;
        TplCompilationResult bypassRes = TplCompilerFrontend.compileString("bypass.tpl", bypassOnlyEntry);
        List<Map<String, Object>> bypassSteps = (List<Map<String, Object>>) bypassRes.document().get("steps");
        assertEquals(2, bypassSteps.size());
        assertEquals("Choice", bypassSteps.get(0).get("input"));
        assertEquals(List.of("A"), bypassSteps.get(0).get("accepts"));
        assertEquals("B", bypassSteps.get(1).get("input"));
        Path bypassFile = tempDir.resolve("bypass.tpl");
        Files.writeString(bypassFile, bypassOnlyEntry);
        var loaded = new org.pipelineframework.config.template.PipelineTemplateConfigLoader().load(bypassFile);
        assertEquals("Choice", loaded.steps().get(0).inputTypeName());
        assertEquals(List.of("A"), loaded.steps().get(0).accepts());

        // 4. Block comment with ':' in TPL header is detected as TPL (not YAML mapping)
        String commentedHeader = """
            module /* note: prod */ com.acme.comment
            app "Comment" via local
            record Req
              id: string
            record Res
              id: string
            pipeline of Res: main
              handle Req
            """;
        var loader = new org.pipelineframework.config.pipeline.PipelineYamlDocumentLoader();
        Object commentDoc = loader.load(new java.io.StringReader(commentedHeader));
        assertTrue(commentDoc instanceof Map<?, ?> m && "com.acme.comment".equals(m.get("basePackage")));

        // 5. Whitespace before '*' in pipeline header is detected as TPL
        String spacedStreamHeader = """
            pipeline of string *: main
              split string
            """;
        Object spacedDoc = loader.load(new java.io.StringReader(spacedStreamHeader));
        assertTrue(spacedDoc instanceof Map<?, ?> m && Integer.valueOf(3).equals(m.get("version")));
    }

    @Test
    void unwrapsUnionAcceptForConnectorQueryAndCommandStepsInMatchArms(@TempDir Path tempDir) throws Exception {
        String tpl = """
            module com.acme.agent
            app "Agent" via local

            connector llm = llm.query@1
            connector ops = graphql.client@1

            record AgentState
              objective: string
              effectScope: string

            record AgentTurn
              state: AgentState
              nextEffectKey: string

            record AgentCompletion
              summary: string

            record MutationRequest
              effectKey: string
              payload: string

            union TurnGate
              ready: AgentTurn
              complete: AgentCompletion

            union Decision
              call: <tpf.llm.AgentCall>
              complete: AgentCompletion

            pipeline of AgentCompletion: main
              prepare AgentState
              match TurnGate
                ready:
                  query AgentTurn using llm.decide@1 (
                    config = (
                      instructions = "Decide next action.",
                      modelInputExcludes = [state.effectScope, nextEffectKey],
                      callContext = (state = state)
                    ),
                    callables = (
                      mutate = (
                        using = ops,
                        operation = execute.mutation,
                        operationVersion = 1,
                        kind = command,
                        input = MutationRequest,
                        trustedArguments = (effectKey = nextEffectKey)
                      )
                    )
                  ) as "Decide operation"
                  match Decision
                    call:
                      finish <tpf.llm.AgentCall>
                    complete: terminal
                complete: terminal
            """;
        Path file = tempDir.resolve("agent.tpl");
        Files.writeString(file, tpl);
        var agentCall = new org.pipelineframework.protocol.ProtocolTypeDescriptor(
            new org.pipelineframework.protocol.ProtocolTypeIdentity(
                org.pipelineframework.connector.ConnectorProviderId.of("tpf.llm"), "AgentCall"),
            new org.pipelineframework.config.template.PipelineTemplateTypeDefinition.RecordType(
                "AgentCall",
                List.of(
                    new org.pipelineframework.config.template.PipelineTemplateTypeDefinition.Field(
                        "binding", new org.pipelineframework.config.template.PipelineTemplateTypeReference.Scalar("string")),
                    new org.pipelineframework.config.template.PipelineTemplateTypeDefinition.Field(
                        "operation", new org.pipelineframework.config.template.PipelineTemplateTypeReference.Scalar("string")))));
        var loaded = new org.pipelineframework.config.template.PipelineTemplateConfigLoader(
            System::getProperty,
            System::getenv,
            msg -> {},
            new org.pipelineframework.protocol.ProtocolTypeRegistry(
                List.of(agentCall),
                new org.pipelineframework.connector.ConnectorProviderManifestCatalog(List.of()))).load(file);
        var decideStep = loaded.steps().stream()
            .filter(s -> "Decide operation".equals(s.name()))
            .findFirst()
            .orElseThrow();
        assertEquals("AgentTurn", decideStep.inputTypeName());
        assertTrue(decideStep.accepts().isEmpty());
    }

    @Test
    void lowersStaticBrokerReplyCallbackWithoutEndpointResolver(@TempDir Path tempDir) throws Exception {
        String tpl = """
            module com.acme.risk
            app "Risk Check" via rest on function

            connector events = asyncapi.client@1

            record RiskInput
              orderId: string
            record Ack
              accepted: boolean
            record RiskDecision
              approved: boolean
            record RiskResult
              orderId: string
              approved: boolean

            pipeline of RiskResult: main
              command RiskInput using events.credit.risk.request@1 (id = RiskCommandId)
                await Ack (
                  timeout     = 10m,
                  correlation = signedResumeToken,
                  callback    = risk.reply (auth = RiskReplyAuthenticator),
                  completion  = RiskDecision via RiskDecisionProjector
                )
                as "Request credit risk check"
            """;
        Path file = tempDir.resolve("risk.tpl");
        Files.writeString(file, tpl);
        var loaded = new PipelineYamlConfigLoader().load(file);
        var step = loaded.steps().getFirst();
        var cb = step.awaitConfig().callback().orElseThrow();
        assertEquals("risk.reply", cb.name());
        assertTrue(cb.endpointResolver().isEmpty());
        assertEquals("com.acme.risk.RiskReplyAuthenticator", cb.authenticator());
    }

    @Test
    void lowersFromEventInputBoundaryInTplAndYamlV3(@TempDir Path tempDir) throws Exception {
        String tpl = """
            module com.acme.orders
            app "Order Intake" via rest on function

            connector webhooks = http.client@1

            record OrderCreated
              orderId: string
            record OrderOutcome
              orderId: string

            pipeline of OrderOutcome: main
              from event webhooks.order.created@1 (auth = OrderWebhookAuthenticator, idempotency = OrderIdempotencyExtractor)
              step OrderCreated using ProcessOrderService
                as "Process order"
            """;
        Path file = tempDir.resolve("orders.tpl");
        Files.writeString(file, tpl);
        var yamlCfg = new PipelineYamlConfigLoader().load(file);
        var tplCfg = new org.pipelineframework.config.template.PipelineTemplateConfigLoader().load(file);
        var ev = yamlCfg.input().event();
        assertEquals("webhooks", ev.using());
        assertEquals("order.created", ev.event());
        assertEquals(1, ev.eventVersion());
        assertEquals("OrderCreated", ev.type());
        assertEquals("com.acme.orders.OrderWebhookAuthenticator", ev.authenticator());
        assertEquals(java.util.Optional.of("com.acme.orders.OrderIdempotencyExtractor"), ev.idempotencyExtractor());
        assertEquals(ev, tplCfg.input().event());
    }

    @Test
    void preservesObjectSourceNamedEventAndRejectsConflictingFromEventAliases(@TempDir Path tempDir) throws Exception {
        String objectSourceTpl = """
            module com.acme.files
            app "Event File Ingest" via local

            source event = object.filesystem (directory = "/tmp/events")

            record FileRow
              id: string
            record RowOut
              id: string

            pipeline of RowOut: main
              from event via EventObjectMapper
              step FileRow using ProcessFileRowService
                as "Process row"
            """;
        Path objFile = tempDir.resolve("event-object.tpl");
        Files.writeString(objFile, objectSourceTpl);
        var objCfg = new PipelineYamlConfigLoader().load(objFile);
        assertEquals("event", objCfg.input().object().source());
        assertNull(objCfg.input().event());

        String conflictAuthTpl = """
            module com.acme.orders
            app "Order Intake" via rest

            connector webhooks = http.client@1
            record OrderCreated
              orderId: string
            record OrderOutcome
              orderId: string

            pipeline of OrderOutcome: main
              from event webhooks.order.created@1 (auth = AuthA, authenticator = AuthB)
              step OrderCreated using ProcessOrderService
                as "Process order"
            """;
        Path conflictAuth = tempDir.resolve("conflict-auth.tpl");
        Files.writeString(conflictAuth, conflictAuthTpl);
        assertThrows(TplDiagnosticException.class, () -> new PipelineYamlConfigLoader().load(conflictAuth));

        String conflictIdemTpl = """
            module com.acme.orders
            app "Order Intake" via rest

            connector webhooks = http.client@1
            record OrderCreated
              orderId: string
            record OrderOutcome
              orderId: string

            pipeline of OrderOutcome: main
              from event webhooks.order.created@1 (auth = AuthA, idempotency = ExtA, idempotencyExtractor = ExtB)
              step OrderCreated using ProcessOrderService
                as "Process order"
            """;
        Path conflictIdem = tempDir.resolve("conflict-idem.tpl");
        Files.writeString(conflictIdem, conflictIdemTpl);
        assertThrows(TplDiagnosticException.class, () -> new PipelineYamlConfigLoader().load(conflictIdem));
    }

    @Test
    void preservesUnionInputAndAcceptsForEntryMatchConnectorSteps(@TempDir Path tempDir) throws Exception {
        String tpl = """
            module com.acme.entry
            app "Entry Match Connector" via local

            connector app-conn = app.connector@1
            connector llm = llm.query@1

            record ChatIngress
              requestId: string
              secretScope: string
              text: string

            record ActionRequest
              requestId: string

            record MutationRequest
              effectKey: string

            record FinalResult
              message: string

            union EntryAdmission
              chat: ChatIngress
              done: FinalResult

            union Decision
              call: <tpf.llm.AgentCall>
              complete: FinalResult

            union CommandAdmission
              action: ActionRequest
              done: FinalResult

            pipeline of FinalResult: sub
              match CommandAdmission
                action of FinalResult:
                  command ActionRequest using app-conn.action.apply@1 (
                    id = ActionCommandId,
                    duplicates = RETURN_RECORDED
                  ) as "Apply entry action"
                done: terminal

            pipeline of FinalResult: main
              match EntryAdmission
                chat:
                  query ChatIngress using llm.decide@1 (
                    config = (
                      instructions = "Decide.",
                      modelInputExcludes = [secretScope],
                      callContext = (req = requestId)
                    ),
                    callables = (
                      mutate = (
                        using = app-conn,
                        operation = execute.mutation,
                        operationVersion = 1,
                        kind = command,
                        input = MutationRequest,
                        trustedArguments = (effectKey = requestId)
                      )
                    )
                  ) as "Decide from entry match"
                  match Decision
                    call:
                      finish <tpf.llm.AgentCall>
                    complete: terminal
                done: terminal
            """;
        Path file = tempDir.resolve("entry-match.tpl");
        Files.writeString(file, tpl);
        var agentCall = new org.pipelineframework.protocol.ProtocolTypeDescriptor(
            new org.pipelineframework.protocol.ProtocolTypeIdentity(
                org.pipelineframework.connector.ConnectorProviderId.of("tpf.llm"), "AgentCall"),
            new org.pipelineframework.config.template.PipelineTemplateTypeDefinition.RecordType(
                "AgentCall",
                List.of(
                    new org.pipelineframework.config.template.PipelineTemplateTypeDefinition.Field(
                        "binding", new org.pipelineframework.config.template.PipelineTemplateTypeReference.Scalar("string")),
                    new org.pipelineframework.config.template.PipelineTemplateTypeDefinition.Field(
                        "operation", new org.pipelineframework.config.template.PipelineTemplateTypeReference.Scalar("string")))));
        var loaded = new org.pipelineframework.config.template.PipelineTemplateConfigLoader(
            System::getProperty,
            System::getenv,
            msg -> {},
            new org.pipelineframework.protocol.ProtocolTypeRegistry(
                List.of(agentCall),
                new org.pipelineframework.connector.ConnectorProviderManifestCatalog(List.of()))).load(file);

        var mainFirst = loaded.steps().getFirst();
        assertEquals("Decide from entry match", mainFirst.name());
        assertEquals("EntryAdmission", mainFirst.inputTypeName());
        assertEquals(List.of("ChatIngress"), mainFirst.accepts());

        var subDef = loaded.pipelines().get("sub");
        assertNotNull(subDef);
        var subFirst = subDef.steps().getFirst();
        assertEquals("Apply entry action", subFirst.name());
        assertEquals("CommandAdmission", subFirst.inputTypeName());
        assertEquals(List.of("ActionRequest"), subFirst.accepts());
    }
}
