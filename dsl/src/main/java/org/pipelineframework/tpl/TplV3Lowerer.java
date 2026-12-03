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

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.pipelineframework.config.expression.InlineAwaitProjectorContract;
import org.pipelineframework.config.expression.InlineRejectSpec;
import org.pipelineframework.config.expression.InlineStepContract;
import org.pipelineframework.config.expression.InlineStepKind;
import org.pipelineframework.config.expression.PureExpr;
import org.pipelineframework.config.expression.PureExprCanonicalizer;
import org.pipelineframework.config.parallel.ParallelArmContract;
import org.pipelineframework.config.parallel.ParallelContractCodec;
import org.pipelineframework.config.parallel.ParallelForkJoinContract;
import org.pipelineframework.config.source.SourceSpan;
import org.pipelineframework.config.source.SourceSpanIndex;
import org.pipelineframework.tpl.TplAst.*;
import org.pipelineframework.tpl.TplModuleResolver.ResolvedProgram;

/**
 * Type-checks, stream-shape-checks, exhaustiveness-checks, and lowers a resolved {@code .tpl}
 * program into the canonical TPF v3 normalized document model.
 */
public final class TplV3Lowerer {

    /**
     * Result of lowering a resolved TPL program into a canonical v3 document map.
     *
     * @param document canonical v3 document map consumable by all TPF DSL loaders
     * @param sourceSpans source-span index mapping lowered symbols back to {@code .tpl} coordinates
     */
    public record LoweredResult(Map<String, Object> document, SourceSpanIndex sourceSpans) {
    }

    private record AspectAttachment(
        boolean before,
        String aspectName,
        String pipelineName,
        String stepName,
        SourceSpan span
    ) {
    }

    private record PipelineStepRecord(String pipelineName, String stepName, String normalizedToken) {
    }

    private static final Set<String> RESERVED_STEP_KEYS = Set.of(
        "name", "kind", "service", "cardinality", "input", "output", "accepts", "java",
        "pipeline", "using", "operation", "operationVersion", "command", "commandIdGenerator",
        "duplicatePolicy", "policy", "capture", "await", "inboundMapper", "outboundMapper",
        "terminal", "inlineExpression", "parallel");

    private record FlowState(String typeName, boolean streaming) {
    }

    private final ResolvedProgram program;
    private final Map<String, TypeDecl> typesByName = new LinkedHashMap<>();
    private final Map<String, String> javaTypeByCanonicalName = new LinkedHashMap<>();
    private final Map<String, PipelineDecl> pipelinesByName = new LinkedHashMap<>();
    private final Map<String, ConnectorDecl> connectorsByName = new LinkedHashMap<>();
    private final Map<String, AspectDecl> aspectsByName = new LinkedHashMap<>();
    private final Map<String, String> blockAliasToQualifiedId = new LinkedHashMap<>();
    private final Map<String, String> explicitJavaImports = new LinkedHashMap<>();
    private final List<String> wildcardJavaPackages = new ArrayList<>();
    private final SourceSpanIndex.Builder spans = SourceSpanIndex.builder();
    private final List<AspectAttachment> aspectAttachments = new ArrayList<>();
    private final List<PipelineStepRecord> loweredSteps = new ArrayList<>();
    private final Map<String, Object> loweredTypes = new LinkedHashMap<>();
    private final Set<String> syntheticJoinTypes = new LinkedHashSet<>();
    private int inlineStepCounter = 0;

    private TplV3Lowerer(ResolvedProgram program) {
        this.program = Objects.requireNonNull(program, "program must not be null");
    }

    /**
     * Checks and lowers a resolved {@code .tpl} program into canonical v3 map form.
     *
     * @param program resolved program
     * @return lowered document and source span index
     */
    public static LoweredResult lower(ResolvedProgram program) {
        return new TplV3Lowerer(program).execute();
    }

    private LoweredResult execute() {
        indexDeclarations();

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("version", 3);

        program.app().ifPresent(app -> {
            root.put("appName", app.appName());
            app.transport().ifPresent(t -> root.put("transport", t.toUpperCase(Locale.ROOT)));
            app.platform().ifPresent(p -> root.put("platform", p.toUpperCase(Locale.ROOT)));
        });
        program.modulePackage().ifPresent(pkg -> root.put("basePackage", pkg));

        if (!program.connectors().isEmpty()) {
            root.put("connectors", lowerConnectors());
        }
        if (!program.sources().isEmpty()) {
            root.put("sources", lowerBoundaries(program.sources(), true));
        }
        if (!program.publishes().isEmpty()) {
            root.put("publish", lowerBoundaries(program.publishes(), false));
        }
        if (!program.blockUses().isEmpty()) {
            Map<String, Object> bindings = lowerBlockBindings();
            if (!bindings.isEmpty()) {
                root.put("blockBindings", bindings);
            }
        }

        if (!program.types().isEmpty()) {
            loweredTypes.putAll(lowerTypes());
        }

        PipelineDecl mainPipeline = pipelinesByName.get("main");
        if (mainPipeline != null) {
            Map<String, Object> contract = new LinkedHashMap<>();
            contract.put("input", renderTypeRefName(mainPipeline.inputType()));
            contract.put("output", renderTypeRefName(mainPipeline.outputType()));
            root.put("contract", contract);

            mainPipeline.inputBoundary().ifPresent(b -> root.put("input", lowerInputBoundary(b, mainPipeline.inputType())));
            mainPipeline.outputBoundary().ifPresent(b -> root.put("output", lowerOutputBoundary(b, mainPipeline.outputType())));
        }

        Map<String, Object> nestedPipelines = new LinkedHashMap<>();
        for (PipelineDecl p : program.pipelines()) {
            if ("main".equals(p.name())) {
                continue;
            }
            nestedPipelines.put(p.name(), lowerPipelineDefinition(p));
        }
        if (!nestedPipelines.isEmpty()) {
            root.put("pipelines", nestedPipelines);
        }

        if (mainPipeline != null) {
            root.put("steps", lowerPipelineSteps(mainPipeline));
        }

        if (!loweredTypes.isEmpty()) {
            root.put("types", loweredTypes);
        }

        Map<String, Object> aspects = lowerAspects();
        if (!aspects.isEmpty()) {
            root.put("aspects", aspects);
        }

        return new LoweredResult(root, spans.build());
    }

    private void indexDeclarations() {
        for (JavaImportDecl imp : program.javaImports()) {
            if (imp.wildcard()) {
                if (!wildcardJavaPackages.contains(imp.packageOrClass())) {
                    wildcardJavaPackages.add(imp.packageOrClass());
                }
            } else {
                String fqcn = imp.packageOrClass();
                String simple = fqcn.substring(fqcn.lastIndexOf('.') + 1);
                String previous = explicitJavaImports.putIfAbsent(simple, fqcn);
                if (previous != null && !previous.equals(fqcn)) {
                    throw new TplDiagnosticException(imp.span(),
                        "Ambiguous Java import for simple name '" + simple + "': '" + previous + "' and '" + fqcn + "'");
                }
            }
        }
        for (ConnectorDecl c : program.connectors()) {
            if (connectorsByName.putIfAbsent(c.name(), c) != null) {
                throw new TplDiagnosticException(c.span(), "Duplicate connector declaration '" + c.name() + "'");
            }
            spans.connector(c.name(), c.span());
        }
        Set<String> seenSources = new LinkedHashSet<>();
        for (BoundaryDecl s : program.sources()) {
            if (!seenSources.add(s.name())) {
                throw new TplDiagnosticException(s.span(), "Duplicate source declaration '" + s.name() + "'");
            }
        }
        Set<String> seenPublishes = new LinkedHashSet<>();
        for (BoundaryDecl p : program.publishes()) {
            if (!seenPublishes.add(p.name())) {
                throw new TplDiagnosticException(p.span(), "Duplicate publish declaration '" + p.name() + "'");
            }
        }
        for (AspectDecl a : program.aspects()) {
            if (aspectsByName.putIfAbsent(a.name(), a) != null) {
                throw new TplDiagnosticException(a.span(), "Duplicate aspect declaration '" + a.name() + "'");
            }
        }
        for (TypeDecl t : program.types()) {
            if (typesByName.putIfAbsent(t.name(), t) != null) {
                throw new TplDiagnosticException(t.span(), "Duplicate type declaration '" + t.name() + "'");
            }
            t.javaClass().ifPresent(java -> javaTypeByCanonicalName.put(t.name(), java));
            spans.type(t.name(), t.span());
        }
        for (PipelineDecl p : program.pipelines()) {
            if (pipelinesByName.putIfAbsent(p.name(), p) != null) {
                throw new TplDiagnosticException(p.span(), "Duplicate pipeline declaration '" + p.name() + "'");
            }
            spans.pipeline(p.name(), p.span());
        }
        for (BlockUseDecl b : program.blockUses()) {
            String key = b.alias().orElseGet(() -> {
                int slash = b.qualifiedId().lastIndexOf('/');
                return slash >= 0 ? b.qualifiedId().substring(slash + 1) : b.qualifiedId();
            });
            if (pipelinesByName.containsKey(key)) {
                throw new TplDiagnosticException(b.span(),
                    "Block alias '" + key + "' conflicts with local pipeline '" + key
                        + "'; specify a distinct 'as <alias>' or rename the pipeline");
            }
            String prev = blockAliasToQualifiedId.putIfAbsent(key, b.qualifiedId());
            if (prev != null && !prev.equals(b.qualifiedId())) {
                throw new TplDiagnosticException(b.span(),
                    "Duplicate block alias '" + key + "' for '" + prev + "' and '" + b.qualifiedId() + "'");
            }
        }
    }

