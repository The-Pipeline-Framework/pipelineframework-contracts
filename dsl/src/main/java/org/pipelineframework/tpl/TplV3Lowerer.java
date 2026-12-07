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

    private record PluginAttachment(
        boolean ingress,
        String pluginName,
        String pipelineName,
        String stepName,
        SourceSpan span
    ) {
    }

    private record PipelineStepRecord(String pipelineName, String stepName, String normalizedToken) {
    }

    private record FlowState(
        String typeName,
        boolean streaming,
        Map<String, Boolean> liveTypeShapes,
        Optional<String> carrierUnion
    ) {
        FlowState(String typeName, boolean streaming) {
            this(typeName, streaming, singleShape(typeName, streaming), Optional.empty());
        }

        FlowState {
            Map<String, Boolean> copy = new LinkedHashMap<>(liveTypeShapes);
            if (copy.isEmpty()) {
                copy.put(typeName, streaming);
            }
            liveTypeShapes = java.util.Collections.unmodifiableMap(copy);
            carrierUnion = Objects.requireNonNull(carrierUnion, "carrierUnion must not be null");
        }

        Set<String> liveTypes() {
            return liveTypeShapes.keySet();
        }

        private static Map<String, Boolean> singleShape(String typeName, boolean streaming) {
            Map<String, Boolean> m = new LinkedHashMap<>();
            m.put(typeName, streaming);
            return m;
        }
    }

    private record UnionAcceptHint(String unionTypeName, String acceptedVariantType) {
    }

    private static final Set<String> RESERVED_STEP_KEYS = Set.of(
        "name", "kind", "service", "cardinality", "input", "output", "accepts",
        "pipeline", "using", "operation", "operationVersion", "command", "commandIdGenerator",
        "duplicatePolicy", "policy", "capture", "await", "inboundMapper", "outboundMapper", "terminal",
        "streaming", "sideEffect");

    private static final Set<String> RESERVED_FIELD_STRUCTURAL_KEYS = Set.of(
        "name", "type", "repeated", "presence", "nullability", "number", "optional", "reserved");

    private static final Set<String> RESERVED_WRAP_STRUCTURAL_KEYS = Set.of(
        "fields", "wraps", "alias", "variants", "mappings", "java", "number", "optional", "reserved");

    private final ResolvedProgram program;
    private final Map<String, TypeDecl> typesByName = new LinkedHashMap<>();
    private final Map<String, String> protocolTypeAliases = new LinkedHashMap<>();
    private final Map<String, String> javaTypeByCanonicalName = new LinkedHashMap<>();
    private final Map<String, PipelineDecl> pipelinesByName = new LinkedHashMap<>();
    private final Map<String, TypeRef> pipelineInputByName = new LinkedHashMap<>();
    private final Map<String, ConnectorDecl> connectorsByName = new LinkedHashMap<>();
    private final Map<String, PluginDecl> pluginsByName = new LinkedHashMap<>();
    private final Map<String, String> blockAliasToQualifiedId = new LinkedHashMap<>();
    private final Map<String, String> explicitJavaBindings = new LinkedHashMap<>();
    private final SourceSpanIndex.Builder spans = SourceSpanIndex.builder();
    private final List<PluginAttachment> pluginAttachments = new ArrayList<>();
    private final List<PipelineStepRecord> loweredSteps = new ArrayList<>();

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
        if (!program.httpPayloads().isEmpty()) {
            root.put("httpPayloads", lowerHttpPayloads());
        }
        if (!program.representations().isEmpty()) {
            root.put("representations", lowerRepresentations());
        }
        if (!program.blockUses().isEmpty()) {
            Map<String, Object> bindings = lowerBlockBindings();
            if (!bindings.isEmpty()) {
                root.put("blockBindings", bindings);
            }
        }
        if (!program.types().isEmpty()) {
            root.put("types", lowerTypes());
        }

        PipelineDecl rootPipeline = selectRootPipeline();
        if (rootPipeline != null) {
            TypeRef rootInput = pipelineInputByName.get(rootPipeline.name());
            Map<String, Object> contract = new LinkedHashMap<>();
            contract.put("input", renderTypeRefName(rootInput));
            contract.put("output", renderTypeRefName(rootPipeline.outputType()));
            root.put("contract", contract);

            rootPipeline.inputBoundary().ifPresent(b -> root.put("input", lowerInputBoundary(b, rootInput)));
            rootPipeline.outputBoundary().ifPresent(b -> root.put("output", lowerOutputBoundary(b, rootPipeline.outputType())));
        }

        Map<String, Object> nestedPipelines = new LinkedHashMap<>();
        for (PipelineDecl p : program.pipelines()) {
            if (rootPipeline != null && p.name().equals(rootPipeline.name())) {
                continue;
            }
            nestedPipelines.put(p.name(), lowerPipelineDefinition(p));
        }
        if (!nestedPipelines.isEmpty()) {
            root.put("pipelines", nestedPipelines);
        }

        if (rootPipeline != null) {
            root.put("steps", lowerPipelineSteps(rootPipeline));
        }

        Map<String, Object> aspects = lowerPluginsAsAspects();
        if (!aspects.isEmpty()) {
            root.put("aspects", aspects);
        }

        return new LoweredResult(root, spans.build());
    }

    private PipelineDecl selectRootPipeline() {
        PipelineDecl explicitMain = pipelinesByName.get("main");
        if (explicitMain != null) {
            return explicitMain;
        }
        if (program.pipelines().size() == 1
            && (program.app().isPresent() || program.modulePackage().isPresent())) {
            return program.pipelines().get(0);
        }
        return null;
    }

    private void indexDeclarations() {
        for (JavaBindDecl bind : program.javaBindings()) {
            if (bind.protocolContribution()) {
                String canonical = "<" + bind.target() + ">";
                String shortName = bind.alias().orElseGet(() -> {
                    int dot = bind.target().lastIndexOf('.');
                    return dot >= 0 ? bind.target().substring(dot + 1) : bind.target();
                });
                String prevAlias = protocolTypeAliases.putIfAbsent(shortName, canonical);
                if (prevAlias != null && !prevAlias.equals(canonical)) {
                    throw new TplDiagnosticException(bind.span(),
                        "Ambiguous protocol type alias '" + shortName + "': '" + prevAlias + "' and '" + canonical
                            + "'; use 'as <Alias>' to disambiguate");
                }
                String prevJava = javaTypeByCanonicalName.putIfAbsent(canonical, bind.javaClass());
                if (prevJava != null && !prevJava.equals(bind.javaClass())) {
                    throw new TplDiagnosticException(bind.span(),
                        "Conflicting Java binding for '" + canonical + "': '" + prevJava + "' and '" + bind.javaClass() + "'");
                }
                String prevSym = explicitJavaBindings.putIfAbsent(shortName, bind.javaClass());
                if (prevSym != null && !prevSym.equals(bind.javaClass())) {
                    throw new TplDiagnosticException(bind.span(),
                        "Conflicting Java binding for '" + shortName + "': '" + prevSym + "' and '" + bind.javaClass() + "'");
                }
            } else {
                String name = bind.alias().orElse(bind.target());
                String prevSym = explicitJavaBindings.putIfAbsent(name, bind.javaClass());
                if (prevSym != null && !prevSym.equals(bind.javaClass())) {
                    throw new TplDiagnosticException(bind.span(),
                        "Conflicting Java binding for '" + name + "': '" + prevSym + "' and '" + bind.javaClass() + "'");
                }
                String prevJava = javaTypeByCanonicalName.putIfAbsent(name, bind.javaClass());
                if (prevJava != null && !prevJava.equals(bind.javaClass())) {
                    throw new TplDiagnosticException(bind.span(),
                        "Conflicting Java binding for type '" + name + "': '" + prevJava + "' and '" + bind.javaClass() + "'");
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
        Set<String> seenHttpPayloads = new LinkedHashSet<>();
        for (HttpPayloadDecl hp : program.httpPayloads()) {
            if (!seenHttpPayloads.add(hp.name())) {
                throw new TplDiagnosticException(hp.span(), "Duplicate payload boundary declaration '" + hp.name() + "'");
            }
        }
        Set<String> seenRepresentations = new LinkedHashSet<>();
        for (RepresentationDecl r : program.representations()) {
            if (!seenRepresentations.add(r.key())) {
                throw new TplDiagnosticException(r.span(), "Duplicate representation configuration '" + r.key() + "'");
            }
        }
        for (PluginDecl p : program.plugins()) {
            if (pluginsByName.putIfAbsent(p.name(), p) != null) {
                throw new TplDiagnosticException(p.span(), "Duplicate plugin declaration '" + p.name() + "'");
            }
        }
        for (TypeDecl t : program.types()) {
            if (typesByName.putIfAbsent(t.name(), t) != null) {
                throw new TplDiagnosticException(t.span(), "Duplicate type declaration '" + t.name() + "'");
            }
            if (t.javaClass().isPresent()) {
                String java = t.javaClass().orElseThrow();
                String existing = javaTypeByCanonicalName.putIfAbsent(t.name(), java);
                if (existing != null && !existing.equals(java)) {
                    throw new TplDiagnosticException(t.span(),
                        "Conflicting Java binding for type '" + t.name() + "': '" + existing + "' and '" + java + "'");
                }
                explicitJavaBindings.putIfAbsent(t.name(), java);
            }
            spans.type(t.name(), t.span());
        }
        for (var entry : protocolTypeAliases.entrySet()) {
            TypeDecl colliding = typesByName.get(entry.getKey());
            if (colliding != null) {
                throw new TplDiagnosticException(colliding.span(),
                    "Local type '" + entry.getKey() + "' collides with protocol type alias '"
                        + entry.getKey() + "' for '" + entry.getValue()
                        + "'; rename the local type or use 'as <Alias>' on the protocol bind");
            }
        }
        for (PipelineDecl p : program.pipelines()) {
            if (pipelinesByName.putIfAbsent(p.name(), p) != null) {
                throw new TplDiagnosticException(p.span(), "Duplicate pipeline declaration '" + p.name() + "'");
            }
            Stage firstStage = p.flow().stages().get(0);
            TypeRef inferredInput = firstStage.inputType().orElseThrow(() ->
                new TplDiagnosticException(firstStage.span(),
                    "First stage of pipeline '" + p.name() + "' must specify an input type"));
            pipelineInputByName.put(p.name(), inferredInput);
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

    private Map<String, Object> lowerHttpPayloads() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (HttpPayloadDecl p : program.httpPayloads()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("direction", p.direction());
            entry.put("object", p.objectName());
            Map<String, Object> raw = lowerValueMap(p.config());
            for (var kv : raw.entrySet()) {
                String k = kv.getKey();
                Object v = kv.getValue();
                if ("direction".equals(k) || "object".equals(k)) {
                    throw new TplDiagnosticException(p.span(),
                        "Payload boundary '" + p.name() + "' sets '" + k
                            + "' in its header and must not repeat it in parameters");
                }
                if ("field".equals(k)) {
                    if (raw.containsKey("canonicalType") || raw.containsKey("referenceField")) {
                        throw new TplDiagnosticException(p.span(),
                            "Payload boundary '" + p.name()
                                + "' cannot combine 'field' shorthand with 'canonicalType' or 'referenceField'");
                    }
                    String ref = String.valueOf(v);
                    int dot = ref.lastIndexOf('.');
                    if (dot <= 0 || dot >= ref.length() - 1) {
                        throw new TplDiagnosticException(p.span(),
                            "Payload boundary '" + p.name()
                                + "' field shorthand must be '<CanonicalType>.<referenceField>', got '" + ref + "'");
                    }
                    entry.put("canonicalType", ref.substring(0, dot));
                    entry.put("referenceField", ref.substring(dot + 1));
                } else if ("scope".equals(k)) {
                    if (raw.containsKey("authorizationScope")) {
                        throw new TplDiagnosticException(p.span(),
                            "Payload boundary '" + p.name() + "' cannot set both 'scope' and 'authorizationScope'");
                    }
                    entry.put("authorizationScope", v);
                } else {
                    entry.put(k, v);
                }
            }
            out.put(p.name(), entry);
        }
        return out;
    }

    private Map<String, Object> lowerRepresentations() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (RepresentationDecl r : program.representations()) {
            out.put(r.key(), lowerValueMap(r.config()));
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
                        } else if ("duplicatePolicy".equals(k) && v instanceof String s) {
                            resolved.put(k, normalizeDuplicatePolicy(s, entry.getValue().span()));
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
            Optional<String> effectiveJava = decl.javaClass()
                .or(() -> Optional.ofNullable(javaTypeByCanonicalName.get(decl.name())));
            effectiveJava.ifPresent(java -> entry.put("java", java));
            Optional<String> fallbackPkg = effectiveJava.flatMap(TplV3Lowerer::packageOf);
            switch (decl) {
                case RecordDecl r -> {
                    List<Object> fields = new ArrayList<>();
                    for (FieldDecl f : r.fields()) {
                        fields.add(lowerField(f));
                    }
                    entry.put("fields", fields);
                    if (!r.mappings().isEmpty()) {
                        entry.put("mappings", lowerMappings(r.mappings(), fallbackPkg));
                    }
                }
                case WrapDecl w -> {
                    rejectNonSingularTypeRef(w.wrappedType(),
                        "Wrapper '" + w.name() + "'",
                        "v3 wrappers only support singular non-nullable scalar types (declare collection or nullability modifiers on a record field)");
                    entry.put("wraps", renderTypeRefName(w.wrappedType()));
                    for (var constraint : w.constraints().entrySet()) {
                        String key = constraint.getKey();
                        if (RESERVED_WRAP_STRUCTURAL_KEYS.contains(key)) {
                            throw new TplDiagnosticException(constraint.getValue().span(),
                                "Constraint '" + key + "' on wrapper '" + w.name()
                                    + "' cannot override structural property '" + key + "'");
                        }
                        entry.put(key, lowerValue(constraint.getValue()));
                    }
                    if (!w.mappings().isEmpty()) {
                        entry.put("mappings", lowerMappings(w.mappings(), fallbackPkg));
                    }
                }
                case AliasDecl a -> {
                    rejectNonSingularTypeRef(a.targetType(),
                        "Alias '" + a.name() + "'",
                        "v3 aliases only support singular non-nullable types (use a repeated record field for collections)");
                    entry.put("alias", renderTypeRefName(a.targetType()));
                }
                case UnionDecl u -> {
                    Map<String, Object> variants = new LinkedHashMap<>();
                    for (UnionVariantDecl v : u.variants()) {
                        rejectNonSingularTypeRef(v.payloadType(),
                            "Union '" + u.name() + "' variant '" + v.discriminator() + "'",
                            "v3 union variants only support singular non-nullable named types (wrap repeated payloads in a record)");
                        if (variants.putIfAbsent(v.discriminator(), renderTypeRefName(v.payloadType())) != null) {
                            throw new TplDiagnosticException(v.span(),
                                "Duplicate union variant discriminator '" + v.discriminator()
                                    + "' in union '" + u.name() + "'");
                        }
                    }
                    entry.put("variants", variants);
                    if (!u.mappings().isEmpty()) {
                        entry.put("mappings", lowerMappings(u.mappings(), fallbackPkg));
                    }
                }
            }
            out.put(decl.name(), entry);
        }
        return out;
    }

    private static void rejectNonSingularTypeRef(TypeRef ref, String ownerLabel, String guidance) {
        if (ref.repeated()) {
            throw new TplDiagnosticException(ref.span(),
                ownerLabel + " cannot use repeated type 'list<...>'; " + guidance);
        }
        if (ref.nullable()) {
            throw new TplDiagnosticException(ref.span(),
                ownerLabel + " cannot use nullable type '?'; " + guidance);
        }
        if (ref.streaming()) {
            throw new TplDiagnosticException(ref.span(),
                ownerLabel + " cannot use streaming type '*'; " + guidance);
        }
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
            for (var entry : field.constraints().entrySet()) {
                String key = entry.getKey();
                if (RESERVED_FIELD_STRUCTURAL_KEYS.contains(key)) {
                    throw new TplDiagnosticException(entry.getValue().span(),
                        "Constraint '" + key + "' on field '" + field.name()
                            + "' cannot override structural property '" + key + "'");
                }
                map.put(key, lowerValue(entry.getValue()));
            }
            return map;
        }
        return List.of(field.name(), typeStr);
    }

    private Map<String, Object> lowerMappings(List<MappingDecl> mappings, Optional<String> fallbackPkg) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (MappingDecl m : mappings) {
            Map<String, Object> entry = new LinkedHashMap<>();
            m.targetClass().ifPresent(target -> entry.put("type", resolveJavaSymbol(target, m.span(), fallbackPkg)));
            m.mapperClass().ifPresent(mapper -> entry.put("mapper", resolveJavaSymbol(mapper, m.span(), fallbackPkg)));
            if (!m.options().isEmpty()) {
                entry.put("options", lowerValueMap(m.options()));
            }
            out.put(m.surface(), entry);
        }
        return out;
    }

    private static Optional<String> packageOf(String fqcn) {
        int dot = fqcn.lastIndexOf('.');
        return dot > 0 ? Optional.of(fqcn.substring(0, dot)) : Optional.empty();
    }

    private Map<String, Object> lowerPipelineDefinition(PipelineDecl pipeline) {
        if (pipeline.inputBoundary().isPresent()) {
            throw new TplDiagnosticException(pipeline.inputBoundary().orElseThrow().span(),
                "Input boundary 'from' is only supported on the root pipeline, not on child pipeline '"
                    + pipeline.name() + "'");
        }
        if (pipeline.outputBoundary().isPresent()) {
            throw new TplDiagnosticException(pipeline.outputBoundary().orElseThrow().span(),
                "Output boundary 'to' is only supported on the root pipeline, not on child pipeline '"
                    + pipeline.name() + "'");
        }
        TypeRef inputType = pipelineInputByName.get(pipeline.name());
        Map<String, Object> def = new LinkedHashMap<>();
        def.put("input", renderTypeRefName(inputType));
        def.put("output", renderTypeRefName(pipeline.outputType()));
        def.put("steps", lowerPipelineSteps(pipeline));
        return def;
    }

    private List<Map<String, Object>> lowerPipelineSteps(PipelineDecl pipeline) {
        List<Map<String, Object>> ordinarySteps = new ArrayList<>();
        List<Map<String, Object>> deferredTailRecurses = new ArrayList<>();
        Set<String> seenStepNames = new LinkedHashSet<>();

        TypeRef rootInput = pipelineInputByName.get(pipeline.name());
        FlowState initial = new FlowState(renderTypeRefName(rootInput), rootInput.streaming());
        FlowState expectedExit = new FlowState(renderTypeRefName(pipeline.outputType()), pipeline.outputType().streaming());

        FlowState finalState = lowerFlow(
            pipeline,
            pipeline.flow(),
            initial,
            Optional.empty(),
            Optional.of(expectedExit),
            ordinarySteps,
            deferredTailRecurses,
            seenStepNames,
            false,
            false);

        if (finalState != null) {
            for (var liveEntry : finalState.liveTypeShapes().entrySet()) {
                String live = liveEntry.getKey();
                boolean liveStreaming = liveEntry.getValue();
                if (!live.equals(expectedExit.typeName())
                    && !isVariantOfUnion(live, expectedExit.typeName())) {
                    throw new TplDiagnosticException(
                        pipeline.span(),
                        "Pipeline '" + pipeline.name() + "' ends with type '" + live
                            + "' which does not match declared output '" + expectedExit.typeName() + "'");
                }
                if (liveStreaming != expectedExit.streaming()) {
                    throw new TplDiagnosticException(
                        pipeline.span(),
                        "Pipeline '" + pipeline.name() + "' ends with "
                            + (liveStreaming ? "streaming ('*')" : "non-streaming")
                            + " shape for '" + live + "', contradicting declared output '"
                            + expectedExit.typeName() + (expectedExit.streaming() ? "*" : "") + "'");
                }
            }
        }

        List<Map<String, Object>> allSteps = new ArrayList<>(ordinarySteps.size() + deferredTailRecurses.size());
        allSteps.addAll(ordinarySteps);
        allSteps.addAll(deferredTailRecurses);

        if (!pipeline.ingressPlugins().isEmpty()) {
            if (allSteps.isEmpty()) {
                throw new TplDiagnosticException(pipeline.span(),
                    "Pipeline '" + pipeline.name() + "' declares ingress plugins but emitted no steps");
            }
            String firstStepName = String.valueOf(allSteps.get(0).get("name"));
            for (PluginRef pref : pipeline.ingressPlugins()) {
                validatePluginDeclared(pref);
                pluginAttachments.add(new PluginAttachment(
                    true, pref.pluginName(), pipeline.name(), firstStepName, pref.span()));
            }
        }

        return allSteps;
    }

    private FlowState lowerFlow(
        PipelineDecl enclosingPipeline,
        FlowChain flow,
        FlowState initialState,
        Optional<UnionAcceptHint> firstStepAcceptHint,
        Optional<FlowState> expectedExit,
        List<Map<String, Object>> stepsOut,
        List<Map<String, Object>> deferredTailRecurses,
        Set<String> seenStepNames,
        boolean insideTerminalArm,
        boolean perItemStreamContext
    ) {
        FlowState state = initialState;
        Optional<UnionAcceptHint> pendingHint = firstStepAcceptHint;
        List<Stage> stages = flow.stages();
        for (int i = 0; i < stages.size(); i++) {
            Stage stage = stages.get(i);
            boolean isLast = i == stages.size() - 1;
            Optional<FlowState> nextExpected = isLast
                ? expectedExit
                : stageInputFlowState(stages.get(i + 1));

            if (stage instanceof StepStage step) {
                boolean isTailRecurse = insideTerminalArm && isLast && isSelfRecursion(step);
                boolean terminalExit = insideTerminalArm && isLast;
                state = lowerStepStage(
                    enclosingPipeline, step, state, pendingHint, nextExpected,
                    isTailRecurse ? deferredTailRecurses : stepsOut,
                    seenStepNames, terminalExit, perItemStreamContext);
                pendingHint = Optional.empty();
            } else if (stage instanceof MatchStage match) {
                state = lowerMatchStage(
                    enclosingPipeline, match, state, nextExpected, isLast,
                    stepsOut, deferredTailRecurses, seenStepNames, perItemStreamContext);
                pendingHint = Optional.empty();
            }
        }
        return state;
    }

    private Optional<FlowState> stageInputFlowState(Stage stage) {
        return stage.inputType().map(ref -> new FlowState(renderTypeRefName(ref), ref.streaming()));
    }

    private FlowState lowerStepStage(
        PipelineDecl enclosingPipeline,
        StepStage step,
        FlowState incomingState,
        Optional<UnionAcceptHint> acceptHint,
        Optional<FlowState> nextExpected,
        List<Map<String, Object>> stepsOut,
        Set<String> seenStepNames,
        boolean terminalExit,
        boolean allowPerItemInput
    ) {
        TypeRef declaredIn = step.inputType().orElseThrow(() ->
            new TplDiagnosticException(step.span(), "Step '" + step.verb() + "' must declare an input type"));
        String declaredInType = renderTypeRefName(declaredIn);
        if (!matchesIncomingFlow(declaredInType, incomingState)) {
            throw new TplDiagnosticException(declaredIn.span(),
                "Step '" + step.verb() + "' declares input '" + declaredInType
                    + "', but incoming flow type is '"
                    + (incomingState.liveTypes().size() == 1
                        ? incomingState.typeName()
                        : incomingState.liveTypes()) + "'");
        }
        boolean incomingStreamingForDeclared = resolveIncomingStreaming(declaredInType, incomingState, declaredIn.span());
        boolean effectiveInStreaming;
        if (allowPerItemInput && incomingStreamingForDeclared && !declaredIn.streaming()) {
            // Inside a streaming match arm, steps operate per-item without repeating '*'
            effectiveInStreaming = false;
        } else if (declaredIn.streaming() != incomingStreamingForDeclared) {
            throw new TplDiagnosticException(declaredIn.span(),
                "Step '" + step.verb() + "' declares "
                    + (declaredIn.streaming() ? "streaming ('*')" : "non-streaming")
                    + " input '" + declaredInType + (declaredIn.streaming() ? "*" : "")
                    + "', but incoming flow is "
                    + (incomingStreamingForDeclared ? "streaming ('*')" : "non-streaming"));
        } else {
            effectiveInStreaming = declaredIn.streaming();
        }

        String provisionalName = resolveStepName(step, declaredInType);

        boolean sideEffect = booleanParam(step.params(), "sideEffect");
        boolean explicitStreamingOp = booleanParam(step.params(), "streaming");
        if (sideEffect && explicitStreamingOp) {
            throw new TplDiagnosticException(step.span(),
                "Step '" + provisionalName + "' cannot set both sideEffect = true and streaming = true");
        }

        Optional<UnionAcceptHint> effectiveAcceptHint = acceptHint;
        if (effectiveAcceptHint.isEmpty()
            && incomingState.carrierUnion().isPresent()
            && !declaredInType.equals(incomingState.carrierUnion().orElseThrow())
            && isAssignableToUnion(declaredInType, incomingState.carrierUnion().orElseThrow())) {
            effectiveAcceptHint = Optional.of(
                new UnionAcceptHint(incomingState.carrierUnion().orElseThrow(), declaredInType));
        }

        boolean unwrapUnionAcceptForDynamic = step.kind() == StepKind.DYNAMIC && effectiveAcceptHint.isPresent();
        String inputTypeName = unwrapUnionAcceptForDynamic
            ? effectiveAcceptHint.orElseThrow().acceptedVariantType()
            : effectiveAcceptHint.map(UnionAcceptHint::unionTypeName).orElse(declaredInType);
        String effectiveJavaInputLogical = effectiveAcceptHint.map(UnionAcceptHint::acceptedVariantType).orElse(declaredInType);

        if (step.kind() == StepKind.PIPELINE) {
            validatePipelineCallInput(enclosingPipeline, step, provisionalName, declaredInType, effectiveInStreaming);
        }

        FlowState resolvedOut = resolveStepOutputState(
            enclosingPipeline, step, provisionalName, declaredInType, effectiveInStreaming, sideEffect, nextExpected);
        String outputTypeName = resolvedOut.typeName();
        boolean outStreaming = resolvedOut.streaming();

        Optional<String> resolvedJavaService = step.kind() == StepKind.STEP
            ? resolveStepServiceClass(step, declaredInType, outputTypeName)
            : Optional.empty();
        String stepName = step.explicitName().isEmpty()
            && step.kind() == StepKind.STEP
            && step.usingTarget().isEmpty()
            && resolvedJavaService.isPresent()
            ? TplNaming.deriveStepName(resolvedJavaService.orElseThrow())
            : provisionalName;
        if (!seenStepNames.add(stepName)) {
            throw new TplDiagnosticException(step.span(),
                "Duplicate step name '" + stepName + "' in pipeline '" + enclosingPipeline.name()
                    + "'; add an explicit 'as \"...\"' display name to disambiguate");
        }
        spans.step(enclosingPipeline.name(), stepName, step.span());
        loweredSteps.add(new PipelineStepRecord(
            enclosingPipeline.name(), stepName, TplNaming.normalizeStepToken(stepName)));

        String cardinality = deduceCardinality(
            step, stepName, effectiveInStreaming, outStreaming, sideEffect, explicitStreamingOp);

        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", stepName);

        switch (step.kind()) {
            case STEP -> resolvedJavaService.ifPresent(svc -> map.put("service", svc));
            case QUERY -> {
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
                String fromRef = step.usingTarget()
                    .or(() -> stringArg(step.params(), "from"))
                    .orElseThrow(() -> new TplDiagnosticException(step.span(),
                        "dynamic step requires 'using <step>' or '(from = \"<step name>\")'"));
                op.put("from", fromRef);
                map.put("operation", op);
            }
            case PIPELINE -> {
                String rawRef = step.usingTarget().orElseThrow(() ->
                    new TplDiagnosticException(step.span(), "pipeline step requires 'using <pipeline | block | self>'"));
                String resolvedRef = "self".equals(rawRef) ? "self" : blockAliasToQualifiedId.getOrDefault(rawRef, rawRef);
                map.put("pipeline", resolvedRef);
            }
        }

        map.put("cardinality", cardinality);
        map.put("input", inputTypeName);
        Map<String, Boolean> remainingAfterStep = remainingLiveShapes(incomingState, declaredInType);
        if (effectiveAcceptHint.isPresent() && !unwrapUnionAcceptForDynamic) {
            map.put("accepts", List.of(effectiveAcceptHint.orElseThrow().acceptedVariantType()));
        } else if (effectiveAcceptHint.isEmpty() && !remainingAfterStep.isEmpty() && !incomingState.liveTypes().contains(declaredInType)) {
            List<String> matchedVariants = new ArrayList<>();
            for (String v : unionVariantPayloads(declaredInType)) {
                if (incomingState.liveTypes().contains(v)) {
                    matchedVariants.add(v);
                }
            }
            if (!matchedVariants.isEmpty()) {
                map.put("accepts", List.copyOf(matchedVariants));
            }
        }
        map.put("output", outputTypeName);

        String javaIn = javaTypeByCanonicalName.get(effectiveJavaInputLogical);
        String javaOut = javaTypeByCanonicalName.get(outputTypeName);
        ValueExpr javaParam = step.params().get("java");
        if (javaParam != null) {
            if (!(javaParam instanceof MapVal javaOverride)) {
                throw new TplDiagnosticException(javaParam.span(),
                    "'java' parameter on step '" + stepName + "' must be a map, e.g. java = (input = ..., output = ...)");
            }
            Optional<String> inFallback = Optional.ofNullable(javaIn).flatMap(TplV3Lowerer::packageOf);
            Optional<String> outFallback = Optional.ofNullable(javaOut).flatMap(TplV3Lowerer::packageOf);
            for (var e : javaOverride.entries().entrySet()) {
                if ("input".equals(e.getKey())) {
                    javaIn = resolveJavaSymbol(asIdentOrString(e.getValue()), e.getValue().span(), inFallback);
                } else if ("output".equals(e.getKey())) {
                    javaOut = resolveJavaSymbol(asIdentOrString(e.getValue()), e.getValue().span(), outFallback);
                } else {
                    throw new TplDiagnosticException(e.getValue().span(),
                        "Unsupported key '" + e.getKey() + "' in step 'java' parameter (only 'input' and 'output' are supported)");
                }
            }
        }
        if (javaParam != null && (javaIn == null || javaOut == null)) {
            throw new TplDiagnosticException(javaParam.span(),
                "Incomplete 'java' override on step '" + stepName
                    + "': both input and output Java bindings must be known (got input="
                    + (javaIn != null ? javaIn : "<unbound>") + ", output="
                    + (javaOut != null ? javaOut : "<unbound>") + ")");
        }
        if (javaIn != null && javaOut != null) {
            Map<String, Object> javaMap = new LinkedHashMap<>();
            javaMap.put("input", javaIn);
            javaMap.put("output", javaOut);
            map.put("java", javaMap);
        }

        // Handle capture parameter on query steps
        ValueExpr captureVal = step.params().get("capture");
        if (captureVal != null) {
            map.put("capture", lowerCaptureParam(captureVal));
        }

        // Handle viaMapper and explicit inboundMapper/outboundMapper params
        step.viaMapper().ifPresent(m -> map.put("inboundMapper", resolveJavaSymbol(m, step.span())));
        ValueExpr inboundParam = step.params().get("inboundMapper");
        if (inboundParam != null) {
            if (step.viaMapper().isPresent()) {
                throw new TplDiagnosticException(inboundParam.span(),
                    "Step '" + stepName + "' cannot specify both 'via <Mapper>' and 'inboundMapper = ...'");
            }
            map.put("inboundMapper", resolveJavaSymbol(asIdentOrString(inboundParam), inboundParam.span()));
        }
        ValueExpr outboundParam = step.params().get("outboundMapper");
        if (outboundParam != null) {
            map.put("outboundMapper", resolveJavaSymbol(asIdentOrString(outboundParam), outboundParam.span()));
        }

        // Extra named params (e.g. config, callables, operator)
        for (var entry : step.params().entrySet()) {
            String key = entry.getKey();
            if (isHandledParam(step.kind(), key)) {
                continue;
            }
            if (RESERVED_STEP_KEYS.contains(key)) {
                throw new TplDiagnosticException(entry.getValue().span(),
                    "Reserved step field '" + key + "' cannot be set as a parameter on step '" + stepName + "'");
            }
            map.put(key, lowerValue(entry.getValue()));
        }

        // Step-level plugins ("and persist", "and cache and persist") -> AFTER_STEP
        for (PluginRef pref : step.plugins()) {
            validatePluginDeclared(pref);
            pluginAttachments.add(new PluginAttachment(
                false, pref.pluginName(), enclosingPipeline.name(), stepName, pref.span()));
        }

        // Modifiers (await)
        for (StepModifier mod : step.modifiers()) {
            if (mod instanceof AwaitModifier aw) {
                map.put("await", lowerAwaitModifier(aw));
            }
        }

        if (step.terminal() || (terminalExit && !(isSelfRecursion(step) && typesByName.get(outputTypeName) instanceof UnionDecl))) {
            map.put("terminal", true);
        }

        stepsOut.add(map);
        // Preserve enclosing streaming context when running per-item inside a streaming match arm
        boolean propagatedStreaming = allowPerItemInput && incomingStreamingForDeclared && !effectiveInStreaming
            ? true
            : outStreaming;
        return mergeProducedFlow(remainingAfterStep, outputTypeName, propagatedStreaming, step.span());
    }

    private boolean matchesIncomingFlow(String declaredType, FlowState incoming) {
        if (incoming.liveTypes().contains(declaredType)) {
            return true;
        }
        for (String live : incoming.liveTypes()) {
            if (isVariantOfUnion(declaredType, live)) {
                return true;
            }
        }
        Set<String> declaredVariants = unionVariantPayloads(declaredType);
        if (!declaredVariants.isEmpty()) {
            for (String v : declaredVariants) {
                if (incoming.liveTypes().contains(v)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean resolveIncomingStreaming(String declaredType, FlowState incoming, SourceSpan span) {
        Boolean resolved = incoming.liveTypeShapes().get(declaredType);
        for (var entry : incoming.liveTypeShapes().entrySet()) {
            if (isVariantOfUnion(declaredType, entry.getKey())) {
                resolved = mergeAlternativeStreaming(resolved, entry.getValue(), declaredType, span);
            }
        }
        Set<String> declaredVariants = unionVariantPayloads(declaredType);
        if (!declaredVariants.isEmpty()) {
            for (String v : declaredVariants) {
                Boolean variantShape = incoming.liveTypeShapes().get(v);
                if (variantShape != null) {
                    resolved = mergeAlternativeStreaming(resolved, variantShape, declaredType, span);
                }
            }
        }
        return resolved != null ? resolved : incoming.streaming();
    }

    private boolean mergeAlternativeStreaming(Boolean existing, boolean next, String typeName, SourceSpan span) {
        if (existing == null) {
            return next;
        }
        if (existing != next) {
            throw new TplDiagnosticException(span,
                "Incoming flow for '" + typeName + "' mixes streaming ('*') and non-streaming alternatives");
        }
        return existing;
    }

    private void recordLiveShape(Map<String, Boolean> shapes, String typeName, boolean streaming, SourceSpan span) {
        Boolean existing = shapes.get(typeName);
        if (existing != null && existing != streaming) {
            throw new TplDiagnosticException(span,
                "Flow type '" + typeName + "' cannot mix streaming ('*') and non-streaming shapes");
        }
        shapes.put(typeName, streaming);
    }

    private Set<String> unionVariantPayloads(String unionName) {
        if (!(typesByName.get(unionName) instanceof UnionDecl union)) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (UnionVariantDecl v : union.variants()) {
            out.add(renderTypeRefName(v.payloadType()));
        }
        return out;
    }

    private Map<String, Boolean> remainingLiveShapes(FlowState incoming, String consumedType) {
        Map<String, Boolean> remaining = new LinkedHashMap<>(incoming.liveTypeShapes());
        remaining.remove(consumedType);
        for (String v : unionVariantPayloads(consumedType)) {
            remaining.remove(v);
        }
        return remaining;
    }

    private FlowState mergeProducedFlow(Map<String, Boolean> remaining, String producedType, boolean streaming, SourceSpan span) {
        if (remaining.isEmpty()) {
            return new FlowState(producedType, streaming);
        }
        Set<String> producedVariants = unionVariantPayloads(producedType);
        if (!producedVariants.isEmpty() && producedVariants.containsAll(remaining.keySet())) {
            for (var entry : remaining.entrySet()) {
                if (entry.getValue() != streaming) {
                    throw new TplDiagnosticException(span,
                        "Cannot converge " + (entry.getValue() ? "streaming ('*')" : "non-streaming")
                            + " '" + entry.getKey() + "' and " + (streaming ? "streaming ('*')" : "non-streaming")
                            + " '" + producedType + "'");
                }
            }
            return new FlowState(producedType, streaming);
        }
        Map<String, Boolean> merged = new LinkedHashMap<>(remaining);
        recordLiveShape(merged, producedType, streaming, span);
        return new FlowState(producedType, streaming, merged, Optional.empty());
    }

    private void validatePipelineCallInput(
        PipelineDecl enclosingPipeline,
        StepStage step,
        String stepName,
        String actualInType,
        boolean actualInStreaming
    ) {
        String rawRef = step.usingTarget().orElseThrow(() ->
            new TplDiagnosticException(step.span(), "pipeline step '" + stepName + "' requires 'using <target>'"));
        if ("self".equals(rawRef)) {
            TypeRef expectedSelfIn = pipelineInputByName.get(enclosingPipeline.name());
            String expectedIn = renderTypeRefName(expectedSelfIn);
            if (!actualInType.equals(expectedIn) && !isVariantOfUnion(actualInType, expectedIn)) {
                throw new TplDiagnosticException(step.span(),
                    "Recursive step '" + stepName + "' in pipeline '" + enclosingPipeline.name()
                        + "' expects input '" + expectedIn + "', but incoming flow type is '" + actualInType + "'");
            }
            if (expectedSelfIn.streaming() != actualInStreaming) {
                throw new TplDiagnosticException(step.span(),
                    "Recursive step '" + stepName + "' in pipeline '" + enclosingPipeline.name()
                        + "' expects " + (expectedSelfIn.streaming() ? "streaming ('*')" : "non-streaming")
                        + " input, but incoming flow is " + (actualInStreaming ? "streaming ('*')" : "non-streaming"));
            }
            return;
        }
        if (blockAliasToQualifiedId.containsKey(rawRef) || rawRef.contains("/")) {
            return;
        }
        PipelineDecl callee = pipelinesByName.get(rawRef);
        if (callee == null) {
            if (program.app().isEmpty() && program.modulePackage().isEmpty()) {
                // Packaged Block fragments may invoke sibling Block pipelines resolved at link time
                return;
            }
            throw new TplDiagnosticException(step.span(),
                "Unknown pipeline or block '" + rawRef + "' referenced by step '" + stepName + "'");
        }
        TypeRef calleeIn = pipelineInputByName.get(rawRef);
        String expectedIn = renderTypeRefName(calleeIn);
        if (!actualInType.equals(expectedIn) && !isVariantOfUnion(actualInType, expectedIn)) {
            throw new TplDiagnosticException(step.span(),
                "Step '" + stepName + "' calls pipeline '" + rawRef + "' expecting input '"
                    + expectedIn + "', but incoming flow type is '" + actualInType + "'");
        }
        if (calleeIn.streaming() != actualInStreaming) {
            throw new TplDiagnosticException(step.span(),
                "Step '" + stepName + "' calls pipeline '" + rawRef + "' with mismatched streaming shape");
        }
    }

    private FlowState resolveStepOutputState(
        PipelineDecl enclosingPipeline,
        StepStage step,
        String stepName,
        String inputType,
        boolean inStreaming,
        boolean sideEffect,
        Optional<FlowState> nextExpected
    ) {
        if (sideEffect) {
            if (nextExpected.isPresent()) {
                FlowState exp = nextExpected.orElseThrow();
                if (!exp.typeName().equals(inputType) && !isVariantOfUnion(inputType, exp.typeName())) {
                    throw new TplDiagnosticException(step.span(),
                        "Side-effect step '" + stepName + "' preserves input type '" + inputType
                            + "', which does not match next expected input '" + exp.typeName() + "'");
                }
            }
            return new FlowState(inputType, inStreaming);
        }
        if (step.kind() == StepKind.PIPELINE) {
            String rawRef = step.usingTarget().orElseThrow();
            if ("self".equals(rawRef)) {
                TypeRef out = enclosingPipeline.outputType();
                return new FlowState(renderTypeRefName(out), out.streaming());
            }
            if (!blockAliasToQualifiedId.containsKey(rawRef) && !rawRef.contains("/")) {
                PipelineDecl callee = pipelinesByName.get(rawRef);
                if (callee != null) {
                    TypeRef out = callee.outputType();
                    return new FlowState(renderTypeRefName(out), out.streaming());
                }
            }
        }
        if (nextExpected.isPresent()) {
            return nextExpected.orElseThrow();
        }
        throw new TplDiagnosticException(step.span(),
            "Cannot infer output type for step '" + stepName
                + "'; declare the output type on the enclosing pipeline or match arm ('<variant> of <Type>:')");
    }

    private String deduceCardinality(
        StepStage step,
        String stepName,
        boolean inStreaming,
        boolean outStreaming,
        boolean sideEffect,
        boolean explicitStreamingOp
    ) {
        if (sideEffect) {
            return "SIDE_EFFECT";
        }
        if (!inStreaming && !outStreaming) {
            if (explicitStreamingOp) {
                throw new TplDiagnosticException(step.span(),
                    "Step '" + stepName + "' declares streaming = true, but neither its input nor output is a stream ('*')");
            }
            return "ONE_TO_ONE";
        }
        if (!inStreaming && outStreaming) {
            if (explicitStreamingOp) {
                throw new TplDiagnosticException(step.span(),
                    "Step '" + stepName + "' transitions from single to stream ('*'); cardinality is already ONE_TO_MANY without streaming = true");
            }
            return "ONE_TO_MANY";
        }
        if (inStreaming && !outStreaming) {
            if (explicitStreamingOp) {
                throw new TplDiagnosticException(step.span(),
                    "Step '" + stepName + "' transitions from stream ('*') to single; cardinality is already MANY_TO_ONE without streaming = true");
            }
            return "MANY_TO_ONE";
        }
        // inStreaming && outStreaming
        return explicitStreamingOp ? "MANY_TO_MANY" : "ONE_TO_ONE";
    }

    private Optional<String> resolveStepServiceClass(StepStage step, String inputType, String outputType) {
        Optional<String> explicitTarget = step.usingTarget().or(() -> stringArg(step.params(), "service"));
        if (explicitTarget.isPresent()) {
            String raw = explicitTarget.orElseThrow();
            if (raw.contains(".") || explicitJavaBindings.containsKey(raw)
                || (!raw.isEmpty() && Character.isUpperCase(raw.charAt(0)))) {
                return Optional.of(resolveJavaSymbol(raw, step.span()));
            }
            // Lowercase camelCase without dots -> class-free polyglot symbol (ADR-0092)
            return Optional.empty();
        }

        for (String candidate : TplNaming.candidateServiceClassNames(step.verb(), inputType, outputType)) {
            if (!typesByName.containsKey(candidate)
                && !protocolTypeAliases.containsKey(candidate)
                && explicitJavaBindings.containsKey(candidate)) {
                return Optional.of(explicitJavaBindings.get(candidate));
            }
        }

        // If the program uses Java type bindings, emit conventional Java service class
        String convClass = TplNaming.conventionalServiceClassName(step.verb(), inputType);
        boolean javaMode = javaTypeByCanonicalName.containsKey(inputType)
            || javaTypeByCanonicalName.containsKey(outputType);
        if (javaMode) {
            return Optional.of(resolveJavaSymbol(convClass, step.span()));
        }
        // Pure class-free polyglot pipeline (no Java type bindings)
        return Optional.empty();
    }

    private record ResolvedOperationTarget(Optional<String> connector, Optional<String> operation) {
    }

    private ResolvedOperationTarget resolveOperationTarget(StepStage step, boolean allowBareNativeCommand) {
        Optional<String> usingOpt = step.connectorName().or(() -> stringArg(step.params(), "using"));
        Optional<String> opOpt = step.operationName()
            .or(() -> stringArg(step.params(), "operation"))
            .or(() -> stringArg(step.params(), "op"));
        if (usingOpt.isPresent() && opOpt.isEmpty()) {
            String rawUsing = usingOpt.orElseThrow();
            int firstDot = rawUsing.indexOf('.');
            if (firstDot > 0 && firstDot < rawUsing.length() - 1) {
                usingOpt = Optional.of(rawUsing.substring(0, firstDot));
                opOpt = Optional.of(rawUsing.substring(firstDot + 1));
            } else if (allowBareNativeCommand
                && step.operationVersion().isEmpty()
                && step.params().get("version") == null
                && step.params().get("operationVersion") == null) {
                usingOpt = Optional.empty();
                opOpt = Optional.of(rawUsing);
            }
        }
        return new ResolvedOperationTarget(usingOpt, opOpt);
    }

    private void populateConnectorOperation(StepStage step, Map<String, Object> map) {
        ResolvedOperationTarget resolved = resolveOperationTarget(step, false);
        String using = resolved.connector().orElseThrow(() -> new TplDiagnosticException(step.span(),
            "query step requires 'using <connector>.<operation>[@version]' or 'using <capability>/<operation>[@version]'"));
        String op = resolved.operation().orElseThrow(() ->
            new TplDiagnosticException(step.span(), "query step requires an operation name"));
        int version = resolveOperationVersion(step);
        map.put("using", using);
        map.put("operation", op);
        map.put("operationVersion", version);
    }

    private void populateCommandOperation(StepStage step, Map<String, Object> map) {
        ResolvedOperationTarget resolved = resolveOperationTarget(step, true);
        Optional<String> usingOpt = resolved.connector();
        Optional<String> opOpt = resolved.operation();
        if (usingOpt.isPresent()) {
            map.put("using", usingOpt.orElseThrow());
            map.put("operation", opOpt.orElseThrow(() ->
                new TplDiagnosticException(step.span(), "command step with a connector requires an operation name")));
            int version = resolveOperationVersion(step);
            map.put("operationVersion", version);
        } else if (opOpt.isPresent()) {
            map.put("command", opOpt.orElseThrow());
        } else {
            throw new TplDiagnosticException(step.span(),
                "command step requires 'using <connector>.<operation>[@version]', 'using <capability>/<operation>[@version]', or 'using <nativeCommand>'");
        }
        ValueExpr idGen = step.params().getOrDefault("id", step.params().get("commandIdGenerator"));
        if (idGen != null) {
            map.put("commandIdGenerator", resolveJavaSymbol(asIdentOrString(idGen), idGen.span()));
        }
        ValueExpr dup = step.params().getOrDefault("duplicates", step.params().get("duplicatePolicy"));
        if (dup != null) {
            map.put("duplicatePolicy", normalizeDuplicatePolicy(asIdentOrString(dup), dup.span()));
        }
        ValueExpr policy = step.params().get("policy");
        if (policy != null) {
            map.put("policy", lowerValue(policy));
        }
    }

    private Map<String, Object> lowerCaptureParam(ValueExpr captureVal) {
        if (captureVal instanceof ListVal list) {
            List<String> fields = new ArrayList<>(list.items().size());
            for (ValueExpr item : list.items()) {
                String name = asIdentOrString(item);
                if (name.isBlank()) {
                    throw new TplDiagnosticException(item.span(), "capture field name must not be blank");
                }
                fields.add(name);
            }
            return Map.of("keyFields", List.copyOf(fields));
        }
        if (captureVal instanceof MapVal map) {
            return lowerValueMap(map.entries());
        }
        throw new TplDiagnosticException(captureVal.span(),
            "'capture' parameter must be a list of field names (e.g. capture = [pulls])");
    }

    private Map<String, Object> lowerAwaitModifier(AwaitModifier aw) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (aw.immediateType().isPresent()) {
            if (aw.params().containsKey("immediate") || aw.params().containsKey("operationOutput")) {
                throw new TplDiagnosticException(aw.span(),
                    "Await immediate type cannot be specified both after 'await' and as a parameter");
            }
            String immName = renderTypeRefName(aw.immediateType().orElseThrow());
            Map<String, Object> opOut = new LinkedHashMap<>();
            opOut.put("type", immName);
            String java = javaTypeByCanonicalName.get(immName);
            if (java != null) {
                opOut.put("java", java);
            }
            out.put("operationOutput", opOut);
        }
        for (var entry : aw.params().entrySet()) {
            String key = entry.getKey();
            ValueExpr val = entry.getValue();
            switch (key) {
                case "immediate", "operationOutput" -> {
                    if (val instanceof IdentVal id) {
                        String normalized = normalizeCanonicalTypeName(id.value());
                        Map<String, Object> opOut = new LinkedHashMap<>();
                        opOut.put("type", normalized);
                        String java = javaTypeByCanonicalName.get(normalized);
                        if (java != null) {
                            opOut.put("java", java);
                        }
                        out.put("operationOutput", opOut);
                    } else if (val instanceof MapVal mv) {
                        Map<String, Object> opOut = new LinkedHashMap<>(lowerValueMap(mv.entries()));
                        if (opOut.get("type") instanceof String rawType) {
                            String normalized = normalizeCanonicalTypeName(rawType);
                            opOut.put("type", normalized);
                            if (!opOut.containsKey("java")) {
                                String java = javaTypeByCanonicalName.get(normalized);
                                if (java != null) {
                                    opOut.put("java", java);
                                }
                            }
                        }
                        out.put("operationOutput", opOut);
                    } else {
                        out.put("operationOutput", lowerValue(val));
                    }
                }
                case "output" -> {
                    if (val instanceof IdentVal id) {
                        out.put("output", normalizeCanonicalTypeName(id.value()));
                    } else {
                        out.put("output", lowerValue(val));
                    }
                }
                case "accepts" -> {
                    if (val instanceof ListVal list) {
                        List<Object> items = new ArrayList<>(list.items().size());
                        for (ValueExpr item : list.items()) {
                            items.add(item instanceof IdentVal id
                                ? normalizeCanonicalTypeName(id.value())
                                : lowerValue(item));
                        }
                        out.put("accepts", items);
                    } else {
                        out.put("accepts", lowerValue(val));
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
                case "transport" -> out.put("transport", lowerAwaitTransport(val));
                case "callback" -> out.put("callback", lowerAwaitCallback(val));
                case "completion" -> out.put("completion", lowerAwaitCompletion(val));
                default -> out.put(key, lowerValue(val));
            }
        }
        return out;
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
                        + "(...)' does not accept positional arguments; use named parameters");
            }
            Map<String, Object> transport = new LinkedHashMap<>();
            transport.put("type", normalizeTransportName(call.callee()));
            for (var e : call.namedArgs().entrySet()) {
                if ("group".equals(e.getKey())) {
                    transport.put("consumer", Map.of("group", lowerValue(e.getValue())));
                } else if ("type".equals(e.getKey())) {
                    throw new TplDiagnosticException(e.getValue().span(),
                        "Await transport '" + call.callee()
                            + "(...)' must not set 'type'; the call name selects the transport");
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
                        + "(...)' does not accept positional arguments; use named parameters");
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

    private Object lowerAwaitCompletion(ValueExpr val) {
        if (val instanceof CompletionVal comp) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("type", normalizeCanonicalTypeName(comp.payloadType()));
            out.put("projector", resolveJavaSymbol(comp.projectorRef(), comp.span()));
            return out;
        }
        if (val instanceof MapVal map) {
            Map<String, Object> comp = new LinkedHashMap<>();
            for (var e : map.entries().entrySet()) {
                if ("projector".equals(e.getKey())) {
                    comp.put("projector", resolveJavaSymbol(asIdentOrString(e.getValue()), e.getValue().span()));
                } else if ("type".equals(e.getKey())) {
                    comp.put("type", normalizeCanonicalTypeName(asIdentOrString(e.getValue())));
                } else {
                    comp.put(e.getKey(), lowerValue(e.getValue()));
                }
            }
            return comp;
        }
        return lowerValue(val);
    }

    private String normalizeCanonicalTypeName(String rawName) {
        return protocolTypeAliases.getOrDefault(rawName, rawName);
    }

    private FlowState lowerMatchStage(
        PipelineDecl enclosingPipeline,
        MatchStage match,
        FlowState inState,
        Optional<FlowState> nextExpected,
        boolean isLastStage,
        List<Map<String, Object>> stepsOut,
        List<Map<String, Object>> deferredTailRecurses,
        Set<String> seenStepNames,
        boolean allowPerItemInput
    ) {
        String declaredMatchType = renderTypeRefName(match.matchType());
        if (!matchesIncomingFlow(declaredMatchType, inState)) {
            throw new TplDiagnosticException(match.matchType().span(),
                "match declares union '" + declaredMatchType
                    + "', but incoming flow type is '"
                    + (inState.liveTypes().size() == 1 ? inState.typeName() : inState.liveTypes()) + "'");
        }
        boolean matchInStreaming = resolveIncomingStreaming(declaredMatchType, inState, match.matchType().span());
        Map<String, Boolean> carriedOver = remainingLiveShapes(inState, declaredMatchType);
        if (!(allowPerItemInput && matchInStreaming && !match.matchType().streaming())
            && match.matchType().streaming() != matchInStreaming) {
            throw new TplDiagnosticException(match.matchType().span(),
                "match declares " + (match.matchType().streaming() ? "streaming ('*')" : "non-streaming")
                    + " union '" + declaredMatchType + "', contradicting incoming flow shape");
        }
        TypeDecl inputDecl = typesByName.get(declaredMatchType);
        if (!(inputDecl instanceof UnionDecl union)) {
            throw new TplDiagnosticException(match.span(),
                "match requires a declared union input, but '" + declaredMatchType + "' is not a declared union");
        }

        Map<String, UnionVariantDecl> variantsByDisc = new LinkedHashMap<>();
        for (UnionVariantDecl v : union.variants()) {
            variantsByDisc.put(v.discriminator(), v);
        }

        Set<String> covered = new LinkedHashSet<>();
        boolean hasBypassOrTerminalPassThrough = match.arms().stream()
            .anyMatch(a -> a.body() instanceof BypassArm || (a.body() instanceof TerminalArm t && t.flow().isEmpty()));

        Optional<String> targetUnionOpt = match.explicitTargetUnion()
            .map(this::renderTypeRefName)
            .or(() -> nextExpected.map(FlowState::typeName).filter(this::isUnionType));

        Map<String, Boolean> armOutputShapes = new LinkedHashMap<>();
        int stepsBeforeMatch = stepsOut.size() + deferredTailRecurses.size();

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
                case BypassArm ignored -> recordLiveShape(armOutputShapes, variantPayloadType, matchInStreaming, arm.span());
                case TerminalArm term -> {
                    TypeRef encOutRef = enclosingPipeline.outputType();
                    String enclosingOutput = renderTypeRefName(encOutRef);
                    if (term.flow().isPresent()) {
                        FlowChain termFlow = term.flow().orElseThrow();
                        boolean singleRecurse = termFlow.stages().size() == 1
                            && termFlow.stages().get(0) instanceof StepStage ss
                            && isSelfRecursion(ss);
                        Optional<UnionAcceptHint> termHint = singleRecurse
                            ? Optional.of(new UnionAcceptHint(union.name(), variantPayloadType))
                            : hint;
                        FlowState termEnd = lowerFlow(
                            enclosingPipeline,
                            termFlow,
                            new FlowState(variantPayloadType, matchInStreaming),
                            termHint,
                            Optional.of(new FlowState(enclosingOutput, encOutRef.streaming())),
                            stepsOut,
                            deferredTailRecurses,
                            seenStepNames,
                            true,
                            matchInStreaming);
                        if (termEnd != null) {
                            for (var liveEntry : termEnd.liveTypeShapes().entrySet()) {
                                String liveType = liveEntry.getKey();
                                boolean liveStreaming = liveEntry.getValue();
                                if (!liveType.equals(enclosingOutput)
                                    && !isVariantOfUnion(liveType, enclosingOutput)) {
                                    throw new TplDiagnosticException(arm.span(),
                                        "Terminal match arm '" + arm.variantName() + "' produces '" + liveType
                                            + "', which does not match enclosing pipeline '" + enclosingPipeline.name()
                                            + "' output '" + enclosingOutput + "'");
                                }
                                if (liveStreaming != encOutRef.streaming()) {
                                    throw new TplDiagnosticException(arm.span(),
                                        "Terminal match arm '" + arm.variantName() + "' produces "
                                            + (liveStreaming ? "streaming ('*')" : "non-streaming")
                                            + " shape for '" + liveType
                                            + "', which does not match enclosing pipeline '" + enclosingPipeline.name()
                                            + "' output '" + enclosingOutput + (encOutRef.streaming() ? "*" : "") + "'");
                                }
                            }
                        }
                    } else {
                        if (!variantPayloadType.equals(enclosingOutput)
                            && !isVariantOfUnion(variantPayloadType, enclosingOutput)) {
                            throw new TplDiagnosticException(arm.span(),
                                "Terminal pass-through arm '" + arm.variantName() + "' yields '" + variantPayloadType
                                    + "', which does not match enclosing pipeline '" + enclosingPipeline.name()
                                    + "' output '" + enclosingOutput + "'");
                        }
                        if (matchInStreaming != encOutRef.streaming()) {
                            throw new TplDiagnosticException(arm.span(),
                                "Terminal pass-through arm '" + arm.variantName() + "' yields "
                                    + (matchInStreaming ? "streaming ('*')" : "non-streaming")
                                    + " shape, which does not match enclosing pipeline '" + enclosingPipeline.name()
                                    + "' output '" + enclosingOutput + (encOutRef.streaming() ? "*" : "") + "'");
                        }
                    }
                }
                case FlowArm flowArm -> {
                    Optional<FlowState> armExpected;
                    if (arm.explicitOutputType().isPresent()) {
                        TypeRef explicit = arm.explicitOutputType().orElseThrow();
                        boolean armOutStream = explicit.streaming();
                        armExpected = Optional.of(new FlowState(renderTypeRefName(explicit), armOutStream));
                    } else if (targetUnionOpt.isPresent()) {
                        armExpected = Optional.empty();
                    } else {
                        armExpected = nextExpected.map(fs ->
                            matchInStreaming && fs.streaming()
                                ? new FlowState(fs.typeName(), false)
                                : fs);
                    }
                    FlowState armEnd = lowerFlow(
                        enclosingPipeline,
                        flowArm.flow(),
                        new FlowState(variantPayloadType, matchInStreaming),
                        hint,
                        armExpected,
                        stepsOut,
                        deferredTailRecurses,
                        seenStepNames,
                        false,
                        matchInStreaming);
                    if (armEnd != null) {
                        for (var liveEntry : armEnd.liveTypeShapes().entrySet()) {
                            recordLiveShape(armOutputShapes, liveEntry.getKey(), liveEntry.getValue(), arm.span());
                        }
                    }
                }
            }
        }

        List<String> missing = new ArrayList<>();
        for (String disc : variantsByDisc.keySet()) {
            if (!covered.contains(disc)) {
                missing.add(disc);
            }
        }
        if (!missing.isEmpty()) {
            throw new TplDiagnosticException(match.span(),
                "Non-exhaustive match on union '" + union.name() + "'; missing variant(s): "
                    + String.join(", ", missing));
        }

        if (armOutputShapes.isEmpty() && carriedOver.isEmpty()) {
            TypeRef encOut = enclosingPipeline.outputType();
            return new FlowState(renderTypeRefName(encOut), encOut.streaming());
        }

        boolean emittedSteps = (stepsOut.size() + deferredTailRecurses.size()) > stepsBeforeMatch;
        Optional<String> preservedCarrier = emittedSteps
            ? Optional.empty()
            : inState.carrierUnion().or(() -> carriedOver.isEmpty() ? Optional.of(union.name()) : Optional.empty());

        if (match.explicitTargetUnion().isPresent()) {
            TypeRef explicitTarget = match.explicitTargetUnion().orElseThrow();
            String targetUnion = renderTypeRefName(explicitTarget);
            validateAllFitUnion(match.span(), armOutputShapes.keySet(), targetUnion);
            Boolean convergedArmStreaming = null;
            for (boolean armStream : armOutputShapes.values()) {
                convergedArmStreaming = mergeStreaming(convergedArmStreaming, armStream, match.span());
            }
            boolean armsStreaming = convergedArmStreaming != null ? convergedArmStreaming : matchInStreaming;
            if (explicitTarget.streaming() && !armsStreaming) {
                throw new TplDiagnosticException(match.span(),
                    "Match to streaming target '" + targetUnion + "*' requires a streaming arm result");
            }
            boolean outStreaming = armsStreaming;
            FlowState merged = mergeProducedFlow(carriedOver, targetUnion, outStreaming, match.span());
            if (preservedCarrier.isPresent() && carriedOver.isEmpty()) {
                return new FlowState(merged.typeName(), merged.streaming(), merged.liveTypeShapes(), preservedCarrier);
            }
            return merged;
        }

        Map<String, Boolean> mergedShapes = new LinkedHashMap<>(carriedOver);
        for (var entry : armOutputShapes.entrySet()) {
            recordLiveShape(mergedShapes, entry.getKey(), entry.getValue(), match.span());
        }
        if (mergedShapes.size() == 1) {
            var only = mergedShapes.entrySet().iterator().next();
            return new FlowState(only.getKey(), only.getValue(), mergedShapes, preservedCarrier);
        }
        if (targetUnionOpt.isPresent()) {
            String targetUnion = targetUnionOpt.orElseThrow();
            Set<String> targetVariants = unionVariantPayloads(targetUnion);
            boolean allFit = mergedShapes.keySet().stream().allMatch(t -> t.equals(targetUnion) || targetVariants.contains(t));
            if (allFit) {
                Boolean converged = null;
                for (boolean s : mergedShapes.values()) {
                    converged = mergeStreaming(converged, s, match.span());
                }
                boolean outStreaming = converged != null ? converged : matchInStreaming;
                return new FlowState(targetUnion, outStreaming, Map.of(targetUnion, outStreaming), preservedCarrier);
            }
        }
        var firstEntry = mergedShapes.entrySet().iterator().next();
        FlowState multiState = new FlowState(firstEntry.getKey(), firstEntry.getValue(), mergedShapes, preservedCarrier);
        if (!isLastStage && nextExpected.isPresent()
            && matchesIncomingFlow(nextExpected.orElseThrow().typeName(), multiState)) {
            return multiState;
        }
        if (targetUnionOpt.isPresent()) {
            String targetUnion = targetUnionOpt.orElseThrow();
            validateAllFitUnion(match.span(), mergedShapes.keySet(), targetUnion);
            Boolean converged = null;
            for (boolean s : mergedShapes.values()) {
                converged = mergeStreaming(converged, s, match.span());
            }
            boolean outStreaming = converged != null ? converged : matchInStreaming;
            return new FlowState(targetUnion, outStreaming, Map.of(targetUnion, outStreaming), preservedCarrier);
        }
        throw new TplDiagnosticException(match.span(),
            "Heterogeneous match arm output types " + mergedShapes.keySet()
                + " require an explicit target union (e.g. 'match " + union.name()
                + " to TargetUnion') so wire identity stays explicit");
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

    private boolean isAssignableToUnion(String candidateType, String possibleUnionName) {
        return isAssignableToUnion(candidateType, possibleUnionName, new LinkedHashSet<>());
    }

    private boolean isAssignableToUnion(String candidateType, String possibleUnionName, Set<String> visited) {
        if (!visited.add(possibleUnionName)) {
            return false;
        }
        if (!(typesByName.get(possibleUnionName) instanceof UnionDecl union)) {
            return false;
        }
        for (UnionVariantDecl v : union.variants()) {
            String payload = renderTypeRefName(v.payloadType());
            if (payload.equals(candidateType) || isAssignableToUnion(candidateType, payload, visited)) {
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
                "Match arms cannot mix streaming ('*') and non-streaming shapes");
        }
        return existing;
    }

    private String resolveStepName(StepStage step, String inputType) {
        if (step.explicitName().isPresent()) {
            return step.explicitName().orElseThrow();
        }
        return switch (step.kind()) {
            case QUERY -> {
                ResolvedOperationTarget resolved = resolveOperationTarget(step, false);
                String conn = resolved.connector().orElse("query");
                String op = resolved.operation().orElse("execute");
                yield TplNaming.deriveOperationStepName(conn, op);
            }
            case COMMAND -> {
                ResolvedOperationTarget resolved = resolveOperationTarget(step, true);
                Optional<String> conn = resolved.connector();
                String op = resolved.operation().orElse("execute");
                yield conn.map(c -> TplNaming.deriveOperationStepName(c, op))
                    .orElseGet(() -> TplNaming.deriveStepName(op));
            }
            case DYNAMIC -> {
                String from = step.usingTarget().or(() -> stringArg(step.params(), "from")).orElse("dynamic");
                yield "Invoke " + from;
            }
            case PIPELINE -> {
                String target = step.usingTarget().orElse("pipeline");
                yield "self".equals(target) ? "Recurse" : TplNaming.deriveStepName(target);
            }
            case STEP -> step.usingTarget()
                .map(TplNaming::deriveStepName)
                .orElseGet(() -> TplNaming.deriveVerbTypeStepName(step.verb(), inputType));
        };
    }

    private void validatePluginDeclared(PluginRef pref) {
        if (!pluginsByName.containsKey(pref.pluginName())) {
            throw new TplDiagnosticException(pref.span(),
                "Unknown plugin '" + pref.pluginName() + "' (declare 'plugin " + pref.pluginName() + " = ...')");
        }
    }

    private Map<String, Object> lowerPluginsAsAspects() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Set<String>> afterSteps = new LinkedHashMap<>();
        Map<String, Set<String>> ingressSteps = new LinkedHashMap<>();

        for (PluginAttachment att : pluginAttachments) {
            String attToken = TplNaming.normalizeStepToken(att.stepName());
            for (PipelineStepRecord candidate : loweredSteps) {
                if (!candidate.normalizedToken().equals(attToken)) {
                    continue;
                }
                boolean alsoAttached = pluginAttachments.stream().anyMatch(other ->
                    other.ingress() == att.ingress()
                        && other.pluginName().equals(att.pluginName())
                        && other.pipelineName().equals(candidate.pipelineName())
                        && other.stepName().equals(candidate.stepName()));
                if (!alsoAttached) {
                    throw new TplDiagnosticException(att.span(),
                        "Plugin 'and " + att.pluginName()
                            + "' on step '" + att.stepName() + "' in pipeline '" + att.pipelineName()
                            + "' would also match step '" + candidate.stepName() + "' in pipeline '"
                            + candidate.pipelineName()
                            + "' because v3 aspect targetSteps are matched globally by step name; "
                            + "give one of the steps a distinct 'as \"...\"' name");
                }
            }
            if (att.ingress()) {
                ingressSteps.computeIfAbsent(att.pluginName(), k -> new LinkedHashSet<>()).add(att.stepName());
            } else {
                afterSteps.computeIfAbsent(att.pluginName(), k -> new LinkedHashSet<>()).add(att.stepName());
            }
        }

        for (PluginDecl decl : program.plugins()) {
            Set<String> after = afterSteps.getOrDefault(decl.name(), Set.of());
            Set<String> ingress = ingressSteps.getOrDefault(decl.name(), Set.of());
            if (!after.isEmpty() && !ingress.isEmpty()) {
                out.put(decl.name(), buildAspectEntry(decl, "AFTER_STEP", List.copyOf(after)));
                String ingressKey = decl.name() + "-ingress";
                if (pluginsByName.containsKey(ingressKey) || out.containsKey(ingressKey)) {
                    throw new TplDiagnosticException(decl.span(),
                        "Plugin '" + decl.name() + "' is attached to both ingress and steps, colliding with plugin name '"
                            + ingressKey + "'");
                }
                out.put(ingressKey, buildAspectEntry(decl, "BEFORE_STEP", List.copyOf(ingress)));
            } else if (!ingress.isEmpty()) {
                out.put(decl.name(), buildAspectEntry(decl, "BEFORE_STEP", List.copyOf(ingress)));
            } else {
                out.put(decl.name(), buildAspectEntry(decl, "AFTER_STEP", List.copyOf(after)));
            }
        }
        return out;
    }

    private Map<String, Object> buildAspectEntry(PluginDecl decl, String defaultPosition, List<String> targets) {
        Map<String, Object> rawCfg = new LinkedHashMap<>(lowerValueMap(decl.config()));
        Object enabledVal = rawCfg.remove("enabled");
        Object scopeVal = rawCfg.remove("scope");
        Object positionVal = rawCfg.remove("position");
        Object orderVal = rawCfg.remove("order");

        String effectiveScope = scopeVal != null
            ? String.valueOf(scopeVal).toUpperCase(Locale.ROOT)
            : (targets.isEmpty() && rawCfg.containsKey("targetTypes") ? "GLOBAL" : "STEPS");
        String effectivePosition = positionVal != null
            ? String.valueOf(positionVal).toUpperCase(Locale.ROOT)
            : defaultPosition;

        Map<String, Object> aspect = new LinkedHashMap<>();
        aspect.put("enabled", enabledVal != null ? enabledVal : true);
        aspect.put("scope", effectiveScope);
        aspect.put("position", effectivePosition);
        if (orderVal != null) {
            aspect.put("order", orderVal);
        }
        if (!targets.isEmpty()) {
            rawCfg.put("targetSteps", targets);
        }
        rawCfg.put("pluginImplementationClass", resolveJavaSymbol(decl.implementationClass(), decl.span()));
        aspect.put("config", rawCfg);
        return aspect;
    }

    private String resolveJavaSymbol(String symbol, SourceSpan span) {
        return resolveJavaSymbol(symbol, span, Optional.empty());
    }

    private String resolveJavaSymbol(String symbol, SourceSpan span, Optional<String> fallbackPkg) {
        if (symbol.contains(".")) {
            return symbol;
        }
        String explicit = explicitJavaBindings.get(symbol);
        if (explicit != null) {
            return explicit;
        }
        String boundType = javaTypeByCanonicalName.get(symbol);
        if (boundType != null) {
            return boundType;
        }
        if (fallbackPkg.isPresent()) {
            return fallbackPkg.orElseThrow() + "." + symbol;
        }
        if (program.modulePackage().isPresent()) {
            return program.modulePackage().orElseThrow() + "." + symbol;
        }
        return symbol;
    }

    private static boolean isSelfRecursion(StepStage step) {
        return step.kind() == StepKind.PIPELINE && "self".equals(step.usingTarget().orElse(""));
    }

    private static boolean isHandledParam(StepKind kind, String key) {
        if ("capture".equals(key) || "inboundMapper".equals(key) || "outboundMapper".equals(key)
            || "streaming".equals(key) || "sideEffect".equals(key) || "java".equals(key)) {
            return true;
        }
        return switch (kind) {
            case STEP -> "service".equals(key);
            case QUERY -> Set.of("using", "operation", "op", "operationVersion", "version").contains(key);
            case COMMAND -> Set.of(
                "using", "operation", "op", "operationVersion", "version",
                "id", "commandIdGenerator", "duplicates", "duplicatePolicy", "policy").contains(key);
            case DYNAMIC -> "from".equals(key);
            case PIPELINE -> false;
        };
    }

    private static boolean booleanParam(Map<String, ValueExpr> params, String key) {
        ValueExpr val = params.get(key);
        if (val == null) {
            return false;
        }
        if (val instanceof BoolVal b) {
            return b.value();
        }
        throw new TplDiagnosticException(val.span(), "Parameter '" + key + "' must be a boolean (true or false)");
    }

    private static Optional<String> stringArg(Map<String, ValueExpr> args, String key) {
        ValueExpr v = args.get(key);
        if (v == null) {
            return Optional.empty();
        }
        return Optional.of(asIdentOrString(v));
    }

    private static int resolveOperationVersion(StepStage step) {
        Optional<Integer> explicitOpVersion = positiveIntArg(step.params(), "operationVersion");
        Optional<Integer> explicitVersion = positiveIntArg(step.params(), "version");
        if (step.operationVersion().isPresent()) {
            int version = step.operationVersion().orElseThrow();
            if (version < 1) {
                throw new TplDiagnosticException(step.span(),
                    "Operation version must be a positive integer, got " + version);
            }
            if (explicitOpVersion.isPresent() && explicitOpVersion.orElseThrow() != version) {
                throw new TplDiagnosticException(step.params().get("operationVersion").span(),
                    "Conflicting operation version: '@" + version + "' vs operationVersion = "
                        + explicitOpVersion.orElseThrow());
            }
            if (explicitVersion.isPresent() && explicitVersion.orElseThrow() != version) {
                throw new TplDiagnosticException(step.params().get("version").span(),
                    "Conflicting operation version: '@" + version + "' vs version = "
                        + explicitVersion.orElseThrow());
            }
            return version;
        }
        if (explicitOpVersion.isPresent() && explicitVersion.isPresent()
            && !explicitOpVersion.orElseThrow().equals(explicitVersion.orElseThrow())) {
            throw new TplDiagnosticException(step.params().get("version").span(),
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

    private String renderTypeRefName(TypeRef ref) {
        if (ref.protocolContribution()) {
            return "<" + ref.name() + ">";
        }
        return protocolTypeAliases.getOrDefault(ref.name(), ref.name());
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
                            + "(...)' does not accept positional arguments; use named parameters");
                }
                Map<String, Object> map = new LinkedHashMap<>();
                map.put("type", c.callee());
                c.namedArgs().forEach((k, v) -> map.put(k, lowerValue(v)));
                yield map;
            }
            case CompletionVal comp -> Map.of(
                "type", comp.payloadType(),
                "projector", resolveJavaSymbol(comp.projectorRef(), comp.span()));
            case IncludeVal inc -> throw new TplDiagnosticException(inc.span(),
                "Unresolved include(\"" + inc.relativePath() + "\")");
        };
    }
}
