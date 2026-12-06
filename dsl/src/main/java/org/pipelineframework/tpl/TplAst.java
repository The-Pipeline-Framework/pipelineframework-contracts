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

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.pipelineframework.config.source.SourceSpan;

/**
 * Immutable AST records for The Pipeline Language ({@code .tpl}).
 */
public final class TplAst {

    private TplAst() {
    }

    /**
     * Parsed single {@code .tpl} source file.
     */
    public record TplFile(
        String resource,
        SourceSpan span,
        Optional<String> modulePackage,
        Optional<AppDecl> app,
        List<ImportDecl> imports,
        List<JavaBindDecl> javaBindings,
        List<ConnectorDecl> connectors,
        List<BoundaryDecl> sources,
        List<BoundaryDecl> publishes,
        List<HttpPayloadDecl> httpPayloads,
        List<RepresentationDecl> representations,
        List<PluginDecl> plugins,
        List<BlockUseDecl> blockUses,
        List<TypeDecl> types,
        List<PipelineDecl> pipelines
    ) {
        public TplFile {
            Objects.requireNonNull(resource, "resource");
            Objects.requireNonNull(span, "span");
            Objects.requireNonNull(modulePackage, "modulePackage");
            Objects.requireNonNull(app, "app");
            imports = List.copyOf(imports);
            javaBindings = List.copyOf(javaBindings);
            connectors = List.copyOf(connectors);
            sources = List.copyOf(sources);
            publishes = List.copyOf(publishes);
            httpPayloads = List.copyOf(httpPayloads);
            representations = List.copyOf(representations);
            plugins = List.copyOf(plugins);
            blockUses = List.copyOf(blockUses);
            types = List.copyOf(types);
            pipelines = List.copyOf(pipelines);
        }
    }

    /** Application header: {@code app "Name" via rest on function}. */
    public record AppDecl(
        String appName,
        Optional<String> transport,
        Optional<String> platform,
        SourceSpan span
    ) {
    }

    /** Relative {@code .tpl} module import: {@code import ./types/github.tpl}. */
    public record ImportDecl(String relativePath, SourceSpan span) {
    }

    /**
     * Explicit Java binding: {@code bind <tpf.graphql.GraphQlQueryRequest> = java org.example.GraphQlQueryRequest}
     * or {@code bind ChatState = java org.example.ChatState}
     * or {@code bind CanonicalizeService = java org.example.CanonicalizeService}.
     */
    public record JavaBindDecl(
        String target,
        boolean protocolContribution,
        Optional<String> alias,
        String javaClass,
        SourceSpan span
    ) {
    }

    /** Connector binding declaration: {@code connector github = github.publicpulls@1 (...)}. */
    public record ConnectorDecl(
        String name,
        String provider,
        int version,
        Map<String, ValueExpr> config,
        SourceSpan span
    ) {
        public ConnectorDecl {
            config = Collections.unmodifiableMap(new LinkedHashMap<>(config));
        }
    }

    /** Source or publish boundary declaration. */
    public record BoundaryDecl(
        String name,
        String kind,
        String provider,
        Map<String, ValueExpr> config,
        SourceSpan span
    ) {
        public BoundaryDecl {
            config = Collections.unmodifiableMap(new LinkedHashMap<>(config));
        }
    }

    /** HTTP payload upload/download boundary declaration. */
    public record HttpPayloadDecl(
        String name,
        String direction,
        String objectName,
        Map<String, ValueExpr> config,
        SourceSpan span
    ) {
        public HttpPayloadDecl {
            config = Collections.unmodifiableMap(new LinkedHashMap<>(config));
        }
    }

    /** Top-level representation provider configuration: {@code representation <key> (<params>)}. */
    public record RepresentationDecl(
        String key,
        Map<String, ValueExpr> config,
        SourceSpan span
    ) {
        public RepresentationDecl {
            config = Collections.unmodifiableMap(new LinkedHashMap<>(config));
        }
    }

    /** Plugin declaration: {@code plugin persist = org.pipelineframework.plugin.persistence.PersistenceService (...)}. */
    public record PluginDecl(
        String name,
        String implementationClass,
        Map<String, ValueExpr> config,
        SourceSpan span
    ) {
        public PluginDecl {
            config = Collections.unmodifiableMap(new LinkedHashMap<>(config));
        }
    }

    /** Packaged block binding: {@code use block ns/name as alias} with indented {@code bind ...} lines. */
    public record BlockUseDecl(
        String qualifiedId,
        Optional<String> alias,
        Map<String, ValueExpr> bindings,
        SourceSpan span
    ) {
        public BlockUseDecl {
            bindings = Collections.unmodifiableMap(new LinkedHashMap<>(bindings));
        }
    }