    private Map<String, Object> lowerConnectors() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (ConnectorDecl c : program.connectors()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("provider", c.provider());
            entry.put("version", c.version());
            if (!c.config().isEmpty()) {
                entry.put("config", lowerValueMap(c.config()));
            }
            out.put(c.name(), entry);
        }
        return out;
    }

    private Map<String, Object> lowerBoundaries(List<BoundaryDecl> decls, boolean isSource) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (BoundaryDecl d : decls) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("kind", d.kind());
            entry.put("provider", d.provider());
            Map<String, Object> rawConfig = lowerValueMap(d.config());
            Map<String, Object> location = new LinkedHashMap<>();
            Map<String, Object> naming = new LinkedHashMap<>();
            Map<String, Object> payload = new LinkedHashMap<>();

            for (var kv : rawConfig.entrySet()) {
                String k = kv.getKey();
                Object v = kv.getValue();
                if (("root".equals(k) || "prefix".equals(k) || "bucket".equals(k)) && !rawConfig.containsKey("location")) {
                    location.put(k, v);
                } else if (!isSource && "keyTemplate".equals(k) && !rawConfig.containsKey("naming")) {
                    naming.put(k, v);
                } else if (!isSource && "contentType".equals(k) && !rawConfig.containsKey("payload")) {
                    payload.put(k, v);
                } else if (isSource && "include".equals(k) && !rawConfig.containsKey("filter")) {
                    entry.put("filter", Map.of("include", v));
                } else {
                    entry.put(k, v);
                }
            }
            if (!location.isEmpty()) {
                entry.put("location", location);
            }
            if (!naming.isEmpty()) {
                entry.put("naming", naming);
            }
            if (!payload.isEmpty()) {
                entry.put("payload", payload);
            }
            out.put(d.name(), entry);
        }
        return out;
    }

    private Map<String, Object> lowerInputBoundary(PipelineBoundary b, TypeRef rootInput) {
        if ("subscription".equals(b.kind())) {
            if (b.javaType().isPresent()) {
                throw new TplDiagnosticException(b.span(),
                    "Input subscription boundary does not support 'as <JavaType>'");
            }
            if (!b.options().isEmpty()) {
                throw new TplDiagnosticException(b.span(),
                    "Input subscription boundary does not support extra options: " + b.options().keySet());
            }
            Map<String, Object> sub = new LinkedHashMap<>();
            sub.put("publication", b.target());
            b.mapper().ifPresent(m -> sub.put("mapper", resolveJavaSymbol(m, b.span())));
            return Map.of("subscription", sub);
        }
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("from", b.target());
        Map<String, Object> emits = new LinkedHashMap<>();
        String typeName = renderTypeRefName(rootInput);
        String javaType = b.javaType()
            .map(ref -> resolveJavaSymbol(ref, b.span()))
            .orElseGet(() -> javaTypeByCanonicalName.getOrDefault(typeName,
                program.modulePackage().map(pkg -> pkg + ".domain." + typeName).orElse(typeName)));
        emits.put("type", javaType);
        emits.put("typeName", typeName);
        b.mapper().ifPresent(m -> emits.put("mapper", resolveJavaSymbol(m, b.span())));
        input.put("emits", emits);
        for (var entry : b.options().entrySet()) {
            String key = entry.getKey();
            if ("from".equals(key) || "emits".equals(key) || "consumes".equals(key)) {
                throw new TplDiagnosticException(entry.getValue().span(),
                    "Input boundary option '" + key + "' cannot override structural field '" + key + "'");
            }
            input.put(key, lowerValue(entry.getValue()));
        }
        return input;
    }

    private Map<String, Object> lowerOutputBoundary(PipelineBoundary b, TypeRef rootOutput) {
        if ("checkpoint".equals(b.kind())) {
            if (b.mapper().isPresent()) {
                throw new TplDiagnosticException(b.span(),
                    "Output checkpoint boundary does not support 'via <Mapper>'");
            }
            if (b.javaType().isPresent()) {
                throw new TplDiagnosticException(b.span(),
                    "Output checkpoint boundary does not support 'as <JavaType>'");
            }
            Map<String, Object> cp = new LinkedHashMap<>();
            cp.put("publication", b.target());
            for (var entry : b.options().entrySet()) {
                if (!"idempotencyKeyFields".equals(entry.getKey())) {
                    throw new TplDiagnosticException(entry.getValue().span(),
                        "Unsupported option '" + entry.getKey()
                            + "' on output checkpoint boundary (only 'idempotencyKeyFields' is supported)");
                }
                if (!(entry.getValue() instanceof ListVal lv)) {
                    throw new TplDiagnosticException(entry.getValue().span(),
                        "Option 'idempotencyKeyFields' on output checkpoint boundary must be a list of non-blank field names");
                }
                List<String> fields = new ArrayList<>(lv.items().size());
                for (ValueExpr item : lv.items()) {
                    if (!(item instanceof StringVal sv) || sv.value().isBlank()) {
                        throw new TplDiagnosticException(item.span(),
                            "Option 'idempotencyKeyFields' entries must be non-blank string literals");
                    }
                    fields.add(sv.value());
                }
                cp.put(entry.getKey(), List.copyOf(fields));
            }
            return Map.of("checkpoint", cp);
        }
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("to", b.target());
        Map<String, Object> consumes = new LinkedHashMap<>();
        String typeName = renderTypeRefName(rootOutput);
        String javaType = b.javaType()
            .map(ref -> resolveJavaSymbol(ref, b.span()))
            .orElseGet(() -> javaTypeByCanonicalName.getOrDefault(typeName,
                program.modulePackage().map(pkg -> pkg + ".domain." + typeName).orElse(typeName)));
        consumes.put("type", javaType);
        consumes.put("typeName", typeName);
        b.mapper().ifPresent(m -> consumes.put("mapper", resolveJavaSymbol(m, b.span())));
        output.put("consumes", consumes);
        for (var entry : b.options().entrySet()) {
            String key = entry.getKey();
            if ("to".equals(key) || "consumes".equals(key) || "emits".equals(key)) {
                throw new TplDiagnosticException(entry.getValue().span(),
                    "Output boundary option '" + key + "' cannot override structural field '" + key + "'");
            }
            output.put(key, lowerValue(entry.getValue()));
        }
        return output;
    }

    private Map<String, Object> lowerBlockBindings() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (BlockUseDecl b : program.blockUses()) {
            if (b.bindings().isEmpty()) {
                continue;
            }
            Map<String, Object> reqs = new LinkedHashMap<>();
            for (var entry : b.bindings().entrySet()) {
                Object val = lowerValue(entry.getValue());
                if (val instanceof Map<?, ?> map) {
                    Map<String, Object> resolved = new LinkedHashMap<>();
                    for (var kv : map.entrySet()) {
                        String k = String.valueOf(kv.getKey());
                        Object v = kv.getValue();
                        if ("commandIdGenerator".equals(k) && v instanceof String s) {
                            resolved.put(k, resolveJavaSymbol(s, entry.getValue().span()));
                        } else {
                            resolved.put(k, v);
                        }
                    }
                    reqs.put(entry.getKey(), resolved);
                } else {
                    reqs.put(entry.getKey(), val);
                }
            }
            if (out.containsKey(b.qualifiedId())) {
                throw new TplDiagnosticException(b.span(),
                    "Duplicate block bindings for '" + b.qualifiedId()
                        + "'; each block qualified ID may only be bound once");
            }
            out.put(b.qualifiedId(), reqs);
        }
        return out;
    }

    private Map<String, Object> lowerTypes() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (TypeDecl decl : program.types()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            decl.javaClass().ifPresent(java -> entry.put("java", java));
            switch (decl) {
                case RecordDecl r -> {
                    List<Object> fields = new ArrayList<>();
                    for (FieldDecl f : r.fields()) {
                        fields.add(lowerField(f));
                    }
                    entry.put("fields", fields);
                    if (!r.mappings().isEmpty()) {
                        entry.put("mappings", lowerMappings(r.mappings()));
                    }
                }
                case WrapDecl w -> {
                    entry.put("wraps", renderTypeRefName(w.wrappedType()));
                    w.constraints().forEach((k, v) -> entry.put(k, lowerValue(v)));
                    if (!w.mappings().isEmpty()) {
                        entry.put("mappings", lowerMappings(w.mappings()));
                    }
                }
                case AliasDecl a -> entry.put("alias", renderTypeRefName(a.targetType()));
                case UnionDecl u -> {
                    Map<String, Object> variants = new LinkedHashMap<>();
                    for (UnionVariantDecl v : u.variants()) {
                        if (variants.putIfAbsent(v.discriminator(), renderTypeRefName(v.payloadType())) != null) {
                            throw new TplDiagnosticException(v.span(),
                                "Duplicate union variant discriminator '" + v.discriminator()
                                    + "' in union '" + u.name() + "'");
                        }
                    }
                    entry.put("variants", variants);
                    if (!u.mappings().isEmpty()) {
                        entry.put("mappings", lowerMappings(u.mappings()));
                    }
                }
            }
            out.put(decl.name(), entry);
        }
        return out;
    }

    private Object lowerField(FieldDecl field) {
        TypeRef ref = field.type();
        String typeStr = renderTypeRefName(ref);
        if (ref.repeated()) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("name", field.name());
            map.put("repeated", typeStr);
            if (field.optionalPresence()) {
                map.put("presence", "OPTIONAL");
            }
            ref.minItems().ifPresent(min -> map.put("minItems", min));
            ref.maxItems().ifPresent(max -> map.put("maxItems", max));
            for (var entry : field.constraints().entrySet()) {
                String key = entry.getKey();
                if (!"minItems".equals(key) && !"maxItems".equals(key)) {
                    throw new TplDiagnosticException(entry.getValue().span(),
                        "Unsupported constraint '" + key + "' on repeated field '" + field.name()
                            + "' (only minItems and maxItems are supported on repeated fields)");
                }
                map.put(key, lowerValue(entry.getValue()));
            }
            return map;
        }
        if (field.optionalPresence() || ref.nullable() || !field.constraints().isEmpty()) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("name", field.name());
            map.put("type", typeStr);
            if (field.optionalPresence()) {
                map.put("presence", "OPTIONAL");
            }
            if (ref.nullable()) {
                map.put("nullability", "NULLABLE");
            }
            field.constraints().forEach((k, v) -> map.put(k, lowerValue(v)));
            return map;
        }
        return List.of(field.name(), typeStr);
    }

    private Map<String, Object> lowerMappings(List<MappingAnnotation> mappings) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (MappingAnnotation m : mappings) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("type", resolveJavaSymbol(m.targetClass(), m.span()));
            m.mapperClass().ifPresent(mapper -> entry.put("mapper", resolveJavaSymbol(mapper, m.span())));
            out.put(m.surface(), entry);
        }
        return out;
    }

    private Map<String, Object> lowerPipelineDefinition(PipelineDecl pipeline) {
        if (pipeline.inputBoundary().isPresent()) {
            throw new TplDiagnosticException(pipeline.inputBoundary().orElseThrow().span(),
                "Input boundary 'from' is only supported on the root 'main' pipeline, not on child pipeline '"
                    + pipeline.name() + "'");
        }
        if (pipeline.outputBoundary().isPresent()) {
            throw new TplDiagnosticException(pipeline.outputBoundary().orElseThrow().span(),
                "Output boundary 'to' is only supported on the root 'main' pipeline, not on child pipeline '"
                    + pipeline.name() + "'");
        }
        Map<String, Object> def = new LinkedHashMap<>();
        def.put("input", renderTypeRefName(pipeline.inputType()));
        def.put("output", renderTypeRefName(pipeline.outputType()));
        def.put("steps", lowerPipelineSteps(pipeline));
        return def;
    }

    private List<Map<String, Object>> lowerPipelineSteps(PipelineDecl pipeline) {
        List<Map<String, Object>> ordinarySteps = new ArrayList<>();
        List<Map<String, Object>> deferredTailRecurses = new ArrayList<>();
        Set<String> seenStepNames = new LinkedHashSet<>();

        String rootInput = renderTypeRefName(pipeline.inputType());
        String rootOutput = renderTypeRefName(pipeline.outputType());

        FlowState finalState = lowerFlow(
            pipeline,
            pipeline.flow(),
            new FlowState(rootInput, false),
            Optional.empty(),
            Optional.of(rootOutput),
            ordinarySteps,
            deferredTailRecurses,
            seenStepNames,
            false);

        if (finalState != null && syntheticJoinTypes.contains(finalState.typeName())) {
            throw new TplDiagnosticException(
                pipeline.span(),
                "Anonymous .par join record '" + finalState.typeName()
                    + "' cannot cross the pipeline output boundary; declare an explicit '-> TargetRecord' on .par or project it first");
        }
        if (finalState != null && !finalState.typeName().equals(rootOutput) && !isVariantOfUnion(finalState.typeName(), rootOutput)) {
            throw new TplDiagnosticException(
                pipeline.span(),
                "Pipeline '" + pipeline.name() + "' ends with type '" + finalState.typeName()
                    + "' which does not match declared output '" + rootOutput + "'");
        }

        List<Map<String, Object>> allSteps = new ArrayList<>(ordinarySteps.size() + deferredTailRecurses.size());
        allSteps.addAll(ordinarySteps);
        allSteps.addAll(deferredTailRecurses);
        return allSteps;
    }

    private FlowState lowerFlow(
        PipelineDecl enclosingPipeline,
        FlowChain flow,
        FlowState initialState,
        Optional<UnionAcceptHint> firstStepAcceptHint,
        Optional<String> expectedExitType,
        List<Map<String, Object>> stepsOut,
        List<Map<String, Object>> deferredTailRecurses,
        Set<String> seenStepNames,
        boolean insideTerminalArm
    ) {
        FlowState state = initialState;
        Optional<UnionAcceptHint> pendingHint = firstStepAcceptHint;
        List<Stage> stages = flow.stages();
        for (int i = 0; i < stages.size(); i++) {
            Stage stage = stages.get(i);
            boolean isLast = i == stages.size() - 1;
            Optional<String> stageExpectedOutput = isLast
                ? expectedExitType
                : peekNextRequiredInput(stages.get(i + 1));
            if (stage instanceof StepStage step) {
                boolean isTailRecurse = insideTerminalArm && isLast && step.verb() == StepVerb.RECURSE;
                boolean terminalExit = insideTerminalArm && isLast;
                state = lowerStepStage(
                    enclosingPipeline, step, state, pendingHint, stageExpectedOutput,
                    isTailRecurse ? deferredTailRecurses : stepsOut,
                    seenStepNames, terminalExit);
                pendingHint = Optional.empty();
            } else if (stage instanceof MatchStage match) {
                state = lowerMatchStage(
                    enclosingPipeline, match, state, stageExpectedOutput,
                    stepsOut, deferredTailRecurses, seenStepNames);
                pendingHint = Optional.empty();
            } else if (stage instanceof ProjectStage project) {
                state = lowerProjectStage(
                    enclosingPipeline, project, state, pendingHint, stageExpectedOutput, stepsOut, seenStepNames);
                pendingHint = Optional.empty();
            } else if (stage instanceof RouteStage route) {
                state = lowerRouteStage(
                    enclosingPipeline, route, state, pendingHint, stageExpectedOutput, stepsOut, seenStepNames);
                pendingHint = Optional.empty();
            } else if (stage instanceof GuardStage guard) {
                state = lowerGuardStage(
                    enclosingPipeline, guard, state, pendingHint, stepsOut, seenStepNames);
                pendingHint = Optional.empty();
            } else if (stage instanceof ParallelStage parallel) {
                state = lowerParallelStage(
                    enclosingPipeline, parallel, state, pendingHint, stageExpectedOutput, stepsOut, seenStepNames);
                pendingHint = Optional.empty();
            }
        }
        return state;
    }

    private Optional<String> peekNextRequiredInput(Stage nextStage) {
        if (nextStage instanceof StepStage nextStep) {
            if (nextStep.verb() == StepVerb.CALL && nextStep.target().isPresent()) {
                String ref = nextStep.target().orElseThrow();
                PipelineDecl targetPipe = blockAliasToQualifiedId.containsKey(ref) ? null : pipelinesByName.get(ref);
                if (targetPipe != null) {
                    return Optional.of(renderTypeRefName(targetPipe.inputType()));
                }
            }
        }
        return Optional.empty();
    }

    private record UnionAcceptHint(String unionTypeName, String acceptedVariantType) {
    }

    private FlowState lowerStepStage(
        PipelineDecl enclosingPipeline,
        StepStage step,
        FlowState inState,
        Optional<UnionAcceptHint> acceptHint,
        Optional<String> expectedOutput,
        List<Map<String, Object>> stepsOut,
        Set<String> seenStepNames,
        boolean terminalExit
    ) {
        String stepName = resolveStepName(step);
        if (!seenStepNames.add(stepName)) {
            throw new TplDiagnosticException(step.span(),
                "Duplicate step name '" + stepName + "' in pipeline '" + enclosingPipeline.name()
                    + "'; add an explicit 'as \"...\"' display name to disambiguate");
        }
        spans.step(enclosingPipeline.name(), stepName, step.span());
        loweredSteps.add(new PipelineStepRecord(
            enclosingPipeline.name(), stepName, TplNaming.normalizeStepToken(stepName)));

        String inputTypeName = acceptHint.map(UnionAcceptHint::unionTypeName).orElse(inState.typeName());
        String effectiveJavaInputLogical = acceptHint.map(UnionAcceptHint::acceptedVariantType).orElse(inState.typeName());
        if (step.verb() == StepVerb.CALL && step.target().isPresent()) {
            String rawRef = step.target().orElseThrow();
            PipelineDecl callee = blockAliasToQualifiedId.containsKey(rawRef) ? null : pipelinesByName.get(rawRef);
            if (callee != null) {
                String expectedCalleeIn = renderTypeRefName(callee.inputType());
                String actualIn = inState.typeName();
                if (!actualIn.equals(expectedCalleeIn) && !isVariantOfUnion(actualIn, expectedCalleeIn)) {
                    throw new TplDiagnosticException(step.span(),
                        "Step '" + stepName + "' calls pipeline '" + rawRef + "' expecting input '"
                            + expectedCalleeIn + "', but incoming flow type is '" + actualIn + "'");
                }
            }
        }
        if (step.verb() == StepVerb.RECURSE) {
            String expectedSelfIn = renderTypeRefName(enclosingPipeline.inputType());
            String actualIn = inState.typeName();
            if (!actualIn.equals(expectedSelfIn) && !isVariantOfUnion(actualIn, expectedSelfIn)) {
                throw new TplDiagnosticException(step.span(),
                    "Recursive step '" + stepName + "' in pipeline '" + enclosingPipeline.name()
                        + "' expects input '" + expectedSelfIn + "', but incoming flow type is '" + actualIn + "'");
            }
        }
        String outputTypeName = resolveStepOutputType(enclosingPipeline, step, inState.typeName(), expectedOutput);

        if (syntheticJoinTypes.contains(inputTypeName)
            && (step.verb() == StepVerb.COMMAND || step.verb() == StepVerb.CALL || step.verb() == StepVerb.RECURSE
                || step.modifiers().stream().anyMatch(AwaitModifier.class::isInstance))) {
            throw new TplDiagnosticException(step.span(),
                "Anonymous .par join record '" + inputTypeName
                    + "' cannot cross a durable, command, or external pipeline boundary at step '" + stepName
                    + "'; declare an explicit '-> TargetRecord' on .par or project it first");
        }

        String cardinality = cardinalityFor(step.verb());
        boolean outStreaming = applyStreamingShape(step.verb(), inState.streaming(), step.span());

        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", stepName);

        switch (step.verb()) {
            case MAP, TAP, FLAT_MAP, REDUCE, STREAM -> {
                String rawTarget = step.target().orElseThrow(() ->
                    new TplDiagnosticException(step.span(), "." + step.verb().name().toLowerCase(Locale.ROOT) + "(...) requires a target"));
                // If target looks like a Java class (PascalCase or dotted or imported), emit service:
                Optional<String> javaService = resolveOptionalServiceClass(rawTarget, step.span());
                javaService.ifPresent(svc -> map.put("service", svc));
            }
            case QUERY, QUERY_STREAM -> {
                map.put("kind", "query");
                populateConnectorOperation(step, map);
            }
            case COMMAND -> {
                map.put("kind", "command");
                populateCommandOperation(step, map);
            }
            case DYNAMIC -> {
                Map<String, Object> op = new LinkedHashMap<>();
                op.put("mode", "dynamic");
                ValueExpr fromVal = step.namedArgs().get("from");
                if (fromVal == null) {
                    throw new TplDiagnosticException(step.span(), ".dynamic(...) requires 'from = \"<step name>\"'");
                }
                op.put("from", lowerValue(fromVal));
                map.put("operation", op);
            }
            case CALL -> {
                String rawRef = step.target().orElseThrow(() ->
                    new TplDiagnosticException(step.span(), ".call(...) requires a pipeline or block name"));
                String resolvedRef = blockAliasToQualifiedId.getOrDefault(rawRef, rawRef);
                map.put("pipeline", resolvedRef);
            }
            case RECURSE -> map.put("pipeline", "self");
        }

        map.put("cardinality", cardinality);
        map.put("input", inputTypeName);
        if (acceptHint.isPresent()) {
            map.put("accepts", List.of(acceptHint.orElseThrow().acceptedVariantType()));
        }
        map.put("output", outputTypeName);

        // Emit java: { input, output } only when types have explicit java bindings (keeps Polyglot 100% class-free!)
        String javaIn = javaTypeByCanonicalName.get(effectiveJavaInputLogical);
        String javaOut = javaTypeByCanonicalName.get(outputTypeName);
        if (javaIn != null && javaOut != null) {
            Map<String, Object> javaMap = new LinkedHashMap<>();
            javaMap.put("input", javaIn);
            javaMap.put("output", javaOut);
            map.put("java", javaMap);
        }

        // Extra named args (e.g. config, callables, operator, etc.)
        for (var entry : step.namedArgs().entrySet()) {
            String key = entry.getKey();
            if (isHandledNamedArg(step.verb(), key)) {
                continue;
            }
            if (RESERVED_STEP_KEYS.contains(key)) {
                throw new TplDiagnosticException(entry.getValue().span(),
                    "Reserved step field '" + key + "' cannot be set as an extra named argument on step '" + stepName + "'");
            }
            map.put(key, lowerValue(entry.getValue()));
        }

        // Apply postfix modifiers
        for (StepModifier mod : step.modifiers()) {
            switch (mod) {
                case CaptureModifier cap -> map.put("capture", Map.of("keyFields", cap.keyFields()));
                case AwaitModifier aw -> map.put("await", lowerAwaitModifier(aw, outputTypeName));
                case AspectModifier asp -> {
                    if (!aspectsByName.containsKey(asp.aspectName())) {
                        throw new TplDiagnosticException(asp.span(),
                            "Unknown aspect '" + asp.aspectName() + "' (declare 'aspect " + asp.aspectName() + " = ...')");
                    }
                    aspectAttachments.add(new AspectAttachment(
                        asp.before(), asp.aspectName(), enclosingPipeline.name(), stepName, asp.span()));
                }
                case MapperModifier mm -> {
                    String resolved = resolveJavaSymbol(mm.mapperRef(), mm.span());
                    map.put(mm.inbound() ? "inboundMapper" : "outboundMapper", resolved);
                }
                case TerminalModifier ignored -> map.put("terminal", true);
            }
        }
        if (terminalExit && !(step.verb() == StepVerb.RECURSE && typesByName.get(outputTypeName) instanceof UnionDecl)) {
            map.put("terminal", true);
        }

        stepsOut.add(map);
        return new FlowState(outputTypeName, outStreaming);
    }

    private void populateConnectorOperation(StepStage step, Map<String, Object> map) {
        String using = step.connectorName()
            .or(() -> stringArg(step.namedArgs(), "using"))
            .orElseThrow(() -> new TplDiagnosticException(step.span(),
                ".query(...) requires a connector binding (e.g. .query(github.observe@1) or .query(using = \"llm.decide\", operation = \"decide\"))"));
        String op = step.operationName()
            .or(() -> stringArg(step.namedArgs(), "operation"))
            .or(() -> stringArg(step.namedArgs(), "op"))
            .orElseThrow(() -> new TplDiagnosticException(step.span(), ".query(...) requires an operation name"));
        int version = resolveOperationVersion(step);
        map.put("using", using);
        map.put("operation", op);
        map.put("operationVersion", version);
    }

    private void populateCommandOperation(StepStage step, Map<String, Object> map) {
        Optional<String> usingOpt = step.connectorName().or(() -> stringArg(step.namedArgs(), "using"));
        Optional<String> opOpt = step.operationName()
            .or(() -> stringArg(step.namedArgs(), "operation"))
            .or(() -> stringArg(step.namedArgs(), "op"));
        if (usingOpt.isPresent()) {
            map.put("using", usingOpt.orElseThrow());
            map.put("operation", opOpt.orElseThrow(() ->
                new TplDiagnosticException(step.span(), ".command(...) with a connector requires an operation name")));
            int version = resolveOperationVersion(step);
            map.put("operationVersion", version);
        } else if (opOpt.isPresent()) {
            // Native command shorthand (e.g. command: archive-invoice)
            map.put("command", opOpt.orElseThrow());
        } else {
            throw new TplDiagnosticException(step.span(), ".command(...) requires a connector operation or native command name");
        }
        ValueExpr idGen = step.namedArgs().getOrDefault("id", step.namedArgs().get("commandIdGenerator"));
        if (idGen != null) {
            map.put("commandIdGenerator", resolveJavaSymbol(asIdentOrString(idGen), idGen.span()));
        }
        ValueExpr dup = step.namedArgs().getOrDefault("duplicates", step.namedArgs().get("duplicatePolicy"));
        if (dup != null) {
            map.put("duplicatePolicy", normalizeDuplicatePolicy(asIdentOrString(dup), dup.span()));
        }
        ValueExpr policy = step.namedArgs().get("policy");
        if (policy != null) {
            map.put("policy", lowerValue(policy));
        }
    }

    private Map<String, Object> lowerAwaitModifier(AwaitModifier aw, String stepOutputTypeName) {
        Map<String, Object> out = new LinkedHashMap<>();
        String pendingTypeName = resolveAwaitPendingType(aw, stepOutputTypeName);
        for (var entry : aw.args().entrySet()) {
            String key = entry.getKey();
            ValueExpr val = entry.getValue();
            switch (key) {
                case "immediate", "operationOutput" -> {
                    if (val instanceof IdentVal id) {
                        Map<String, Object> opOut = new LinkedHashMap<>();
                        opOut.put("type", id.value());
                        String java = javaTypeByCanonicalName.get(id.value());
                        if (java != null) {
                            opOut.put("java", java);
                        }
                        out.put("operationOutput", opOut);
                    } else {
                        out.put("operationOutput", lowerValue(val));
                    }
                }
                case "timeout" -> out.put("timeout", lowerValue(val));
                case "idempotency" -> {
                    if (val instanceof ListVal list) {
                        out.put("idempotency", Map.of("fields", lowerValue(list)));
                    } else {
                        out.put("idempotency", lowerValue(val));
                    }
                }
                case "correlation" -> {
                    if (val instanceof IdentVal || val instanceof StringVal) {
                        out.put("correlation", Map.of("strategy", asIdentOrString(val)));
                    } else {
                        out.put("correlation", lowerValue(val));
                    }
                }
                case "transport", "via" -> out.put("transport", lowerAwaitTransport(val));
                case "callback" -> out.put("callback", lowerAwaitCallback(val));
                case "completion" -> out.put("completion", lowerAwaitCompletion(val, pendingTypeName, stepOutputTypeName));
                default -> out.put(key, lowerValue(val));
            }
        }
        return out;
    }

    private String resolveAwaitPendingType(AwaitModifier aw, String fallbackOutputType) {
        ValueExpr immediate = aw.args().getOrDefault("immediate", aw.args().get("operationOutput"));
        if (immediate instanceof IdentVal id) {
            return id.value();
        }
        if (immediate instanceof MapVal map && map.entries().get("type") != null) {
            return asIdentOrString(map.entries().get("type"));
        }
        return fallbackOutputType;
    }

    private Object lowerAwaitTransport(ValueExpr val) {
        if (val instanceof IdentVal id) {
            return Map.of("type", normalizeTransportName(id.value()));
        }
        if (val instanceof StringVal str) {
            return Map.of("type", str.value());
        }
        if (val instanceof CallVal call) {
            if (!call.positionalArgs().isEmpty()) {
                throw new TplDiagnosticException(call.span(),
                    "Await transport '" + call.callee()
                        + "(...)' does not accept positional arguments; use named arguments (e.g. "
                        + call.callee() + "(topic = \"...\"))");
            }
            Map<String, Object> transport = new LinkedHashMap<>();
            transport.put("type", normalizeTransportName(call.callee()));
            for (var e : call.namedArgs().entrySet()) {
                if ("group".equals(e.getKey())) {
                    transport.put("consumer", Map.of("group", lowerValue(e.getValue())));
                } else {
                    transport.put(e.getKey(), lowerValue(e.getValue()));
                }
            }
            return transport;
        }
        return lowerValue(val);
    }

    private Object lowerAwaitCallback(ValueExpr val) {
        if (val instanceof CallVal call) {
            if (!call.positionalArgs().isEmpty()) {
                throw new TplDiagnosticException(call.span(),
                    "Await callback '" + call.callee()
                        + "(...)' does not accept positional arguments; use named arguments");
            }
            Map<String, Object> cb = new LinkedHashMap<>();
            cb.put("name", call.callee());
            for (var e : call.namedArgs().entrySet()) {
                String k = e.getKey();
                if ("endpoint".equals(k) || "endpointResolver".equals(k)) {
                    cb.put("endpointResolver", resolveJavaSymbol(asIdentOrString(e.getValue()), e.getValue().span()));
                } else if ("auth".equals(k) || "authenticator".equals(k)) {
                    cb.put("authenticator", resolveJavaSymbol(asIdentOrString(e.getValue()), e.getValue().span()));
                } else {
                    cb.put(k, lowerValue(e.getValue()));
                }
            }
            return cb;
        }
        return lowerValue(val);
    }

    private Object lowerAwaitCompletion(ValueExpr val, String pendingTypeName, String stepOutputTypeName) {
        if (val instanceof PipeVal pipe) {
            Map<String, Object> comp = new LinkedHashMap<>();
            String answerTypeName = asIdentOrString(pipe.left());
            comp.put("type", answerTypeName);
            if (pipe.right() instanceof InlineProjectorVal proj) {
                TplExprTypeChecker checker = new TplExprTypeChecker(typesByName);
                Map<String, String> env = new LinkedHashMap<>();
                env.put(proj.pendingParam(), pendingTypeName);
                env.put(proj.answerParam(), answerTypeName);
                TplExprTypeChecker.TypedExpr checked = checker.check(
                    proj.body(), env, Optional.of(stepOutputTypeName));
                if (!checked.type().baseType().equals(stepOutputTypeName)) {
                    throw new TplDiagnosticException(proj.span(),
                        "Inline await completion projector produces '" + checked.type().baseType()
                            + "' but step expects '" + stepOutputTypeName + "'");
                }
                InlineAwaitProjectorContract contract = InlineAwaitProjectorContract.of(
                    proj.pendingParam(),
                    proj.answerParam(),
                    pendingTypeName,
                    answerTypeName,
                    stepOutputTypeName,
                    checked.expr());
                comp.put("inlineProjector", PureExprCanonicalizer.toMap(contract));
                return comp;
            }
            comp.put("projector", resolveJavaSymbol(asIdentOrString(pipe.right()), pipe.right().span()));
            return comp;
        }
        if (val instanceof MapVal map) {
            Map<String, Object> comp = new LinkedHashMap<>();
            for (var e : map.entries().entrySet()) {
                if ("projector".equals(e.getKey())) {
                    comp.put("projector", resolveJavaSymbol(asIdentOrString(e.getValue()), e.getValue().span()));
                } else {
                    comp.put(e.getKey(), lowerValue(e.getValue()));
                }
            }
            return comp;
        }
        return lowerValue(val);
    }

    // ---- Slice 2: Pure inline expression stages (ADR-0097) ----

    private FlowState lowerProjectStage(
        PipelineDecl enclosingPipeline,
        ProjectStage project,
        FlowState inState,
        Optional<UnionAcceptHint> acceptHint,
        Optional<String> expectedOutput,
        List<Map<String, Object>> stepsOut,
        Set<String> seenStepNames
    ) {
        String outputTypeName = project.explicitOutputType()
            .or(() -> expectedOutput)
            .orElseThrow(() -> new TplDiagnosticException(project.span(),
                "Cannot infer target record type for .project; specify '.project -> TargetRecord { ... }'"));
        String stepName = project.explicitName()
            .orElseGet(() -> uniqueAutoName("Project " + outputTypeName, seenStepNames));
        registerStepName(enclosingPipeline, stepName, project.span(), seenStepNames);

        String inputTypeName = acceptHint.map(UnionAcceptHint::unionTypeName).orElse(inState.typeName());
        String effectiveInputType = acceptHint.map(UnionAcceptHint::acceptedVariantType).orElse(inState.typeName());

        TplExprTypeChecker checker = new TplExprTypeChecker(typesByName);
        PureExpr body = checker.checkRecordProjection(
            outputTypeName, project.fields(), Map.of(project.inputParam(), effectiveInputType), project.span());
        InlineStepContract contract = InlineStepContract.of(
            InlineStepKind.PROJECT, project.inputParam(), effectiveInputType, outputTypeName, body, Optional.empty());

        stepsOut.add(buildInlineStepMap(enclosingPipeline.name(), stepName, inputTypeName, effectiveInputType, outputTypeName,
            acceptHint, contract, project.modifiers()));
        return new FlowState(outputTypeName, inState.streaming());
    }

    private FlowState lowerRouteStage(
        PipelineDecl enclosingPipeline,
        RouteStage route,
        FlowState inState,
        Optional<UnionAcceptHint> acceptHint,
        Optional<String> expectedOutput,
        List<Map<String, Object>> stepsOut,
        Set<String> seenStepNames
    ) {
        String outputTypeName = route.explicitOutputType()
            .or(() -> expectedOutput)
            .orElseThrow(() -> new TplDiagnosticException(route.span(),
                "Cannot infer target type for .route; specify '.route -> TargetUnion { ... }'"));
        String stepName = route.explicitName()
            .orElseGet(() -> uniqueAutoName("Route " + outputTypeName, seenStepNames));
        registerStepName(enclosingPipeline, stepName, route.span(), seenStepNames);

        String inputTypeName = acceptHint.map(UnionAcceptHint::unionTypeName).orElse(inState.typeName());
        String effectiveInputType = acceptHint.map(UnionAcceptHint::acceptedVariantType).orElse(inState.typeName());

        TplExprTypeChecker checker = new TplExprTypeChecker(typesByName);
        PureExpr body = checker.checkRoute(
            outputTypeName, route.branches(), route.otherwise(),
            Map.of(route.inputParam(), effectiveInputType), route.span());
        InlineStepContract contract = InlineStepContract.of(
            InlineStepKind.ROUTE, route.inputParam(), effectiveInputType, outputTypeName, body, Optional.empty());

        stepsOut.add(buildInlineStepMap(enclosingPipeline.name(), stepName, inputTypeName, effectiveInputType, outputTypeName,
            acceptHint, contract, route.modifiers()));
        return new FlowState(outputTypeName, inState.streaming());
    }

    private FlowState lowerGuardStage(
        PipelineDecl enclosingPipeline,
        GuardStage guard,
        FlowState inState,
        Optional<UnionAcceptHint> acceptHint,
        List<Map<String, Object>> stepsOut,
        Set<String> seenStepNames
    ) {
        String stepName = guard.explicitName()
            .orElseGet(() -> uniqueAutoName("Guard " + guard.rejectCode(), seenStepNames));
        registerStepName(enclosingPipeline, stepName, guard.span(), seenStepNames);

        String inputTypeName = acceptHint.map(UnionAcceptHint::unionTypeName).orElse(inState.typeName());
        String effectiveInputType = acceptHint.map(UnionAcceptHint::acceptedVariantType).orElse(inState.typeName());

        TplExprTypeChecker checker = new TplExprTypeChecker(typesByName);
        Map<String, String> env = Map.of(guard.inputParam(), effectiveInputType);
        TplExprTypeChecker.TypedExpr pred = checker.check(guard.predicate(), env, Optional.of("bool"));
        if (pred.type().mayBeAbsentOrNull() || pred.type().repeated() || !"bool".equals(pred.type().baseType())) {
            throw new TplDiagnosticException(guard.predicate().span(),
                ".guard predicate must evaluate to a non-optional bool, got '" + pred.type().baseType() + "'");
        }
        TplExprTypeChecker.TypedExpr reason = checker.check(guard.rejectReason(), env, Optional.of("string"));
        if (reason.type().mayBeAbsentOrNull() || reason.type().repeated() || !"string".equals(reason.type().baseType())) {
            throw new TplDiagnosticException(guard.rejectReason().span(),
                ".guard reject reason must evaluate to a non-optional string, got '" + reason.type().baseType() + "'");
        }
        InlineStepContract contract = InlineStepContract.of(
            InlineStepKind.GUARD,
            guard.inputParam(),
            effectiveInputType,
            effectiveInputType,
            pred.expr(),
            Optional.of(new InlineRejectSpec(guard.rejectCode(), reason.expr())));

        stepsOut.add(buildInlineStepMap(enclosingPipeline.name(), stepName, inputTypeName, effectiveInputType, effectiveInputType,
            acceptHint, contract, guard.modifiers()));
        return new FlowState(effectiveInputType, inState.streaming());
    }

    private Map<String, Object> buildInlineStepMap(
        String pipelineName,
        String stepName,
        String inputTypeName,
        String effectiveJavaInputLogical,
        String outputTypeName,
        Optional<UnionAcceptHint> acceptHint,
        InlineStepContract contract,
        List<StepModifier> modifiers
    ) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", stepName);
        map.put("kind", "expression");
        map.put("cardinality", "ONE_TO_ONE");
        map.put("input", inputTypeName);
        if (acceptHint.isPresent()) {
            map.put("accepts", List.of(acceptHint.orElseThrow().acceptedVariantType()));
        }
        map.put("output", outputTypeName);
        String javaIn = javaTypeByCanonicalName.get(effectiveJavaInputLogical);
        String javaOut = javaTypeByCanonicalName.get(outputTypeName);
        if (javaIn != null && javaOut != null) {
            Map<String, Object> javaMap = new LinkedHashMap<>();
            javaMap.put("input", javaIn);
            javaMap.put("output", javaOut);
            map.put("java", javaMap);
        }
        map.put("inlineExpression", PureExprCanonicalizer.toMap(contract));
        applyCommonModifiers(pipelineName, stepName, outputTypeName, map, modifiers);
        return map;
    }

    // ---- Slice 3: Structured single-engine parallel fork-join (.par, ADR-0098) ----

    private FlowState lowerParallelStage(
        PipelineDecl enclosingPipeline,
        ParallelStage par,
        FlowState inState,
        Optional<UnionAcceptHint> acceptHint,
        Optional<String> expectedOutput,
        List<Map<String, Object>> stepsOut,
        Set<String> seenStepNames
    ) {
        if (inState.streaming()) {
            throw new TplDiagnosticException(par.span(),
                ".par requires a unary (ONE_TO_ONE) input item, not a streaming Multi");
        }
        if (par.arms().size() < 2) {
            throw new TplDiagnosticException(par.span(),
                ".par fork-join requires at least 2 uniquely named arms (found " + par.arms().size() + ")");
        }
        for (StepModifier mod : par.modifiers()) {
            if (mod instanceof AwaitModifier) {
                throw new TplDiagnosticException(mod.span(),
                    ".await(...) cannot be attached directly to a .par fork-join stage in v1");
            }
        }

        String stepName = par.explicitName()
            .orElseGet(() -> uniqueAutoName(
                par.explicitOutputType().map(t -> "Parallel " + t).orElse("Parallel Join"), seenStepNames));
        registerStepName(enclosingPipeline, stepName, par.span(), seenStepNames);

        String inputTypeName = acceptHint.map(UnionAcceptHint::unionTypeName).orElse(inState.typeName());
        String armInputType = acceptHint.map(UnionAcceptHint::acceptedVariantType).orElse(inState.typeName());
        String parentStepId = toKebabCase(stepName);

        Set<String> armNames = new LinkedHashSet<>();
        List<ParallelArmContract> loweredArms = new ArrayList<>(par.arms().size());
        Map<String, String> armOutputTypes = new LinkedHashMap<>();

        // If an explicit target join record is declared, we can supply per-arm expected output types from its fields!
        Map<String, String> declaredJoinFieldTypes = new LinkedHashMap<>();
        if (par.explicitOutputType().isPresent()) {
            String explicitJoin = par.explicitOutputType().orElseThrow();
            TypeDecl decl = typesByName.get(explicitJoin);
            if (!(decl instanceof RecordDecl record)) {
                throw new TplDiagnosticException(par.span(),
                    ".par join target '" + explicitJoin + "' must be a declared canonical record");
            }
            for (FieldDecl f : record.fields()) {
                declaredJoinFieldTypes.put(f.name(), renderTypeRefName(f.type()));
            }
        }

        for (ParallelArm arm : par.arms()) {
            if (!armNames.add(arm.armName())) {
                throw new TplDiagnosticException(arm.span(),
                    "Duplicate arm name '" + arm.armName() + "' in .par step '" + stepName + "'");
            }
            validateParallelArmSafety(arm.armName(), arm.flow(), new LinkedHashSet<>());

            List<Map<String, Object>> armSteps = new ArrayList<>();
            List<Map<String, Object>> armDeferred = new ArrayList<>();
            Set<String> armSeenNames = new LinkedHashSet<>();
            Optional<String> armExpectedOut = Optional.ofNullable(declaredJoinFieldTypes.get(arm.armName()));

            FlowState armEnd = lowerFlow(
                enclosingPipeline,
                arm.flow(),
                new FlowState(armInputType, false),
                Optional.empty(),
                armExpectedOut,
                armSteps,
                armDeferred,
                armSeenNames,
                false);

            if (armEnd == null || armEnd.streaming()) {
                throw new TplDiagnosticException(arm.span(),
                    "Parallel arm '" + arm.armName() + "' must emit a single unary (ONE_TO_ONE) value");
            }
            if (armSteps.isEmpty() || !armDeferred.isEmpty()) {
                throw new TplDiagnosticException(arm.span(),
                    "Parallel arm '" + arm.armName() + "' must produce at least one unary step without tail recursion");
            }

            String armStepId = parentStepId + ".par." + arm.armName();
            loweredArms.add(new ParallelArmContract(
                arm.armName(), armStepId, armInputType, armEnd.typeName(), armSteps));
            armOutputTypes.put(arm.armName(), armEnd.typeName());
        }

        String joinTypeName;
        boolean syntheticJoin;
        if (par.explicitOutputType().isPresent()) {
            joinTypeName = par.explicitOutputType().orElseThrow();
            syntheticJoin = false;
            validateExplicitJoinRecord(joinTypeName, armOutputTypes, par.span());
        } else {
            joinTypeName = synthesizeLocalJoinRecord(enclosingPipeline.name(), stepName, armOutputTypes, par.span());
            syntheticJoin = true;
            syntheticJoinTypes.add(joinTypeName);
        }

        ParallelForkJoinContract contract = ParallelForkJoinContract.of(
            stepName, armInputType, joinTypeName, syntheticJoin, loweredArms);

        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", stepName);
        map.put("kind", "parallel");
        map.put("cardinality", "ONE_TO_ONE");
        map.put("input", inputTypeName);
        if (acceptHint.isPresent()) {
            map.put("accepts", List.of(acceptHint.orElseThrow().acceptedVariantType()));
        }
        map.put("output", joinTypeName);
        map.put("parallel", ParallelContractCodec.toMap(contract));
        applyCommonModifiers(enclosingPipeline.name(), stepName, joinTypeName, map, par.modifiers());

        stepsOut.add(map);
        return new FlowState(joinTypeName, false);
    }

    private void validateParallelArmSafety(String armName, FlowChain flow, Set<String> visitedPipelines) {
        for (Stage stage : flow.stages()) {
            switch (stage) {
                case ParallelStage nested -> throw new TplDiagnosticException(nested.span(),
                    "Nested .par inside parallel arm '" + armName + "' is not supported in v1");
                case ProjectStage p -> rejectAwaitOnModifiers(armName, p.modifiers());
                case RouteStage r -> rejectAwaitOnModifiers(armName, r.modifiers());
                case GuardStage g -> rejectAwaitOnModifiers(armName, g.modifiers());
                case MatchStage m -> {
                    for (MatchArm ma : m.arms()) {
                        if (ma.body() instanceof TerminalArm) {
                            throw new TplDiagnosticException(ma.span(),
                                "Terminal early-exit arm inside parallel arm '" + armName + "' is prohibited");
                        }
                        if (ma.body() instanceof FlowArm fa) {
                            validateParallelArmSafety(armName, fa.flow(), visitedPipelines);
                        }
                    }
                }
                case StepStage step -> {
                    rejectAwaitOnModifiers(armName, step.modifiers());
                    switch (step.verb()) {
                        case COMMAND -> throw new TplDiagnosticException(step.span(),
                            "Side-effecting .command(...) is prohibited inside .par arm '" + armName
                                + "'; move commands after the fork-join barrier");
                        case FLAT_MAP, REDUCE, STREAM, QUERY_STREAM -> throw new TplDiagnosticException(step.span(),
                            "Streaming combinator '." + step.verb().name().toLowerCase(Locale.ROOT)
                                + "(...)' is prohibited inside .par arm '" + armName + "'; .par arms must be unary (ONE_TO_ONE)");
                        case RECURSE -> throw new TplDiagnosticException(step.span(),
                            ".recurse(...) is prohibited inside .par arm '" + armName + "'");
                        case DYNAMIC -> throw new TplDiagnosticException(step.span(),
                            ".dynamic(...) is prohibited inside .par arm '" + armName
                                + "' because it may invoke side-effecting commands");
                        case CALL -> {
                            String target = step.target().orElse("");
                            PipelineDecl localPipe = pipelinesByName.get(target);
                            if (localPipe == null) {
                                throw new TplDiagnosticException(step.span(),
                                    "Opaque external block .call(" + target + ") is prohibited inside .par arm '" + armName
                                        + "' in v1; call only locally verified pure/Query pipelines");
                            }
                            if (visitedPipelines.add(target)) {
                                validateParallelArmSafety(armName + " -> " + target, localPipe.flow(), visitedPipelines);
                            }
                        }
                        case MAP, TAP, QUERY -> {
                            // Allowed pure/Query unary operations inside .par
                        }
                    }
                }
            }
        }
    }

    private void rejectAwaitOnModifiers(String armName, List<StepModifier> modifiers) {
        for (StepModifier mod : modifiers) {
            if (mod instanceof AwaitModifier) {
                throw new TplDiagnosticException(mod.span(),
                    ".await(...) is prohibited inside .par arm '" + armName
                        + "'; durable suspension cannot execute inside a single-engine fork-join arm");
            }
        }
    }

    private void validateExplicitJoinRecord(String joinTypeName, Map<String, String> armOutputTypes, SourceSpan span) {
        RecordDecl record = (RecordDecl) typesByName.get(joinTypeName);
        Map<String, FieldDecl> fieldsByName = new LinkedHashMap<>();
        for (FieldDecl f : record.fields()) {
            fieldsByName.put(f.name(), f);
        }
        for (var entry : armOutputTypes.entrySet()) {
            FieldDecl field = fieldsByName.get(entry.getKey());
            if (field == null) {
                throw new TplDiagnosticException(span,
                    ".par join record '" + joinTypeName + "' is missing field '" + entry.getKey()
                        + "' for parallel arm '" + entry.getKey() + "'");
            }
            String expectedFieldType = renderTypeRefName(field.type());
            if (!expectedFieldType.equals(entry.getValue())) {
                throw new TplDiagnosticException(span,
                    ".par arm '" + entry.getKey() + "' emits '" + entry.getValue()
                        + "' but join record '" + joinTypeName + "." + field.name() + "' declares '" + expectedFieldType + "'");
            }
        }
        for (FieldDecl field : record.fields()) {
            if (!armOutputTypes.containsKey(field.name()) && !field.optionalPresence() && !field.type().repeated()) {
                throw new TplDiagnosticException(span,
                    ".par join record '" + joinTypeName + "' requires field '" + field.name()
                        + "' which has no matching arm in .par");
            }
        }
    }

    private String synthesizeLocalJoinRecord(
        String pipelineName,
        String stepName,
        Map<String, String> armOutputTypes,
        SourceSpan span
    ) {
        String candidate = toPascalIdent(pipelineName) + "_" + toPascalIdent(stepName) + "_Join";
        String uniqueName = candidate;
        int suffix = 2;
        while (typesByName.containsKey(uniqueName)) {
            uniqueName = candidate + suffix++;
        }
        List<FieldDecl> fields = new ArrayList<>(armOutputTypes.size());
        List<Object> loweredFields = new ArrayList<>(armOutputTypes.size());
        for (var entry : armOutputTypes.entrySet()) {
            TypeRef ref = new TypeRef(entry.getValue(), false, false, Optional.empty(), Optional.empty(), false, span);
            fields.add(new FieldDecl(entry.getKey(), false, ref, Map.of(), span));
            loweredFields.add(List.of(entry.getKey(), entry.getValue()));
        }
        RecordDecl syntheticRecord = new RecordDecl(uniqueName, fields, Optional.empty(), List.of(), span);
        typesByName.put(uniqueName, syntheticRecord);
        loweredTypes.put(uniqueName, Map.of("fields", loweredFields));
        return uniqueName;
    }

    private void applyCommonModifiers(
        String pipelineName,
        String stepName,
        String outputTypeName,
        Map<String, Object> map,
        List<StepModifier> modifiers
    ) {
        for (StepModifier mod : modifiers) {
            switch (mod) {
                case CaptureModifier cap -> map.put("capture", Map.of("keyFields", cap.keyFields()));
                case AwaitModifier aw -> map.put("await", lowerAwaitModifier(aw, outputTypeName));
                case AspectModifier asp -> {
                    if (!aspectsByName.containsKey(asp.aspectName())) {
                        throw new TplDiagnosticException(asp.span(),
                            "Unknown aspect '" + asp.aspectName() + "' (declare 'aspect " + asp.aspectName() + " = ...')");
                    }
                    aspectAttachments.add(new AspectAttachment(
                        asp.before(), asp.aspectName(), pipelineName, stepName, asp.span()));
                }
                case MapperModifier mm -> {
                    String resolved = resolveJavaSymbol(mm.mapperRef(), mm.span());
                    map.put(mm.inbound() ? "inboundMapper" : "outboundMapper", resolved);
                }
                case TerminalModifier ignored -> map.put("terminal", true);
            }
        }
    }

    private void registerStepName(PipelineDecl enclosingPipeline, String stepName, SourceSpan span, Set<String> seenStepNames) {
        if (!seenStepNames.add(stepName)) {
            throw new TplDiagnosticException(span,
                "Duplicate step name '" + stepName + "' in pipeline '" + enclosingPipeline.name()
                    + "'; add an explicit 'as \"...\"' display name to disambiguate");
        }
        spans.step(enclosingPipeline.name(), stepName, span);
        loweredSteps.add(new PipelineStepRecord(
            enclosingPipeline.name(), stepName, TplNaming.normalizeStepToken(stepName)));
    }

    private String uniqueAutoName(String base, Set<String> seenStepNames) {
        if (!seenStepNames.contains(base)) {
            return base;
        }
        while (true) {
            inlineStepCounter++;
            String candidate = base + " " + inlineStepCounter;
            if (!seenStepNames.contains(candidate)) {
                return candidate;
            }
        }
    }

    private static String toPascalIdent(String raw) {
        String[] parts = raw.replaceAll("([a-z0-9])([A-Z])", "$1 $2").split("[^A-Za-z0-9]+");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (!p.isEmpty()) {
                sb.append(Character.toUpperCase(p.charAt(0))).append(p.substring(1));
            }
        }
        return sb.isEmpty() ? "Anonymous" : sb.toString();
    }

    private static String toKebabCase(String raw) {
        String[] parts = raw.replaceAll("([a-z0-9])([A-Z])", "$1 $2").split("[^A-Za-z0-9]+");
        List<String> words = new ArrayList<>();
        for (String p : parts) {
            if (!p.isEmpty()) {
                words.add(p.toLowerCase(Locale.ROOT));
            }
        }
        return words.isEmpty() ? "step" : String.join("-", words);
    }

    private FlowState lowerMatchStage(
        PipelineDecl enclosingPipeline,
        MatchStage match,
        FlowState inState,
        Optional<String> expectedOutput,
        List<Map<String, Object>> stepsOut,
        List<Map<String, Object>> deferredTailRecurses,
        Set<String> seenStepNames
    ) {
        TypeDecl inputDecl = typesByName.get(inState.typeName());
        if (!(inputDecl instanceof UnionDecl union)) {
            throw new TplDiagnosticException(match.span(),
                ".match requires a declared union input, but current flow type is '" + inState.typeName() + "'");
        }

        Map<String, UnionVariantDecl> variantsByDisc = new LinkedHashMap<>();
        for (UnionVariantDecl v : union.variants()) {
            variantsByDisc.put(v.discriminator(), v);
        }

        Set<String> covered = new LinkedHashSet<>();
        boolean hasBypassOrTerminalPassThrough = match.arms().stream()
            .anyMatch(a -> a.body() instanceof BypassArm || (a.body() instanceof TerminalArm t && t.flow().isEmpty()));

        Optional<String> targetUnionOpt = match.explicitTargetUnion()
            .or(() -> expectedOutput.filter(this::isUnionType));

        Set<String> armOutputTypes = new LinkedHashSet<>();
        Boolean convergedStreaming = null;

        for (MatchArm arm : match.arms()) {
            UnionVariantDecl variant = variantsByDisc.get(arm.variantName());
            if (variant == null) {
                throw new TplDiagnosticException(arm.span(),
                    "Unknown variant '" + arm.variantName() + "' for union '" + union.name()
                        + "' (declared variants: " + String.join(", ", variantsByDisc.keySet()) + ")");
            }
            if (!covered.add(arm.variantName())) {
                throw new TplDiagnosticException(arm.span(),
                    "Duplicate match arm for variant '" + arm.variantName() + "' of union '" + union.name() + "'");
            }
            String variantPayloadType = renderTypeRefName(variant.payloadType());
            Optional<UnionAcceptHint> hint = hasBypassOrTerminalPassThrough
                ? Optional.of(new UnionAcceptHint(union.name(), variantPayloadType))
                : Optional.empty();

            switch (arm.body()) {
                case BypassArm ignored -> {
                    armOutputTypes.add(variantPayloadType);
                    convergedStreaming = mergeStreaming(convergedStreaming, inState.streaming(), arm.span());
                }
                case TerminalArm term -> {
                    String enclosingOutput = renderTypeRefName(enclosingPipeline.outputType());
                    if (term.flow().isPresent()) {
                        FlowChain termFlow = term.flow().orElseThrow();
                        boolean singleRecurse = termFlow.stages().size() == 1
                            && termFlow.stages().get(0) instanceof StepStage ss
                            && ss.verb() == StepVerb.RECURSE;
                        Optional<UnionAcceptHint> termHint = singleRecurse
                            ? Optional.of(new UnionAcceptHint(union.name(), variantPayloadType))
                            : hint;
                        FlowState termEnd = lowerFlow(
                            enclosingPipeline,
                            termFlow,
                            new FlowState(variantPayloadType, inState.streaming()),
                            termHint,
                            Optional.of(enclosingOutput),
                            stepsOut,
                            deferredTailRecurses,
                            seenStepNames,
                            true);
                        if (termEnd != null
                            && !termEnd.typeName().equals(enclosingOutput)
                            && !isVariantOfUnion(termEnd.typeName(), enclosingOutput)) {
                            throw new TplDiagnosticException(arm.span(),
                                "Terminal match arm '" + arm.variantName() + "' produces '" + termEnd.typeName()
                                    + "', which does not match enclosing pipeline '" + enclosingPipeline.name()
                                    + "' output '" + enclosingOutput + "'");
                        }
                    } else if (!variantPayloadType.equals(enclosingOutput)
                        && !isVariantOfUnion(variantPayloadType, enclosingOutput)) {
                        throw new TplDiagnosticException(arm.span(),
                            "Terminal pass-through arm '" + arm.variantName() + "' yields '" + variantPayloadType
                                + "', which does not match enclosing pipeline '" + enclosingPipeline.name()
                                + "' output '" + enclosingOutput + "'");
                    }
                    // Terminal arm exits enclosing pipeline; does not contribute to post-match convergence
                }
                case FlowArm flowArm -> {
                    Optional<String> armExpected = targetUnionOpt.isPresent() ? Optional.empty() : expectedOutput;
                    FlowState armEnd = lowerFlow(
                        enclosingPipeline,
                        flowArm.flow(),
                        new FlowState(variantPayloadType, inState.streaming()),
                        hint,
                        armExpected,
                        stepsOut,
                        deferredTailRecurses,
                        seenStepNames,
                        false);
                    if (armEnd != null) {
                        armOutputTypes.add(armEnd.typeName());
                        convergedStreaming = mergeStreaming(convergedStreaming, armEnd.streaming(), arm.span());
                    }
                }
            }
        }

        // Exhaustiveness check
        List<String> missing = new ArrayList<>();
        for (String disc : variantsByDisc.keySet()) {
            if (!covered.contains(disc)) {
                missing.add(disc);
            }
        }
        if (!missing.isEmpty()) {
            throw new TplDiagnosticException(match.span(),
                "Non-exhaustive .match on union '" + union.name() + "'; missing variant(s): "
                    + String.join(", ", missing));
        }

        if (armOutputTypes.isEmpty()) {
            // Every arm was terminal
            return new FlowState(renderTypeRefName(enclosingPipeline.outputType()), inState.streaming());
        }

        boolean outStreaming = convergedStreaming != null ? convergedStreaming : inState.streaming();
        if (armOutputTypes.size() == 1) {
            String singleType = armOutputTypes.iterator().next();
            if (match.explicitTargetUnion().isPresent()) {
                String targetUnion = match.explicitTargetUnion().orElseThrow();
                validateAllFitUnion(match.span(), armOutputTypes, targetUnion);
                return new FlowState(targetUnion, outStreaming);
            }
            return new FlowState(singleType, outStreaming);
        }

        // Heterogeneous arm outputs: require explicit or inferred target union!
        if (targetUnionOpt.isPresent()) {
            String targetUnion = targetUnionOpt.orElseThrow();
            validateAllFitUnion(match.span(), armOutputTypes, targetUnion);
            return new FlowState(targetUnion, outStreaming);
        }

        throw new TplDiagnosticException(match.span(),
            "Heterogeneous .match arm output types " + armOutputTypes
                + " require an explicit target union (e.g. '.match -> TargetUnion { ... }') so wire identity stays explicit");
    }

    private void validateAllFitUnion(SourceSpan span, Set<String> armTypes, String targetUnionName) {
        TypeDecl targetDecl = typesByName.get(targetUnionName);
        if (!(targetDecl instanceof UnionDecl union)) {
            throw new TplDiagnosticException(span,
                "Target convergence type '" + targetUnionName + "' is not a declared union");
        }
        Set<String> allowedPayloads = new LinkedHashSet<>();
        for (UnionVariantDecl v : union.variants()) {
            allowedPayloads.add(renderTypeRefName(v.payloadType()));
        }
        for (String armType : armTypes) {
            if (!armType.equals(targetUnionName) && !allowedPayloads.contains(armType)) {
                throw new TplDiagnosticException(span,
                    "Match arm produces '" + armType + "', which is not a variant payload of target union '"
                        + targetUnionName + "' (variants: " + allowedPayloads + ")");
            }
        }
    }

    private boolean isUnionType(String typeName) {
        return typesByName.get(typeName) instanceof UnionDecl;
    }

    private boolean isVariantOfUnion(String candidateType, String possibleUnionName) {
        if (!(typesByName.get(possibleUnionName) instanceof UnionDecl union)) {
            return false;
        }
        for (UnionVariantDecl v : union.variants()) {
            if (renderTypeRefName(v.payloadType()).equals(candidateType)) {
                return true;
            }
        }
        return false;
    }

    private boolean mergeStreaming(Boolean existing, boolean next, SourceSpan span) {
        if (existing == null) {
            return next;
        }
        if (existing != next) {
            throw new TplDiagnosticException(span,
                "Match arms cannot mix Uni and Multi stream shapes (saw both streaming and non-streaming arms)");
        }
        return existing;
    }

    private String resolveStepName(StepStage step) {
        if (step.explicitName().isPresent()) {
            return step.explicitName().orElseThrow();
        }
        return switch (step.verb()) {
            case QUERY, QUERY_STREAM, COMMAND -> {
                String conn = step.connectorName().or(() -> stringArg(step.namedArgs(), "using")).orElse("command");
                String op = step.operationName()
                    .or(() -> stringArg(step.namedArgs(), "operation"))
                    .or(() -> stringArg(step.namedArgs(), "op"))
                    .orElse("execute");
                yield TplNaming.deriveOperationStepName(conn, op);
            }
            case DYNAMIC -> {
                String from = stringArg(step.namedArgs(), "from").orElse("dynamic");
                yield "Invoke " + from;
            }
            case RECURSE -> "Recurse";
            case MAP, TAP, FLAT_MAP, REDUCE, STREAM, CALL -> TplNaming.deriveStepName(
                step.target().orElseThrow(() -> new TplDiagnosticException(step.span(), "Step requires a target")));
        };
    }

    private String resolveStepOutputType(
        PipelineDecl enclosingPipeline,
        StepStage step,
        String currentInputType,
        Optional<String> expectedOutput
    ) {
        if (step.verb() == StepVerb.TAP) {
            if (step.explicitOutputType().isPresent()) {
                String explicit = renderTypeRefName(step.explicitOutputType().orElseThrow());
                if (!explicit.equals(currentInputType)) {
                    throw new TplDiagnosticException(step.span(),
                        ".tap step '" + resolveStepName(step) + "' must preserve input type '"
                            + currentInputType + "' and cannot declare output '-> " + explicit + "'");
                }
            }
            return currentInputType;
        }
        if (step.verb() == StepVerb.RECURSE) {
            String enclosingOut = renderTypeRefName(enclosingPipeline.outputType());
            if (step.explicitOutputType().isPresent()) {
                String explicit = renderTypeRefName(step.explicitOutputType().orElseThrow());
                if (!explicit.equals(enclosingOut)) {
                    throw new TplDiagnosticException(step.span(),
                        ".recurse() returns '" + enclosingOut
                            + "', which contradicts explicit output annotation '-> " + explicit + "'");
                }
            }
            return enclosingOut;
        }
        if (step.verb() == StepVerb.CALL && step.target().isPresent()) {
            String rawRef = step.target().orElseThrow();
            PipelineDecl targetPipe = blockAliasToQualifiedId.containsKey(rawRef) ? null : pipelinesByName.get(rawRef);
            if (targetPipe != null) {
                String calleeOut = renderTypeRefName(targetPipe.outputType());
                if (step.explicitOutputType().isPresent()) {
                    String explicit = renderTypeRefName(step.explicitOutputType().orElseThrow());
                    if (!explicit.equals(calleeOut)) {
                        throw new TplDiagnosticException(step.span(),
                            ".call(" + rawRef + ") returns '" + calleeOut
                                + "', which contradicts explicit output annotation '-> " + explicit + "'");
                    }
                }
                return calleeOut;
            }
        }
        if (step.explicitOutputType().isPresent()) {
            return renderTypeRefName(step.explicitOutputType().orElseThrow());
        }
        if (expectedOutput.isPresent()) {
            return expectedOutput.orElseThrow();
        }
        throw new TplDiagnosticException(step.span(),
            "Cannot infer output type for step '" + resolveStepName(step)
                + "'; specify '-> OutputType' explicitly");
    }

    private String cardinalityFor(StepVerb verb) {
        return switch (verb) {
            case MAP, QUERY, COMMAND, DYNAMIC, CALL, RECURSE -> "ONE_TO_ONE";
            case TAP -> "SIDE_EFFECT";
            case FLAT_MAP, QUERY_STREAM -> "ONE_TO_MANY";
            case REDUCE -> "MANY_TO_ONE";
            case STREAM -> "MANY_TO_MANY";
        };
    }

    private boolean applyStreamingShape(StepVerb verb, boolean currentStreaming, SourceSpan span) {
        return switch (verb) {
            case FLAT_MAP, QUERY_STREAM -> true;
            case REDUCE -> false;
            case STREAM -> true;
            default -> currentStreaming;
        };
    }

    private Map<String, Object> lowerAspects() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Set<String>> afterSteps = new LinkedHashMap<>();
        Map<String, Set<String>> beforeSteps = new LinkedHashMap<>();

        for (AspectAttachment att : aspectAttachments) {
            String attToken = TplNaming.normalizeStepToken(att.stepName());
            for (PipelineStepRecord candidate : loweredSteps) {
                if (candidate.pipelineName().equals(att.pipelineName())
                    || !candidate.normalizedToken().equals(attToken)) {
                    continue;
                }
                boolean alsoAttached = aspectAttachments.stream().anyMatch(other ->
                    other.before() == att.before()
                        && other.aspectName().equals(att.aspectName())
                        && other.pipelineName().equals(candidate.pipelineName())
                        && TplNaming.normalizeStepToken(other.stepName()).equals(attToken));
                if (!alsoAttached) {
                    throw new TplDiagnosticException(att.span(),
                        "Inline aspect '." + (att.before() ? "before" : "after") + "(" + att.aspectName()
                            + ")' on step '" + att.stepName() + "' in pipeline '" + att.pipelineName()
                            + "' would also match step '" + candidate.stepName() + "' in pipeline '"
                            + candidate.pipelineName()
                            + "' because v3 aspect targetSteps are matched globally by step name; "
                            + "give one of the steps a distinct 'as \"...\"' name");
                }
            }
            if (att.before()) {
                beforeSteps.computeIfAbsent(att.aspectName(), k -> new LinkedHashSet<>()).add(att.stepName());
            } else {
                afterSteps.computeIfAbsent(att.aspectName(), k -> new LinkedHashSet<>()).add(att.stepName());
            }
        }

        for (AspectDecl decl : program.aspects()) {
            Set<String> after = afterSteps.getOrDefault(decl.name(), Set.of());
            Set<String> before = beforeSteps.getOrDefault(decl.name(), Set.of());
            if (!after.isEmpty() && !before.isEmpty()) {
                throw new TplDiagnosticException(decl.span(),
                    "Aspect '" + decl.name() + "' cannot be attached both .before and .after in the same aspect declaration");
            }
            Map<String, Object> aspect = new LinkedHashMap<>();
            aspect.put("enabled", true);
            aspect.put("scope", "STEPS");
            aspect.put("position", !before.isEmpty() ? "BEFORE_STEP" : "AFTER_STEP");
            Map<String, Object> cfg = new LinkedHashMap<>(lowerValueMap(decl.config()));
            List<String> targets = List.copyOf(!before.isEmpty() ? before : after);
            if (!targets.isEmpty()) {
                cfg.put("targetSteps", targets);
            }
            cfg.put("pluginImplementationClass", resolveJavaSymbol(decl.implementationClass(), decl.span()));
            aspect.put("config", cfg);
            out.put(decl.name(), aspect);
        }
        return out;
    }

    private Optional<String> resolveOptionalServiceClass(String rawTarget, SourceSpan span) {
        if (rawTarget.contains(".")) {
            return Optional.of(rawTarget);
        }
        if (explicitJavaImports.containsKey(rawTarget)) {
            return Optional.of(explicitJavaImports.get(rawTarget));
        }
        if (!rawTarget.isEmpty() && Character.isUpperCase(rawTarget.charAt(0))) {
            // Java service class referenced by simple name via wildcard import or module package
            return Optional.of(resolveJavaSymbol(rawTarget, span));
        }
        // Lowercase camelCase identifier => class-free polyglot handler symbol (ADR-0092)
        return Optional.empty();
    }

    private String resolveJavaSymbol(String symbol, SourceSpan span) {
        if (symbol.contains(".")) {
            return symbol;
        }
        String explicit = explicitJavaImports.get(symbol);
        if (explicit != null) {
            return explicit;
        }
        if (wildcardJavaPackages.size() == 1) {
            return wildcardJavaPackages.get(0) + "." + symbol;
        }
        if (wildcardJavaPackages.size() > 1) {
            throw new TplDiagnosticException(span,
                "Ambiguous Java class '" + symbol + "' across multiple wildcard imports " + wildcardJavaPackages
                    + "; add an explicit 'import java <pkg>." + symbol + "' or use its fully-qualified name");
        }
        if (program.modulePackage().isPresent()) {
            return program.modulePackage().orElseThrow() + "." + symbol;
        }
        return symbol;
    }

    private static boolean isHandledNamedArg(StepVerb verb, String key) {
        return switch (verb) {
            case QUERY, QUERY_STREAM -> Set.of("using", "operation", "op", "operationVersion", "version").contains(key);
            case COMMAND -> Set.of(
                "using", "operation", "op", "operationVersion", "version",
                "id", "commandIdGenerator", "duplicates", "duplicatePolicy", "policy").contains(key);
            case DYNAMIC -> "from".equals(key);
            default -> false;
        };
    }

    private static Optional<String> stringArg(Map<String, ValueExpr> args, String key) {
        ValueExpr v = args.get(key);
        if (v == null) {
            return Optional.empty();
        }
        return Optional.of(asIdentOrString(v));
    }

    private static int resolveOperationVersion(StepStage step) {
        Optional<Integer> explicitOpVersion = positiveIntArg(step.namedArgs(), "operationVersion");
        Optional<Integer> explicitVersion = positiveIntArg(step.namedArgs(), "version");
        if (step.operationVersion().isPresent()) {
            int version = step.operationVersion().orElseThrow();
            if (version < 1) {
                throw new TplDiagnosticException(step.span(),
                    "Operation version must be a positive integer, got " + version);
            }
            if (explicitOpVersion.isPresent() && explicitOpVersion.orElseThrow() != version) {
                throw new TplDiagnosticException(step.namedArgs().get("operationVersion").span(),
                    "Conflicting operation version: '@" + version + "' vs operationVersion = "
                        + explicitOpVersion.orElseThrow());
            }
            if (explicitVersion.isPresent() && explicitVersion.orElseThrow() != version) {
                throw new TplDiagnosticException(step.namedArgs().get("version").span(),
                    "Conflicting operation version: '@" + version + "' vs version = "
                        + explicitVersion.orElseThrow());
            }
            return version;
        }
        if (explicitOpVersion.isPresent() && explicitVersion.isPresent()
            && !explicitOpVersion.orElseThrow().equals(explicitVersion.orElseThrow())) {
            throw new TplDiagnosticException(step.namedArgs().get("version").span(),
                "Conflicting operation version: operationVersion = " + explicitOpVersion.orElseThrow()
                    + " vs version = " + explicitVersion.orElseThrow());
        }
        if (explicitOpVersion.isPresent()) {
            return explicitOpVersion.orElseThrow();
        }
        return explicitVersion.orElse(1);
    }

    private static Optional<Integer> positiveIntArg(Map<String, ValueExpr> args, String key) {
        ValueExpr v = args.get(key);
        if (v == null) {
            return Optional.empty();
        }
        if (!(v instanceof IntVal iv)) {
            throw new TplDiagnosticException(v.span(),
                "Expected positive integer for '" + key + "'");
        }
        if (iv.value() < 1L || iv.value() > Integer.MAX_VALUE) {
            throw new TplDiagnosticException(v.span(),
                "Value " + iv.value() + " for '" + key + "' is out of valid positive 32-bit integer range");
        }
        return Optional.of((int) iv.value());
    }

    private static String asIdentOrString(ValueExpr expr) {
        if (expr instanceof StringVal s) {
            return s.value();
        }
        if (expr instanceof IdentVal id) {
            return id.value();
        }
        throw new TplDiagnosticException(expr.span(), "Expected identifier or string literal");
    }

    private static String normalizeDuplicatePolicy(String raw, SourceSpan span) {
        return switch (raw) {
            case "returnRecorded", "RETURN_RECORDED" -> "RETURN_RECORDED";
            case "reject", "REJECT" -> "REJECT";
            case "reissue", "REISSUE" -> "REISSUE";
            default -> raw.toUpperCase(Locale.ROOT);
        };
    }

    private static String normalizeTransportName(String raw) {
        return switch (raw) {
            case "interactionApi", "interaction-api" -> "interaction-api";
            default -> raw;
        };
    }

    private static String renderTypeRefName(TypeRef ref) {
        return ref.protocolContribution() ? "<" + ref.name() + ">" : ref.name();
    }

    private Map<String, Object> lowerValueMap(Map<String, ValueExpr> map) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (var e : map.entrySet()) {
            out.put(e.getKey(), lowerValue(e.getValue()));
        }
        return out;
    }

    private Object lowerValue(ValueExpr expr) {
        return switch (expr) {
            case StringVal s -> s.value();
            case BoolVal b -> b.value();
            case IntVal i -> {
                if (i.value() >= Integer.MIN_VALUE && i.value() <= Integer.MAX_VALUE) {
                    yield Integer.valueOf((int) i.value());
                }
                yield Long.valueOf(i.value());
            }
            case DecimalVal d -> new BigDecimal(d.raw());
            case DurationVal dur -> dur.iso8601();
            case IdentVal id -> id.value();
            case ListVal l -> l.items().stream().map(this::lowerValue).toList();
            case MapVal m -> lowerValueMap(m.entries());
            case CallVal c -> {
                if (!c.positionalArgs().isEmpty()) {
                    throw new TplDiagnosticException(c.span(),
                        "Call value '" + c.callee()
                            + "(...)' does not accept positional arguments; use named arguments");
                }
                Map<String, Object> map = new LinkedHashMap<>();
                map.put("type", c.callee());
                c.namedArgs().forEach((k, v) -> map.put(k, lowerValue(v)));
                yield map;
            }
            case PipeVal p -> Map.of("left", lowerValue(p.left()), "right", lowerValue(p.right()));
            case InlineProjectorVal proj -> throw new TplDiagnosticException(proj.span(),
                "Inline completion projector '(pending, answer) => ...' is supported only inside await completion");
            case IncludeVal inc -> throw new TplDiagnosticException(inc.span(),
                "Unresolved include(\"" + inc.relativePath() + "\")");
        };
    }
}
