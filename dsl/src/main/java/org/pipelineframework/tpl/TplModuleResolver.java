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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.pipelineframework.config.source.SourceManifest;
import org.pipelineframework.config.source.SourceSpan;
import org.pipelineframework.tpl.TplAst.*;

/**
 * Resolves transitive {@code import ./file.tpl} modules and {@code include("./asset")} UTF-8 text
 * assets while enforcing root-directory containment, rejecting import cycles, and recording a
 * deterministic {@link SourceManifest}.
 */
public final class TplModuleResolver {

    public record ResolvedProgram(
        TplFile rootFile,
        Optional<String> modulePackage,
        Optional<AppDecl> app,
        List<JavaBindDecl> javaBindings,
        List<ConnectorDecl> connectors,
        List<BoundaryDecl> sources,
        List<BoundaryDecl> publishes,
        List<HttpPayloadDecl> httpPayloads,
        List<RepresentationDecl> representations,
        List<PluginDecl> plugins,
        List<BlockUseDecl> blockUses,
        List<TypeDecl> types,
        List<PipelineDecl> pipelines,
        SourceManifest sourceManifest
    ) {
    }

    private static final int MAX_IMPORT_DEPTH = 64;

    private final Path containmentRoot;
    private final Set<Path> visited = new LinkedHashSet<>();
    private final Deque<Path> stack = new ArrayDeque<>();
    private final List<SourceManifest.Entry> manifestEntries = new ArrayList<>();
    private final Set<String> recordedManifestKeys = new LinkedHashSet<>();
    private final Map<Path, String> includeSnapshotCache = new LinkedHashMap<>();

    private final List<JavaBindDecl> javaBindings = new ArrayList<>();
    private final List<ConnectorDecl> connectors = new ArrayList<>();
    private final List<BoundaryDecl> sources = new ArrayList<>();
    private final List<BoundaryDecl> publishes = new ArrayList<>();
    private final List<HttpPayloadDecl> httpPayloads = new ArrayList<>();
    private final List<RepresentationDecl> representations = new ArrayList<>();
    private final List<PluginDecl> plugins = new ArrayList<>();
    private final List<BlockUseDecl> blockUses = new ArrayList<>();
    private final List<TypeDecl> types = new ArrayList<>();
    private final List<PipelineDecl> pipelines = new ArrayList<>();

    private TplModuleResolver(Path containmentRoot) {
        Path abs = Objects.requireNonNull(containmentRoot, "containmentRoot must not be null")
            .toAbsolutePath()
            .normalize();
        try {
            this.containmentRoot = Files.exists(abs) ? abs.toRealPath() : abs;
        } catch (IOException e) {
            throw new IllegalStateException("Failed to canonicalise containment root: " + abs, e);
        }
    }

    public static ResolvedProgram resolveFile(Path rootFile, Path containmentRoot) {
        Objects.requireNonNull(rootFile, "rootFile must not be null");
        Objects.requireNonNull(containmentRoot, "containmentRoot must not be null");
        return new TplModuleResolver(containmentRoot).resolveRoot(rootFile.toAbsolutePath().normalize());
    }

    public static ResolvedProgram resolveInMemory(String resource, String source) {
        Objects.requireNonNull(resource, "resource must not be null");
        Objects.requireNonNull(source, "source must not be null");
        TplFile parsed = TplParser.parse(resource, source);
        if (!parsed.imports().isEmpty()) {
            ImportDecl first = parsed.imports().get(0);
            throw new TplDiagnosticException(first.span(),
                "Relative import '" + first.relativePath() + "' is not supported when loading TPL from a stream without a base directory");
        }
        TplFile checked = rejectIncludes(parsed);
        SourceManifest manifest = SourceManifest.of(
            resource,
            List.of(new SourceManifest.Entry(resource, SourceManifest.EntryKind.ROOT, SourceManifest.sha256Hex(source))));
        return new ResolvedProgram(
            checked,
            checked.modulePackage(),
            checked.app(),
            checked.javaBindings(),
            checked.connectors(),
            checked.sources(),
            checked.publishes(),
            checked.httpPayloads(),
            checked.representations(),
            checked.plugins(),
            checked.blockUses(),
            checked.types(),
            checked.pipelines(),
            manifest);
    }