    /** Canonical type reference inside a field, alias, wrapper, union variant, or pipeline flow. */
    public record TypeRef(
        String name,
        boolean protocolContribution,
        boolean repeated,
        Optional<Integer> minItems,
        Optional<Integer> maxItems,
        boolean nullable,
        boolean streaming,
        SourceSpan span
    ) {
        public TypeRef(
            String name,
            boolean protocolContribution,
            boolean repeated,
            Optional<Integer> minItems,
            Optional<Integer> maxItems,
            boolean nullable,
            SourceSpan span
        ) {
            this(name, protocolContribution, repeated, minItems, maxItems, nullable, false, span);
        }
    }

    /** Record field declaration. */
    public record FieldDecl(
        String name,
        boolean optionalPresence,
        TypeRef type,
        Map<String, ValueExpr> constraints,
        SourceSpan span
    ) {
        public FieldDecl {
            constraints = Collections.unmodifiableMap(new LinkedHashMap<>(constraints));
        }
    }

    /** External representation mapping clause: {@code mapping persistence to Entity via Mapper (options...)} or {@code mapping http.op.response (options...)}. */
    public record MappingDecl(
        String surface,
        Optional<String> targetClass,
        Optional<String> mapperClass,
        Map<String, ValueExpr> options,
        SourceSpan span
    ) {
        public MappingDecl {
            options = Collections.unmodifiableMap(new LinkedHashMap<>(options));
        }

        public MappingDecl(String surface, String targetClass, Optional<String> mapperClass, SourceSpan span) {
            this(surface, Optional.of(targetClass), mapperClass, Map.of(), span);
        }
    }

    /** Sealed canonical v3 type declaration. */
    public sealed interface TypeDecl permits RecordDecl, WrapDecl, AliasDecl, UnionDecl {
        String name();
        Optional<String> javaClass();
        SourceSpan span();
    }

    public record RecordDecl(
        String name,
        List<FieldDecl> fields,
        Optional<String> javaClass,
        List<MappingDecl> mappings,
        SourceSpan span
    ) implements TypeDecl {
        public RecordDecl {
            fields = List.copyOf(fields);
            mappings = List.copyOf(mappings);
        }
    }

    public record WrapDecl(
        String name,
        TypeRef wrappedType,
        Map<String, ValueExpr> constraints,
        Optional<String> javaClass,
        List<MappingDecl> mappings,
        SourceSpan span
    ) implements TypeDecl {
        public WrapDecl {
            constraints = Collections.unmodifiableMap(new LinkedHashMap<>(constraints));
            mappings = List.copyOf(mappings);
        }
    }

    public record AliasDecl(
        String name,
        TypeRef targetType,
        Optional<String> javaClass,
        SourceSpan span
    ) implements TypeDecl {
    }

    public record UnionVariantDecl(
        String discriminator,
        TypeRef payloadType,
        SourceSpan span
    ) {
    }

    public record UnionDecl(
        String name,
        List<UnionVariantDecl> variants,
        Optional<String> javaClass,
        List<MappingDecl> mappings,
        SourceSpan span
    ) implements TypeDecl {
        public UnionDecl {
            variants = List.copyOf(variants);
            mappings = mappings == null ? List.of() : List.copyOf(mappings);
        }
    }

    /** Physical input or output boundary attached to a root pipeline. */
    public record PipelineBoundary(
        String kind,
        String target,
        Optional<String> mapper,
        Optional<String> javaType,
        Map<String, ValueExpr> options,
        SourceSpan span
    ) {
        public PipelineBoundary {
            options = Collections.unmodifiableMap(new LinkedHashMap<>(options));
        }
    }

    /**
     * Pipeline definition ({@code pipeline of <OutputType>[*]: <name> [and <plugin>]*}).
     * The pipeline's input type is inferred from the first stage of {@code flow}.
     */
    public record PipelineDecl(
        String name,
        TypeRef outputType,
        List<PluginRef> ingressPlugins,
        Optional<PipelineBoundary> inputBoundary,
        Optional<PipelineBoundary> outputBoundary,
        FlowChain flow,
        SourceSpan span
    ) {
        public PipelineDecl {
            ingressPlugins = List.copyOf(ingressPlugins);
        }
    }

    /** Plugin attachment reference: {@code and persist}. */
    public record PluginRef(String pluginName, SourceSpan span) {
    }

    /** Ordered sequence of stages. */
    public record FlowChain(List<Stage> stages, SourceSpan span) {
        public FlowChain {
            stages = List.copyOf(stages);
        }
    }

    /** Stage inside a {@link FlowChain}. */
    public sealed interface Stage permits StepStage, MatchStage {
        Optional<TypeRef> inputType();
        SourceSpan span();
    }

