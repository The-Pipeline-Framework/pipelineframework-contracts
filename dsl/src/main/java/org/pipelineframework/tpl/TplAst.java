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
 * Immutable AST records for The Pipeline Language ({@code .tpl}), including Slice 2 pure inline
 * expressions (ADR-0097) and Slice 3 structured parallel fork-join (ADR-0098).
 */
public final class TplAst {

    private TplAst() {
    }

    /** Parsed single {@code .tpl} source file. */
    public record TplFile(
        String resource,
        SourceSpan span,
        Optional<String> modulePackage,
        Optional<AppDecl> app,
        Optional<RuntimeDecl> runtime,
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
            Objects.requireNonNull(runtime, "runtime");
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

    public record AppDecl(
        String appName,
        Optional<String> transport,
        Optional<String> platform,
        SourceSpan span
    ) {
    }

    /** Application-level placement defaults. */
    public record RuntimeDecl(String layout, SourceSpan span) {
    }

    public record ImportDecl(String relativePath, SourceSpan span) {
    }

    public record JavaBindDecl(
        String target,
        boolean protocolContribution,
        Optional<String> alias,
        String javaClass,
        SourceSpan span
    ) {
    }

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

    public record RepresentationDecl(
        String key,
        Map<String, ValueExpr> config,
        SourceSpan span
    ) {
        public RepresentationDecl {
            config = Collections.unmodifiableMap(new LinkedHashMap<>(config));
        }
    }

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

    public record PluginRef(String pluginName, SourceSpan span) {
    }

    public record FlowChain(List<Stage> stages, SourceSpan span) {
        public FlowChain {
            stages = List.copyOf(stages);
        }
    }

    public sealed interface Stage
        permits StepStage, MatchStage, ProjectStage, RouteStage, GuardStage, ParallelStage {
        Optional<TypeRef> inputType();
        SourceSpan span();
    }

    public enum StepKind {
        STEP,
        QUERY,
        COMMAND,
        PIPELINE,
        DYNAMIC
    }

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

    public record MatchArm(
        String variantName,
        Optional<TypeRef> explicitOutputType,
        ArmBody body,
        SourceSpan span
    ) {
    }

    public sealed interface ArmBody permits BypassArm, FlowArm, TerminalArm {
        SourceSpan span();
    }

    public record BypassArm(SourceSpan span) implements ArmBody {
    }

    public record FlowArm(FlowChain flow, SourceSpan span) implements ArmBody {
    }

    public record TerminalArm(Optional<FlowChain> flow, SourceSpan span) implements ArmBody {
    }

    /**
     * Inline pure projection or list-to-stream explode stage (ADR-0097):
     * {@code <verb> <InputType>[*]: <PureExpr>}.
     */
    public record ProjectStage(
        String verb,
        Optional<TypeRef> inputType,
        ExprAst body,
        List<PluginRef> plugins,
        List<StepModifier> modifiers,
        Optional<String> explicitName,
        boolean terminal,
        SourceSpan span
    ) implements Stage {
        public ProjectStage {
            plugins = List.copyOf(plugins);
            modifiers = List.copyOf(modifiers);
        }
    }

    /**
     * Inline pure total routing stage (ADR-0097):
     * {@code route <InputType>[*] [to <TargetUnion>]} with indented {@code when ...:} and {@code otherwise:}.
     */
    public record RouteStage(
        Optional<TypeRef> inputType,
        Optional<TypeRef> explicitTargetType,
        List<RouteBranch> branches,
        ExprAst otherwise,
        List<PluginRef> plugins,
        List<StepModifier> modifiers,
        Optional<String> explicitName,
        boolean terminal,
        SourceSpan span
    ) implements Stage {
        public RouteStage {
            branches = List.copyOf(branches);
            plugins = List.copyOf(plugins);
            modifiers = List.copyOf(modifiers);
        }
    }

    /** Conditional branch inside {@link RouteStage} or {@link WhenExprAst}. */
    public record RouteBranch(ExprAst condition, ExprAst result, SourceSpan span) {
    }

    /**
     * Inline pure guard / item-reject stage (ADR-0097):
     * {@code guard <InputType>[*] (when = <pred>, code = "...", reason = <expr>)}.
     */
    public record GuardStage(
        Optional<TypeRef> inputType,
        ExprAst predicate,
        String rejectCode,
        ExprAst rejectReason,
        List<PluginRef> plugins,
        List<StepModifier> modifiers,
        Optional<String> explicitName,
        boolean terminal,
        SourceSpan span
    ) implements Stage {
        public GuardStage {
            plugins = List.copyOf(plugins);
            modifiers = List.copyOf(modifiers);
        }
    }

    /**
     * Structured single-engine parallel fork-join stage (ADR-0098):
     * {@code parallel <InputType>} + indented arms + optional {@code join <JoinType>}.
     */
    public record ParallelStage(
        TypeRef parallelInputType,
        Optional<TypeRef> explicitJoinType,
        List<ParallelArm> arms,
        List<PluginRef> plugins,
        Optional<String> explicitName,
        boolean terminal,
        SourceSpan span
    ) implements Stage {
        public ParallelStage {
            arms = List.copyOf(arms);
            plugins = List.copyOf(plugins);
        }

        @Override
        public Optional<TypeRef> inputType() {
            return Optional.of(parallelInputType);
        }
    }

    /** Single named arm inside {@link ParallelStage}: {@code armName [of ArmOutput]: ...}. */
    public record ParallelArm(
        String armName,
        Optional<TypeRef> explicitOutputType,
        FlowChain flow,
        SourceSpan span
    ) {
    }

    public sealed interface StepModifier permits AwaitModifier {
        SourceSpan span();
    }

    public record AwaitModifier(
        Optional<TypeRef> immediateType,
        Map<String, ValueExpr> params,
        SourceSpan span
    ) implements StepModifier {
        public AwaitModifier {
            params = Collections.unmodifiableMap(new LinkedHashMap<>(params));
        }
    }

    public sealed interface ValueExpr
        permits StringVal, IncludeVal, BoolVal, IntVal, DecimalVal, DurationVal,
                IdentVal, ListVal, MapVal, CallVal, CompletionVal, InlineProjectorVal {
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

    public record CompletionVal(
        String payloadType,
        String projectorRef,
        SourceSpan span
    ) implements ValueExpr {
    }

    /**
     * Inline {@code await} completion projector (ADR-0097):
     * {@code completion = <PayloadType> using <PureExpr>} (with implicit {@code pending} and {@code answer}).
     */
    public record InlineProjectorVal(
        String payloadType,
        String pendingParam,
        String answerParam,
        ExprAst body,
        SourceSpan span
    ) implements ValueExpr {
    }

    // -------------------------------------------------------------------------
    // Pure Inline Expression AST (Slice 2, ADR-0097)
    // -------------------------------------------------------------------------

    public sealed interface ExprAst
        permits VarExpr, FieldExpr, StringExpr, IntExpr, DecimalExpr, BoolExpr, NullExpr, AbsentExpr,
                CoalesceExpr, UnaryExpr, BinaryExpr, CallExpr, RecordExpr, VariantExpr, WhenExprAst {
        SourceSpan span();
    }

    public record VarExpr(String name, SourceSpan span) implements ExprAst {
    }

    public record FieldExpr(ExprAst target, String field, SourceSpan span) implements ExprAst {
    }

    public record StringExpr(String value, SourceSpan span) implements ExprAst {
    }

    public record IntExpr(long value, SourceSpan span) implements ExprAst {
    }

    public record DecimalExpr(String value, SourceSpan span) implements ExprAst {
    }

    public record BoolExpr(boolean value, SourceSpan span) implements ExprAst {
    }

    public record NullExpr(SourceSpan span) implements ExprAst {
    }

    public record AbsentExpr(SourceSpan span) implements ExprAst {
    }

    public record CoalesceExpr(ExprAst primary, ExprAst fallback, SourceSpan span) implements ExprAst {
    }

    public record UnaryExpr(String op, ExprAst operand, SourceSpan span) implements ExprAst {
    }

    public record BinaryExpr(String op, ExprAst left, ExprAst right, SourceSpan span) implements ExprAst {
    }

    public record CallExpr(String callee, List<ExprAst> args, SourceSpan span) implements ExprAst {
        public CallExpr {
            args = List.copyOf(args);
        }
    }

    public record RecordExpr(Optional<String> typeName, Map<String, ExprAst> fields, SourceSpan span) implements ExprAst {
        public RecordExpr {
            fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
        }
    }

    public record VariantExpr(String discriminator, ExprAst payload, SourceSpan span) implements ExprAst {
    }

    public record WhenExprAst(List<RouteBranch> branches, ExprAst otherwise, SourceSpan span) implements ExprAst {
        public WhenExprAst {
            branches = List.copyOf(branches);
        }
    }
}