    private ResolvedProgram resolveRoot(Path rootPath) {
        String rootRel = relativize(rootPath);
        TplFile rootAst = loadFile(rootPath, SourceManifest.EntryKind.ROOT, SourceSpan.point(rootRel, 1, 1))
            .orElseThrow(() -> new IllegalStateException("Root TPL file was unexpectedly skipped: " + rootPath));
        SourceManifest manifest = SourceManifest.of(rootRel, manifestEntries);
        return new ResolvedProgram(
            rootAst,
            rootAst.modulePackage(),
            rootAst.app(),
            List.copyOf(javaBindings),
            List.copyOf(connectors),
            List.copyOf(sources),
            List.copyOf(publishes),
            List.copyOf(httpPayloads),
            List.copyOf(representations),
            List.copyOf(plugins),
            List.copyOf(blockUses),
            List.copyOf(types),
            List.copyOf(pipelines),
            manifest);
    }

    private Optional<TplFile> loadFile(Path path, SourceManifest.EntryKind kind, SourceSpan originSpan) {
        Path normalized = canonicalizePath(path, originSpan);
        if (!normalized.startsWith(containmentRoot)) {
            throw new TplDiagnosticException(
                originSpan,
                "Path '" + path + "' escapes containment root '" + containmentRoot + "'");
        }
        if (stack.contains(normalized)) {
            List<String> cycle = new ArrayList<>();
            for (Path p : stack) {
                cycle.add(relativize(p));
            }
            cycle.add(relativize(normalized));
            throw new TplDiagnosticException(
                originSpan,
                "Cyclic TPL import detected: " + String.join(" -> ", cycle));
        }
        if (visited.contains(normalized)) {
            return Optional.empty();
        }
        if (!Files.isRegularFile(normalized)) {
            throw new TplDiagnosticException(originSpan, "Imported TPL file not found: " + normalized);
        }

        if (stack.size() >= MAX_IMPORT_DEPTH) {
            throw new TplDiagnosticException(originSpan,
                "TPL import chain exceeds maximum supported depth of " + MAX_IMPORT_DEPTH + " at '" + normalized + "'");
        }

        String content;
        try {
            content = Files.readString(normalized, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new TplDiagnosticException(originSpan, "Failed to read TPL file '" + normalized + "': " + e.getMessage(), e);
        }

        String relative = relativize(normalized);
        recordManifestEntry(relative, kind, SourceManifest.sha256Hex(content));
        stack.addLast(normalized);
        try {
            TplFile parsed = TplParser.parse(relative, content);
            Path baseDir = normalized.getParent();
            TplFile resolved = resolveIncludesInFile(parsed, baseDir);

            for (ImportDecl imp : resolved.imports()) {
                Path target = resolveSafeRelativePath(baseDir, imp.relativePath(), imp.span(), "import");
                loadFile(target, SourceManifest.EntryKind.IMPORT, imp.span());
            }

            if (kind == SourceManifest.EntryKind.IMPORT) {
                if (resolved.runtime().isPresent()) {
                    throw new TplDiagnosticException(resolved.runtime().orElseThrow().span(),
                        "Imported TPL module '" + relative + "' must not declare 'runtime'");
                }
                if (resolved.app().isPresent()) {
                    throw new TplDiagnosticException(resolved.app().orElseThrow().span(),
                        "Imported TPL module '" + relative + "' must not declare 'app'");
                }
                if (resolved.modulePackage().isPresent()) {
                    throw new TplDiagnosticException(resolved.span(),
                        "Imported TPL module '" + relative + "' must not redeclare 'module'");
                }
            }

            javaBindings.addAll(resolved.javaBindings());
            connectors.addAll(resolved.connectors());
            sources.addAll(resolved.sources());
            publishes.addAll(resolved.publishes());
            httpPayloads.addAll(resolved.httpPayloads());
            representations.addAll(resolved.representations());
            plugins.addAll(resolved.plugins());
            blockUses.addAll(resolved.blockUses());
            types.addAll(resolved.types());
            pipelines.addAll(resolved.pipelines());
            visited.add(normalized);
            return Optional.of(resolved);
        } finally {
            stack.removeLast();
        }
    }

    private Path canonicalizePath(Path path, SourceSpan span) {
        Path normalized = path.toAbsolutePath().normalize();
        if (!Files.exists(normalized)) {
            return normalized;
        }
        try {
            return normalized.toRealPath();
        } catch (IOException e) {
            throw new TplDiagnosticException(span, "Failed to resolve canonical path '" + path + "': " + e.getMessage(), e);
        }
    }

    private Path resolveSafeRelativePath(Path baseDir, String rawRelative, SourceSpan span, String kind) {
        if (rawRelative == null || rawRelative.isBlank()) {
            throw new TplDiagnosticException(span, kind + " path must not be blank");
        }
        Path candidate;
        try {
            candidate = Path.of(rawRelative);
        } catch (InvalidPathException e) {
            throw new TplDiagnosticException(span,
                "Invalid relative " + kind + " path '" + rawRelative + "': " + e.getMessage(), e);
        }
        if (candidate.isAbsolute()) {
            throw new TplDiagnosticException(span,
                "Absolute path '" + rawRelative + "' is not allowed in " + kind + "(...)");
        }
        for (Path segment : candidate) {
            if (segment.toString().indexOf('\\') >= 0) {
                throw new TplDiagnosticException(span,
                    "Relative " + kind + " path '" + rawRelative + "' must not contain literal backslashes in path segments");
            }
        }
        Path resolved = canonicalizePath(baseDir.resolve(candidate), span);
        if (!resolved.startsWith(containmentRoot)) {
            throw new TplDiagnosticException(span,
                "Relative " + kind + " path '" + rawRelative + "' escapes containment root '" + containmentRoot + "'");
        }
        return resolved;
    }

    private TplFile resolveIncludesInFile(TplFile file, Path baseDir) {
        List<ConnectorDecl> resolvedConnectors = file.connectors().stream()
            .map(c -> new ConnectorDecl(c.name(), c.provider(), c.version(), resolveMap(c.config(), baseDir), c.span()))
            .toList();
        List<BoundaryDecl> resolvedSources = file.sources().stream()
            .map(s -> new BoundaryDecl(s.name(), s.kind(), s.provider(), resolveMap(s.config(), baseDir), s.span()))
            .toList();
        List<BoundaryDecl> resolvedPublishes = file.publishes().stream()
            .map(p -> new BoundaryDecl(p.name(), p.kind(), p.provider(), resolveMap(p.config(), baseDir), p.span()))
            .toList();
        List<HttpPayloadDecl> resolvedHttpPayloads = file.httpPayloads().stream()
            .map(hp -> new HttpPayloadDecl(hp.name(), hp.direction(), hp.objectName(), resolveMap(hp.config(), baseDir), hp.span()))
            .toList();
        List<RepresentationDecl> resolvedRepresentations = file.representations().stream()
            .map(r -> new RepresentationDecl(r.key(), resolveMap(r.config(), baseDir), r.span()))
            .toList();
        List<PluginDecl> resolvedPlugins = file.plugins().stream()
            .map(p -> new PluginDecl(p.name(), p.implementationClass(), resolveMap(p.config(), baseDir), p.span()))
            .toList();
        List<BlockUseDecl> resolvedBlocks = file.blockUses().stream()
            .map(b -> new BlockUseDecl(b.qualifiedId(), b.alias(), resolveMap(b.bindings(), baseDir), b.span()))
            .toList();
        List<TypeDecl> resolvedTypes = file.types().stream()
            .map(t -> resolveType(t, baseDir))
            .toList();
        List<PipelineDecl> resolvedPipelines = file.pipelines().stream()
            .map(p -> resolvePipeline(p, baseDir))
            .toList();
        return new TplFile(
            file.resource(), file.span(), file.modulePackage(), file.app(), file.runtime(), file.imports(), file.javaBindings(),
            resolvedConnectors, resolvedSources, resolvedPublishes, resolvedHttpPayloads, resolvedRepresentations,
            resolvedPlugins, resolvedBlocks, resolvedTypes, resolvedPipelines);
    }

    private TypeDecl resolveType(TypeDecl type, Path baseDir) {
        return switch (type) {
            case RecordDecl r -> new RecordDecl(
                r.name(),
                r.fields().stream()
                    .map(f -> new FieldDecl(f.name(), f.optionalPresence(), f.type(), resolveMap(f.constraints(), baseDir), f.span()))
                    .toList(),
                r.javaClass(),
                resolveMappings(r.mappings(), baseDir),
                r.span());
            case WrapDecl w -> new WrapDecl(
                w.name(), w.wrappedType(), resolveMap(w.constraints(), baseDir), w.javaClass(),
                resolveMappings(w.mappings(), baseDir), w.span());
            case AliasDecl a -> a;
            case UnionDecl u -> new UnionDecl(
                u.name(), u.variants(), u.javaClass(), resolveMappings(u.mappings(), baseDir), u.span());
        };
    }

    private List<MappingDecl> resolveMappings(List<MappingDecl> mappings, Path baseDir) {
        return mappings.stream()
            .map(m -> new MappingDecl(m.surface(), m.targetClass(), m.mapperClass(), resolveMap(m.options(), baseDir), m.span()))
            .toList();
    }

    private PipelineDecl resolvePipeline(PipelineDecl p, Path baseDir) {
        Optional<PipelineBoundary> inB = p.inputBoundary().map(b ->
            new PipelineBoundary(b.kind(), b.target(), b.mapper(), b.javaType(), resolveMap(b.options(), baseDir), b.span()));
        Optional<PipelineBoundary> outB = p.outputBoundary().map(b ->
            new PipelineBoundary(b.kind(), b.target(), b.mapper(), b.javaType(), resolveMap(b.options(), baseDir), b.span()));
        return new PipelineDecl(
            p.name(), p.outputType(), p.ingressPlugins(), inB, outB, resolveFlow(p.flow(), baseDir), p.span());
    }

    private FlowChain resolveFlow(FlowChain flow, Path baseDir) {
        List<Stage> stages = flow.stages().stream()
            .map(s -> resolveStage(s, baseDir))
            .toList();
        return new FlowChain(stages, flow.span());
    }

    private Stage resolveStage(Stage stage, Path baseDir) {
        return switch (stage) {
            case StepStage s -> new StepStage(
                s.kind(),
                s.verb(),
                s.inputType(),
                s.usingTarget(),
                s.connectorName(),
                s.operationName(),
                s.operationVersion(),
                s.viaMapper(),
                s.plugins(),
                resolveMap(s.params(), baseDir),
                s.modifiers().stream().map(m -> resolveModifier(m, baseDir)).toList(),
                s.explicitName(),
                s.terminal(),
                s.span());
            case MatchStage m -> new MatchStage(
                m.matchType(),
                m.explicitTargetUnion(),
                m.arms().stream().map(a -> resolveArm(a, baseDir)).toList(),
                m.span());
            case ProjectStage p -> new ProjectStage(
                p.verb(),
                p.inputType(),
                p.body(),
                p.plugins(),
                p.modifiers().stream().map(m -> resolveModifier(m, baseDir)).toList(),
                p.explicitName(),
                p.terminal(),
                p.span());
            case RouteStage r -> new RouteStage(
                r.inputType(),
                r.explicitTargetType(),
                r.branches(),
                r.otherwise(),
                r.plugins(),
                r.modifiers().stream().map(m -> resolveModifier(m, baseDir)).toList(),
                r.explicitName(),
                r.terminal(),
                r.span());
            case GuardStage g -> new GuardStage(
                g.inputType(),
                g.predicate(),
                g.rejectCode(),
                g.rejectReason(),
                g.plugins(),
                g.modifiers().stream().map(m -> resolveModifier(m, baseDir)).toList(),
                g.explicitName(),
                g.terminal(),
                g.span());
            case ParallelStage par -> new ParallelStage(
                par.parallelInputType(),
                par.explicitJoinType(),
                par.arms().stream()
                    .map(arm -> new ParallelArm(arm.armName(), arm.explicitOutputType(), resolveFlow(arm.flow(), baseDir), arm.span()))
                    .toList(),
                par.plugins(),
                par.explicitName(),
                par.terminal(),
                par.span());
        };
    }

    private MatchArm resolveArm(MatchArm arm, Path baseDir) {
        ArmBody body = switch (arm.body()) {
            case BypassArm b -> b;
            case FlowArm f -> new FlowArm(resolveFlow(f.flow(), baseDir), f.span());
            case TerminalArm t -> new TerminalArm(t.flow().map(f -> resolveFlow(f, baseDir)), t.span());
        };
        return new MatchArm(arm.variantName(), arm.explicitOutputType(), body, arm.span());
    }

    private StepModifier resolveModifier(StepModifier mod, Path baseDir) {
        if (mod instanceof AwaitModifier aw) {
            return new AwaitModifier(aw.immediateType(), resolveMap(aw.params(), baseDir), aw.span());
        }
        return mod;
    }

    private Map<String, ValueExpr> resolveMap(Map<String, ValueExpr> input, Path baseDir) {
        if (input.isEmpty()) {
            return input;
        }
        Map<String, ValueExpr> out = new LinkedHashMap<>();
        for (var entry : input.entrySet()) {
            out.put(entry.getKey(), resolveValue(entry.getValue(), baseDir));
        }
        return out;
    }

    private ValueExpr resolveValue(ValueExpr expr, Path baseDir) {
        return switch (expr) {
            case IncludeVal inc -> {
                Path target = resolveSafeRelativePath(baseDir, inc.relativePath(), inc.span(), "include");
                String content = includeSnapshotCache.get(target);
                if (content == null) {
                    if (!Files.isRegularFile(target)) {
                        throw new TplDiagnosticException(inc.span(), "Included asset not found: " + target);
                    }
                    try {
                        content = Files.readString(target, StandardCharsets.UTF_8);
                    } catch (IOException e) {
                        throw new TplDiagnosticException(inc.span(),
                            "Failed to read included asset '" + target + "': " + e.getMessage(), e);
                    }
                    includeSnapshotCache.put(target, content);
                    recordManifestEntry(relativize(target), SourceManifest.EntryKind.INCLUDE, SourceManifest.sha256Hex(content));
                }
                yield new StringVal(content, inc.span());
            }
            case ListVal list -> new ListVal(
                list.items().stream().map(v -> resolveValue(v, baseDir)).toList(), list.span());
            case MapVal map -> new MapVal(resolveMap(map.entries(), baseDir), map.span());
            case CallVal call -> new CallVal(
                call.callee(),
                call.positionalArgs().stream().map(v -> resolveValue(v, baseDir)).toList(),
                resolveMap(call.namedArgs(), baseDir),
                call.span());
            case CompletionVal comp -> comp;
            case InlineProjectorVal proj -> proj;
            case StringVal s -> s;
            case BoolVal b -> b;
            case IntVal i -> i;
            case DecimalVal d -> d;
            case DurationVal dur -> dur;
            case IdentVal id -> id;
        };
    }

    private static TplFile rejectIncludes(TplFile file) {
        file.connectors().forEach(c -> rejectIncludesInMap(c.config()));
        file.sources().forEach(s -> rejectIncludesInMap(s.config()));
        file.publishes().forEach(p -> rejectIncludesInMap(p.config()));
        file.httpPayloads().forEach(hp -> rejectIncludesInMap(hp.config()));
        file.representations().forEach(r -> rejectIncludesInMap(r.config()));
        file.plugins().forEach(p -> rejectIncludesInMap(p.config()));
        file.blockUses().forEach(b -> rejectIncludesInMap(b.bindings()));
        file.types().forEach(t -> {
            if (t instanceof RecordDecl r) {
                r.fields().forEach(f -> rejectIncludesInMap(f.constraints()));
                r.mappings().forEach(m -> rejectIncludesInMap(m.options()));
            } else if (t instanceof WrapDecl w) {
                rejectIncludesInMap(w.constraints());
                w.mappings().forEach(m -> rejectIncludesInMap(m.options()));
            } else if (t instanceof UnionDecl u) {
                u.mappings().forEach(m -> rejectIncludesInMap(m.options()));
            }
        });
        file.pipelines().forEach(p -> {
            p.inputBoundary().ifPresent(b -> rejectIncludesInMap(b.options()));
            p.outputBoundary().ifPresent(b -> rejectIncludesInMap(b.options()));
            rejectIncludesInFlow(p.flow());
        });
        return file;
    }

    private static void rejectIncludesInFlow(FlowChain flow) {
        for (Stage stage : flow.stages()) {
            if (stage instanceof StepStage s) {
                rejectIncludesInMap(s.params());
                rejectIncludesInModifiers(s.modifiers());
            } else if (stage instanceof ProjectStage p) {
                rejectIncludesInModifiers(p.modifiers());
            } else if (stage instanceof RouteStage r) {
                rejectIncludesInModifiers(r.modifiers());
            } else if (stage instanceof GuardStage g) {
                rejectIncludesInModifiers(g.modifiers());
            } else if (stage instanceof MatchStage m) {
                for (MatchArm arm : m.arms()) {
                    if (arm.body() instanceof FlowArm f) {
                        rejectIncludesInFlow(f.flow());
                    } else if (arm.body() instanceof TerminalArm t) {
                        t.flow().ifPresent(TplModuleResolver::rejectIncludesInFlow);
                    }
                }
            } else if (stage instanceof ParallelStage par) {
                for (ParallelArm arm : par.arms()) {
                    rejectIncludesInFlow(arm.flow());
                }
            }
        }
    }

    private static void rejectIncludesInModifiers(List<StepModifier> modifiers) {
        for (StepModifier mod : modifiers) {
            if (mod instanceof AwaitModifier aw) {
                rejectIncludesInMap(aw.params());
            }
        }
    }

    private static void rejectIncludesInMap(Map<String, ValueExpr> map) {
        map.values().forEach(TplModuleResolver::rejectIncludesInValue);
    }

    private static void rejectIncludesInValue(ValueExpr expr) {
        switch (expr) {
            case IncludeVal inc -> throw new TplDiagnosticException(inc.span(),
                "include(\"" + inc.relativePath() + "\") is not supported when loading TPL from a stream without a base directory");
            case ListVal l -> l.items().forEach(TplModuleResolver::rejectIncludesInValue);
            case MapVal m -> rejectIncludesInMap(m.entries());
            case CallVal c -> {
                c.positionalArgs().forEach(TplModuleResolver::rejectIncludesInValue);
                rejectIncludesInMap(c.namedArgs());
            }
            default -> {
            }
        }
    }

    private void recordManifestEntry(String relativePath, SourceManifest.EntryKind kind, String sha256) {
        String key = kind.name() + ":" + relativePath;
        if (recordedManifestKeys.add(key)) {
            manifestEntries.add(new SourceManifest.Entry(relativePath, kind, sha256));
        }
    }

    private String relativize(Path path) {
        Path normalized = path.toAbsolutePath().normalize();
        if (Files.exists(normalized)) {
            try {
                normalized = normalized.toRealPath();
            } catch (IOException ignored) {
                // Fall back to lexical normalized path
            }
        }
        if (normalized.startsWith(containmentRoot)) {
            Path rel = containmentRoot.relativize(normalized);
            String joined = joinPathSegments(rel);
            return joined.isEmpty() ? normalized.getFileName().toString() : joined;
        }
        return joinPathSegments(normalized);
    }

    private static String joinPathSegments(Path path) {
        StringBuilder sb = new StringBuilder();
        for (Path segment : path) {
            if (sb.length() > 0) {
                sb.append('/');
            }
            sb.append(segment.toString());
        }
        return sb.toString();
    }
}
