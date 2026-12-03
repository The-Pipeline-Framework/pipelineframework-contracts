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
        List<JavaImportDecl> javaImports,
        List<ConnectorDecl> connectors,
        List<BoundaryDecl> sources,
        List<BoundaryDecl> publishes,
        List<AspectDecl> aspects,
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
            javaImports = List.copyOf(javaImports);
            connectors = List.copyOf(connectors);
            sources = List.copyOf(sources);
            publishes = List.copyOf(publishes);
            aspects = List.copyOf(aspects);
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

    /** Java symbol or wildcard import: {@code import java org.productset.app.*}. */
    public record JavaImportDecl(String packageOrClass, boolean wildcard, SourceSpan span) {
    }

    /** Connector binding declaration: {@code connector github = github.publicpulls@1 { ... }}. */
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

    /** Aspect declaration: {@code aspect persistence = fqcn { ... }}. */
    public record AspectDecl(
        String name,
        String implementationClass,
        Map<String, ValueExpr> config,
        SourceSpan span
    ) {
        public AspectDecl {
            config = Collections.unmodifiableMap(new LinkedHashMap<>(config));
        }
    }

    /** Packaged block binding: {@code use block ns/name as alias bind { ... }}. */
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

    /** Canonical type reference inside a field, alias, wrapper, or union variant. */
    public record TypeRef(
        String name,
        boolean protocolContribution,
        boolean repeated,
        Optional<Integer> minItems,
        Optional<Integer> maxItems,
        boolean nullable,
        SourceSpan span
    ) {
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

    /** External representation mapping annotation: {@code @mapping(persistence, Entity, via = Mapper)}. */
    public record MappingAnnotation(
        String surface,
        String targetClass,
        Optional<String> mapperClass,
        SourceSpan span
    ) {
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
        List<MappingAnnotation> mappings,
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
        List<MappingAnnotation> mappings,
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
        List<MappingAnnotation> mappings,
        SourceSpan span
    ) implements TypeDecl {
        public UnionDecl {
            variants = List.copyOf(variants);
            mappings = mappings == null ? List.of() : List.copyOf(mappings);
        }

        public UnionDecl(
            String name,
            List<UnionVariantDecl> variants,
            Optional<String> javaClass,
            SourceSpan span
        ) {
            this(name, variants, javaClass, List.of(), span);
        }
    }

    /** Physical input or output boundary attached to {@code pipeline main}. */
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

    /** Pipeline definition ({@code main} for root, any other name for nested/block definitions). */
    public record PipelineDecl(
        String name,
        TypeRef inputType,
        TypeRef outputType,
        Optional<PipelineBoundary> inputBoundary,
        Optional<PipelineBoundary> outputBoundary,
        FlowChain flow,
        SourceSpan span
    ) {
    }

    /** Ordered sequence of chained {@code .} stages. */
    public record FlowChain(List<Stage> stages, SourceSpan span) {
        public FlowChain {
            stages = List.copyOf(stages);
        }
    }

    /** Stage inside a {@link FlowChain}. */
    public sealed interface Stage permits StepStage, MatchStage, ProjectStage, RouteStage, GuardStage, ParallelStage {
        SourceSpan span();
    }

    /** Mutiny-style step verbs supported in Slice 1. */
    public enum StepVerb {
        MAP,
        TAP,
        FLAT_MAP,
        REDUCE,
        STREAM,
        QUERY,
        QUERY_STREAM,
        COMMAND,
        DYNAMIC,
        CALL,
        RECURSE
    }

    /** Single authored operation, connector call, nested pipeline call, or self-recursion stage. */
    public record StepStage(
        StepVerb verb,
        Optional<String> target,
        Optional<String> connectorName,
        Optional<String> operationName,
        Optional<Integer> operationVersion,
        Map<String, ValueExpr> namedArgs,
        Optional<TypeRef> explicitOutputType,
        List<StepModifier> modifiers,
        Optional<String> explicitName,
        SourceSpan span
    ) implements Stage {
        public StepStage {
            namedArgs = Collections.unmodifiableMap(new LinkedHashMap<>(namedArgs));
            modifiers = List.copyOf(modifiers);
        }
    }

    /** Exhaustive structural union match stage. */
    public record MatchStage(
        Optional<String> explicitTargetUnion,
        List<MatchArm> arms,
        SourceSpan span
    ) implements Stage {
        public MatchStage {
            arms = List.copyOf(arms);
        }
    }

    /** Single arm inside a {@link MatchStage}. */
    public record MatchArm(
        String variantName,
        Optional<String> bindingName,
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

    /** Postfix modifier attached to a {@link StepStage}. */
    public sealed interface StepModifier
        permits CaptureModifier, AwaitModifier, AspectModifier, MapperModifier, TerminalModifier {
        SourceSpan span();
    }

    public record CaptureModifier(List<String> keyFields, SourceSpan span) implements StepModifier {
        public CaptureModifier {
            keyFields = List.copyOf(keyFields);
        }
    }

    public record AwaitModifier(Map<String, ValueExpr> args, SourceSpan span) implements StepModifier {
        public AwaitModifier {
            args = Collections.unmodifiableMap(new LinkedHashMap<>(args));
        }
    }

    public record AspectModifier(boolean before, String aspectName, SourceSpan span) implements StepModifier {
    }

    public record MapperModifier(boolean inbound, String mapperRef, SourceSpan span) implements StepModifier {
    }

    public record TerminalModifier(SourceSpan span) implements StepModifier {
    }

    /** Structured configuration and argument literal values. */
    public sealed interface ValueExpr
        permits StringVal, IncludeVal, BoolVal, IntVal, DecimalVal, DurationVal,
                IdentVal, ListVal, MapVal, CallVal, PipeVal, InlineProjectorVal {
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

    public record PipeVal(ValueExpr left, ValueExpr right, SourceSpan span) implements ValueExpr {
    }

    /** Inline pure completion projector inside {@code .await(completion = Answer |> (pending, answer) => ...)}. */
    public record InlineProjectorVal(
        String pendingParam,
        String answerParam,
        ExprAst body,
        SourceSpan span
    ) implements ValueExpr {
    }

    /** Pure inline record projection stage: {@code .project (-> TargetRecord)? { field = expr, ... }}. */
    public record ProjectStage(
        String inputParam,
        Optional<String> explicitOutputType,
        Map<String, ExprAst> fields,
        Optional<String> explicitName,
        List<StepModifier> modifiers,
        SourceSpan span
    ) implements Stage {
        public ProjectStage {
            fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
            modifiers = List.copyOf(modifiers);
        }
    }

    /** Conditional arm inside {@link RouteStage} or {@link WhenExprAst}. */
    public record RouteBranch(
        ExprAst condition,
        ExprAst result,
        SourceSpan span
    ) {
    }

    /** Total conditional routing stage: {@code .route -> TargetUnion { when ... => ... otherwise => ... }}. */
    public record RouteStage(
        String inputParam,
        Optional<String> explicitOutputType,
        List<RouteBranch> branches,
        ExprAst otherwise,
        Optional<String> explicitName,
        List<StepModifier> modifiers,
        SourceSpan span
    ) implements Stage {
        public RouteStage {
            branches = List.copyOf(branches);
            modifiers = List.copyOf(modifiers);
        }
    }

    /** Pure inline guard stage: {@code .guard(predicate, reject = { code: "...", reason: expr })}. */
    public record GuardStage(
        String inputParam,
        ExprAst predicate,
        String rejectCode,
        ExprAst rejectReason,
        Optional<String> explicitName,
        List<StepModifier> modifiers,
        SourceSpan span
    ) implements Stage {
        public GuardStage {
            modifiers = List.copyOf(modifiers);
        }
    }

    /** Single named arm inside {@link ParallelStage}. */
    public record ParallelArm(
        String armName,
        FlowChain flow,
        SourceSpan span
    ) {
    }

    /** Structured single-engine parallel fork-join stage: {@code .par (-> TargetRecord)? { arm1 = ..., arm2 = ... }}. */
    public record ParallelStage(
        Optional<String> explicitOutputType,
        List<ParallelArm> arms,
        Optional<String> explicitName,
        List<StepModifier> modifiers,
        SourceSpan span
    ) implements Stage {
        public ParallelStage {
            arms = List.copyOf(arms);
            modifiers = List.copyOf(modifiers);
        }
    }

    /** Untyped source AST for pure inline expressions (ADR-0097). */
    public sealed interface ExprAst permits
        VarExpr, FieldExpr, StringExpr, IntExpr, DecimalExpr, BoolExpr, NullExpr, AbsentExpr,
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

    public record DecimalExpr(java.math.BigDecimal value, SourceSpan span) implements ExprAst {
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