    /** Semantic stage kind for a {@link StepStage}. */
    public enum StepKind {
        STEP,
        QUERY,
        COMMAND,
        PIPELINE,
        DYNAMIC
    }

    /**
     * Single pipeline step in {@code <verb> <InputType>[*] [using <target>] [via <mapper>] [and <plugin>]* [(params)]} form.
     */
    public record StepStage(
        StepKind kind,
        String verb,
        Optional<TypeRef> inputType,
        Optional<String> usingTarget,
        Optional<String> connectorName,
        Optional<String> operationName,
        Optional<Integer> operationVersion,
        Optional<String> viaMapper,
        List<PluginRef> plugins,
        Map<String, ValueExpr> params,
        List<StepModifier> modifiers,
        Optional<String> explicitName,
        boolean terminal,
        SourceSpan span
    ) implements Stage {
        public StepStage {
            plugins = List.copyOf(plugins);
            params = Collections.unmodifiableMap(new LinkedHashMap<>(params));
            modifiers = List.copyOf(modifiers);
        }
    }

    /** Exhaustive structural union match stage: {@code match <UnionType>[*] [to <TargetUnion>[*]]}. */
    public record MatchStage(
        TypeRef matchType,
        Optional<TypeRef> explicitTargetUnion,
        List<MatchArm> arms,
        SourceSpan span
    ) implements Stage {
        public MatchStage {
            arms = List.copyOf(arms);
        }

        @Override
        public Optional<TypeRef> inputType() {
            return Optional.of(matchType);
        }
    }

    /** Single arm inside a {@link MatchStage}: {@code variant [of OutputType]: ...}. */
    public record MatchArm(
        String variantName,
        Optional<TypeRef> explicitOutputType,
        ArmBody body,
        SourceSpan span
    ) {
    }

    /** Body of a {@link MatchArm}. */
    public sealed interface ArmBody permits BypassArm, FlowArm, TerminalArm {
        SourceSpan span();
    }

    public record BypassArm(SourceSpan span) implements ArmBody {
    }

    public record FlowArm(FlowChain flow, SourceSpan span) implements ArmBody {
    }

    public record TerminalArm(Optional<FlowChain> flow, SourceSpan span) implements ArmBody {
    }

    /** Modifier attached to a {@link StepStage}. */
    public sealed interface StepModifier permits AwaitModifier {
        SourceSpan span();
    }

    /** Await modifier: {@code await <ImmediateType> (timeout = 30m, ...)}. */
    public record AwaitModifier(
        Optional<TypeRef> immediateType,
        Map<String, ValueExpr> params,
        SourceSpan span
    ) implements StepModifier {
        public AwaitModifier {
            params = Collections.unmodifiableMap(new LinkedHashMap<>(params));
        }
    }

    /** Structured configuration and parameter literal values. */
    public sealed interface ValueExpr
        permits StringVal, IncludeVal, BoolVal, IntVal, DecimalVal, DurationVal,
                IdentVal, ListVal, MapVal, CallVal, CompletionVal {
        SourceSpan span();
    }

    public record StringVal(String value, SourceSpan span) implements ValueExpr {
    }

    public record IncludeVal(String relativePath, SourceSpan span) implements ValueExpr {
    }

    public record BoolVal(boolean value, SourceSpan span) implements ValueExpr {
    }

    public record IntVal(long value, SourceSpan span) implements ValueExpr {
    }

    public record DecimalVal(String raw, SourceSpan span) implements ValueExpr {
    }

    public record DurationVal(String iso8601, SourceSpan span) implements ValueExpr {
    }

    public record IdentVal(String value, SourceSpan span) implements ValueExpr {
    }

    public record ListVal(List<ValueExpr> items, SourceSpan span) implements ValueExpr {
        public ListVal {
            items = List.copyOf(items);
        }
    }

    public record MapVal(Map<String, ValueExpr> entries, SourceSpan span) implements ValueExpr {
        public MapVal {
            entries = Collections.unmodifiableMap(new LinkedHashMap<>(entries));
        }
    }

    public record CallVal(
        String callee,
        List<ValueExpr> positionalArgs,
        Map<String, ValueExpr> namedArgs,
        SourceSpan span
    ) implements ValueExpr {
        public CallVal {
            positionalArgs = List.copyOf(positionalArgs);
            namedArgs = Collections.unmodifiableMap(new LinkedHashMap<>(namedArgs));
        }
    }

    /** Await completion value: {@code WorkflowRunObservation via ActionsCompletionProjector}. */
    public record CompletionVal(
        String payloadType,
        String projectorRef,
        SourceSpan span
    ) implements ValueExpr {
    }
}
