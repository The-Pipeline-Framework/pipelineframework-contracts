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
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.pipelineframework.config.source.SourceSpan;
import org.pipelineframework.tpl.TplAst.*;
import org.pipelineframework.tpl.TplToken.Kind;

/**
 * Hand-written JDK 21 recursive-descent parser for The Pipeline Language ({@code .tpl}).
 */
public final class TplParser {

    private static final int MAX_VALUE_DEPTH = 128;
    private static final int MAX_MATCH_DEPTH = 128;

    private final String resource;
    private final List<TplToken> tokens;
    private int pos;
    private int valueDepth;
    private int matchDepth;

    private TplParser(String resource, List<TplToken> tokens) {
        this.resource = Objects.requireNonNull(resource, "resource must not be null");
        this.tokens = Objects.requireNonNull(tokens, "tokens must not be null");
    }

    /**
     * Lexes and parses a {@code .tpl} source string into a {@link TplFile}.
     *
     * @param resource display or relative resource path
     * @param source UTF-8 TPL source text
     * @return parsed AST
     */
    public static TplFile parse(String resource, String source) {
        List<TplToken> tokens = TplLexer.tokenize(resource, source);
        return new TplParser(resource, tokens).parseFile();
    }

    private TplFile parseFile() {
        SourceSpan startSpan = current().span();
        Optional<String> modulePackage = Optional.empty();
        Optional<AppDecl> app = Optional.empty();
        List<ImportDecl> imports = new ArrayList<>();
        List<JavaImportDecl> javaImports = new ArrayList<>();
        List<ConnectorDecl> connectors = new ArrayList<>();
        List<BoundaryDecl> sources = new ArrayList<>();
        List<BoundaryDecl> publishes = new ArrayList<>();
        List<AspectDecl> aspects = new ArrayList<>();
        List<BlockUseDecl> blockUses = new ArrayList<>();
        List<TypeDecl> types = new ArrayList<>();
        List<PipelineDecl> pipelines = new ArrayList<>();

        while (!at(Kind.EOF)) {
            if (at(Kind.SEMICOLON)) {
                advance();
                continue;
            }
            TplToken head = current();
            if (head.isWord("module")) {
                if (modulePackage.isPresent()) {
                    throw error(head, "Duplicate 'module' declaration");
                }
                advance();
                modulePackage = Optional.of(parseDottedIdent());
            } else if (head.isWord("app")) {
                if (app.isPresent()) {
                    throw error(head, "Duplicate 'app' declaration");
                }
                app = Optional.of(parseAppDecl());
            } else if (head.isWord("import")) {
                advance();
                if (current().isWord("java")) {
                    javaImports.add(parseJavaImport(head.span()));
                } else {
                    imports.add(parseModuleImport(head.span()));
                }
            } else if (head.isWord("connector")) {
                connectors.add(parseConnectorDecl());
            } else if (head.isWord("source")) {
                sources.add(parseBoundaryDecl("source"));
            } else if (head.isWord("publish")) {
                publishes.add(parseBoundaryDecl("publish"));
            } else if (head.isWord("aspect")) {
                aspects.add(parseAspectDecl());
            } else if (head.isWord("use")) {
                blockUses.add(parseBlockUseDecl());
            } else if (head.isWord("java")) {
                parseJavaPackageBlock(types);
            } else if (head.isWord("record") || head.isWord("wrap") || head.isWord("alias") || head.isWord("union")) {
                types.add(parseTypeDecl(Optional.empty()));
            } else if (head.isWord("pipeline")) {
                pipelines.add(parsePipelineDecl());
            } else {
                throw error(head, "Unexpected top-level token '" + head.text()
                    + "' (expected module, app, import, connector, source, publish, aspect, use, java, record, wrap, alias, union, or pipeline)");
            }
        }

        SourceSpan fileSpan = startSpan.through(current().span());
        return new TplFile(
            resource, fileSpan, modulePackage, app, imports, javaImports,
            connectors, sources, publishes, aspects, blockUses, types, pipelines);
    }

    private AppDecl parseAppDecl() {
        TplToken start = expectWord("app");
        TplToken nameTok = expect(Kind.STRING, "application name string");
        Optional<String> transport = Optional.empty();
        Optional<String> platform = Optional.empty();
        while (current().isWord("via") || current().isWord("on")) {
            if (current().isWord("via")) {
                advance();
                TplToken t = expect(Kind.IDENT, "transport mode (grpc, rest, local)");
                transport = Optional.of(t.text());
            } else if (current().isWord("on")) {
                advance();
                TplToken p = expect(Kind.IDENT, "platform mode (compute, function)");
                platform = Optional.of(p.text());
            }
        }
        return new AppDecl(nameTok.text(), transport, platform, start.span().through(previous().span()));
    }

    private ImportDecl parseModuleImport(SourceSpan startSpan) {
        String path;
        if (at(Kind.STRING)) {
            path = advance().text();
        } else {
            path = parseUnquotedRelativePath();
        }
        return new ImportDecl(path, startSpan.through(previous().span()));
    }

    private String parseUnquotedRelativePath() {
        StringBuilder sb = new StringBuilder();
        TplToken first = current();
        if (!at(Kind.DOT) && !at(Kind.DOTDOT) && !at(Kind.IDENT)) {
            throw error(first, "Expected relative .tpl import path (e.g. ./types/github.tpl or \"./types/github.tpl\")");
        }
        TplToken prev = advance();
        sb.append(prev.text());
        while (!at(Kind.EOF) && current().immediatelyFollows(prev)
            && (at(Kind.DOT) || at(Kind.DOTDOT) || at(Kind.SLASH)
                || at(Kind.IDENT) || at(Kind.MINUS) || at(Kind.INT) || at(Kind.DECIMAL))) {
            prev = advance();
            sb.append(prev.text());
        }
        return sb.toString();
    }

    private JavaImportDecl parseJavaImport(SourceSpan startSpan) {
        expectWord("java");
        StringBuilder sb = new StringBuilder();
        sb.append(expect(Kind.IDENT, "Java package or class identifier").text());
        boolean wildcard = false;
        while (at(Kind.DOT)) {
            advance();
            if (at(Kind.STAR)) {
                advance();
                wildcard = true;
                break;
            }
            sb.append('.').append(expect(Kind.IDENT, "Java package or class segment").text());
        }
        return new JavaImportDecl(sb.toString(), wildcard, startSpan.through(previous().span()));
    }

    private ConnectorDecl parseConnectorDecl() {
        TplToken start = expectWord("connector");
        String name = parseKebabIdent();
        expect(Kind.EQUALS, "'='");
        String provider = parseDottedKebabIdent();
        int version = 1;
        if (at(Kind.AT)) {
            advance();
            version = parseInt("connector provider version");
        }
        Map<String, ValueExpr> config = at(Kind.LBRACE) ? parseMapBlock().entries() : Map.of();
        return new ConnectorDecl(name, provider, version, config, start.span().through(previous().span()));
    }

    private BoundaryDecl parseBoundaryDecl(String keyword) {
        TplToken start = expectWord(keyword);
        String name = parseKebabIdent();
        expect(Kind.EQUALS, "'='");
        String kind = parseKebabIdent();
        String provider;
        if (at(Kind.DOT)) {
            advance();
            provider = parseDottedKebabIdent();
        } else {
            provider = kind;
            kind = "object";
        }
        Map<String, ValueExpr> config = at(Kind.LBRACE) ? parseMapBlock().entries() : Map.of();
        return new BoundaryDecl(name, kind, provider, config, start.span().through(previous().span()));
    }

    private AspectDecl parseAspectDecl() {
        TplToken start = expectWord("aspect");
        String name = parseKebabIdent();
        expect(Kind.EQUALS, "'='");
        String implClass = parseDottedIdent();
        Map<String, ValueExpr> config = at(Kind.LBRACE) ? parseMapBlock().entries() : Map.of();
        return new AspectDecl(name, implClass, config, start.span().through(previous().span()));
    }

    private BlockUseDecl parseBlockUseDecl() {
        TplToken start = expectWord("use");
        expectWord("block");
        StringBuilder qid = new StringBuilder(parseDottedKebabIdent());
        if (at(Kind.SLASH)) {
            advance();
            qid.append('/').append(parseDottedKebabIdent());
        }
        Optional<String> alias = Optional.empty();
        if (current().isWord("as")) {
            advance();
            alias = Optional.of(parseKebabIdent());
        }
        Map<String, ValueExpr> bindings = Map.of();
        if (current().isWord("bind")) {
            advance();
            bindings = parseMapBlock().entries();
        }
        return new BlockUseDecl(qid.toString(), alias, bindings, start.span().through(previous().span()));
    }

    private void parseJavaPackageBlock(List<TypeDecl> types) {
        expectWord("java");
        String packageName = parseDottedIdent();
        expect(Kind.LBRACE, "'{'");
        while (!at(Kind.RBRACE) && !at(Kind.EOF)) {
            if (at(Kind.SEMICOLON)) {
                advance();
                continue;
            }
            types.add(parseTypeDecl(Optional.of(packageName)));
        }
        expect(Kind.RBRACE, "'}'");
    }

    private TypeDecl parseTypeDecl(Optional<String> javaPackage) {
        TplToken head = current();
        if (head.isWord("record")) {
            return parseRecordDecl(javaPackage);
        }
        if (head.isWord("wrap")) {
            return parseWrapDecl(javaPackage);
        }
        if (head.isWord("alias")) {
            return parseAliasDecl(javaPackage);
        }
        if (head.isWord("union")) {
            return parseUnionDecl(javaPackage);
        }
        throw error(head, "Expected type declaration (record, wrap, alias, or union)");
    }

    private RecordDecl parseRecordDecl(Optional<String> javaPackage) {
        TplToken start = expectWord("record");
        String name = expect(Kind.IDENT, "record type name").text();
        List<FieldDecl> fields = new ArrayList<>();
        if (at(Kind.LPAREN) || at(Kind.LBRACE)) {
            Kind close = at(Kind.LPAREN) ? Kind.RPAREN : Kind.RBRACE;
            advance();
            while (!at(close) && !at(Kind.EOF)) {
                fields.add(parseFieldDecl());
                if (at(Kind.COMMA) || at(Kind.SEMICOLON)) {
                    advance();
                }
            }
            expect(close, close == Kind.RPAREN ? "')'" : "'}'");
        }
        Optional<String> javaClass = resolveJavaClassClause(javaPackage, name);
        List<MappingAnnotation> mappings = parseTypeAnnotations(javaClass);
        // Allow @java(...) annotation as well
        javaClass = extractJavaAnnotationOverride(javaClass, mappings);
        List<MappingAnnotation> pureMappings = mappings.stream()
            .filter(m -> !"@java".equals(m.surface()))
            .toList();
        return new RecordDecl(name, fields, javaClass, pureMappings, start.span().through(previous().span()));
    }

    private FieldDecl parseFieldDecl() {
        TplToken nameTok = expect(Kind.IDENT, "field name");
        boolean optionalPresence = false;
        if (at(Kind.QUESTION)) {
            advance();
            optionalPresence = true;
        }
        expect(Kind.COLON, "':'");
        TypeRef typeRef = parseTypeRef();
        Map<String, ValueExpr> constraints = new LinkedHashMap<>();
        if (current().isWord("where")) {
            advance();
            parseConstraintClauses(constraints);
        }
        return new FieldDecl(nameTok.text(), optionalPresence, typeRef, constraints,
            nameTok.span().through(previous().span()));
    }

    private WrapDecl parseWrapDecl(Optional<String> javaPackage) {
        TplToken start = expectWord("wrap");
        String name = expect(Kind.IDENT, "wrapper type name").text();
        expect(Kind.EQUALS, "'='");
        TypeRef wrapped = parseTypeRef();
        Map<String, ValueExpr> constraints = new LinkedHashMap<>();
        if (current().isWord("where")) {
            advance();
            parseConstraintClauses(constraints);
        }
        Optional<String> javaClass = resolveJavaClassClause(javaPackage, name);
        List<MappingAnnotation> annotations = parseTypeAnnotations(javaClass);
        javaClass = extractJavaAnnotationOverride(javaClass, annotations);
        List<MappingAnnotation> pureMappings = annotations.stream()
            .filter(m -> !"@java".equals(m.surface()))
            .toList();
        return new WrapDecl(name, wrapped, constraints, javaClass, pureMappings,
            start.span().through(previous().span()));
    }

    private AliasDecl parseAliasDecl(Optional<String> javaPackage) {
        TplToken start = expectWord("alias");
        String name = expect(Kind.IDENT, "alias type name").text();
        expect(Kind.EQUALS, "'='");
        TypeRef target = parseTypeRef();
        Optional<String> javaClass = resolveJavaClassClause(javaPackage, name);
        return new AliasDecl(name, target, javaClass, start.span().through(previous().span()));
    }

    private UnionDecl parseUnionDecl(Optional<String> javaPackage) {
        TplToken start = expectWord("union");
        String name = expect(Kind.IDENT, "union type name").text();
        expect(Kind.EQUALS, "'='");
        List<UnionVariantDecl> variants = new ArrayList<>();
        if (at(Kind.PIPE)) {
            advance();
        }
        variants.add(parseUnionVariant());
        while (at(Kind.PIPE)) {
            advance();
            variants.add(parseUnionVariant());
        }
        Optional<String> javaClass = resolveJavaClassClause(javaPackage, name);
        List<MappingAnnotation> annotations = parseTypeAnnotations(javaClass);
        javaClass = extractJavaAnnotationOverride(javaClass, annotations);
        List<MappingAnnotation> pureMappings = annotations.stream()
            .filter(a -> !"@java".equals(a.surface()))
            .toList();
        return new UnionDecl(name, variants, javaClass, pureMappings, start.span().through(previous().span()));
    }

    private UnionVariantDecl parseUnionVariant() {
        TplToken disc = expect(Kind.IDENT, "union variant discriminator");
        expect(Kind.LPAREN, "'('");
        TypeRef payload = parseTypeRef();
        TplToken close = expect(Kind.RPAREN, "')'");
        return new UnionVariantDecl(disc.text(), payload, disc.span().through(close.span()));
    }

    private Optional<String> resolveJavaClassClause(Optional<String> javaPackage, String typeName) {
        if (current().isWord("from")) {
            advance();
            String relativeOrFqcn = parseDottedIdent();
            if (javaPackage.isPresent() && !relativeOrFqcn.startsWith(javaPackage.orElseThrow() + ".")) {
                return Optional.of(javaPackage.orElseThrow() + "." + relativeOrFqcn);
            }
            return Optional.of(relativeOrFqcn);
        }
        return javaPackage.map(pkg -> pkg + "." + typeName);
    }

    private List<MappingAnnotation> parseTypeAnnotations(Optional<String> ignored) {
        List<MappingAnnotation> list = new ArrayList<>();
        while (at(Kind.AT)) {
            TplToken atTok = advance();
            TplToken name = expect(Kind.IDENT, "annotation name (mapping or java)");
            expect(Kind.LPAREN, "'('");
            if (name.isWord("java")) {
                String fqcn = parseDottedIdent();
                TplToken close = expect(Kind.RPAREN, "')'");
                list.add(new MappingAnnotation("@java", fqcn, Optional.empty(), atTok.span().through(close.span())));
            } else if (name.isWord("mapping")) {
                String surface = parseKebabIdent();
                expect(Kind.COMMA, "','");
                String targetClass = parseDottedIdent();
                Optional<String> mapper = Optional.empty();
                if (at(Kind.COMMA)) {
                    advance();
                    if (current().isWord("via")) {
                        advance();
                        expect(Kind.EQUALS, "'='");
                    }
                    mapper = Optional.of(parseDottedIdent());
                }
                TplToken close = expect(Kind.RPAREN, "')'");
                list.add(new MappingAnnotation(surface, targetClass, mapper, atTok.span().through(close.span())));
            } else {
                throw error(name, "Unsupported type annotation '@" + name.text() + "' (expected @mapping or @java)");
            }
        }
        return list;
    }

    private Optional<String> extractJavaAnnotationOverride(
        Optional<String> current,
        List<MappingAnnotation> annotations
    ) {
        Optional<String> result = current;
        for (MappingAnnotation ann : annotations) {
            if ("@java".equals(ann.surface())) {
                result = Optional.of(ann.targetClass());
            }
        }
        return result;
    }

    private void parseConstraintClauses(Map<String, ValueExpr> constraints) {
        if (at(Kind.LBRACE)) {
            constraints.putAll(parseMapBlock().entries());
            return;
        }
        while (true) {
            String key = expect(Kind.IDENT, "constraint name").text();
            expect(Kind.EQUALS, "'='");
            ValueExpr val = parseValueExpr();
            constraints.put(key, val);
            if (at(Kind.COMMA) && peekAt(1).kind() == Kind.IDENT && peekAt(2).kind() == Kind.EQUALS) {
                advance();
            } else {
                break;
            }
        }
    }

    private TypeRef parseTypeRef() {
        TplToken start = current();
        if (start.isWord("list") && peekAt(1).kind() == Kind.LT) {
            advance(); // list
            advance(); // <
            if (current().isWord("list") && peekAt(1).kind() == Kind.LT) {
                throw error(current(), "Nested list<list<...>> is not supported in canonical v3 types");
            }
            TypeRef elem = parseTypeRef();
            if (elem.repeated()) {
                throw error(start, "Nested list<list<...>> is not supported in canonical v3 types");
            }
            if (elem.nullable()) {
                throw new TplDiagnosticException(
                    elem.span(),
                    "Nullable list element type '" + elem.name()
                        + "?' is not supported in canonical v3 repeated fields");
            }
            expect(Kind.GT, "'>'");
            Optional<Integer> min = Optional.empty();
            Optional<Integer> max = Optional.empty();
            if (at(Kind.LBRACKET)) {
                advance();
                int first = parseInt("collection range bound");
                if (at(Kind.DOTDOT)) {
                    advance();
                    min = first == 0 ? Optional.empty() : Optional.of(first);
                    if (!at(Kind.RBRACKET)) {
                        max = Optional.of(parseInt("collection maxItems bound"));
                    }
                } else {
                    max = Optional.of(first);
                }
                expect(Kind.RBRACKET, "']'");
            }
            return new TypeRef(
                elem.name(), elem.protocolContribution(), true, min, max, false,
                start.span().through(previous().span()));
        }
        if (at(Kind.LT)) {
            advance();
            String protoType = parseDottedIdent();
            expect(Kind.GT, "'>'");
            boolean nullable = false;
            if (at(Kind.QUESTION)) {
                advance();
                nullable = true;
            }
            return new TypeRef(
                protoType, true, false, Optional.empty(), Optional.empty(), nullable,
                start.span().through(previous().span()));
        }
        String name = expect(Kind.IDENT, "type name").text();
        boolean nullable = false;
        if (at(Kind.QUESTION)) {
            advance();
            nullable = true;
        }
        return new TypeRef(
            name, false, false, Optional.empty(), Optional.empty(), nullable,
            start.span().through(previous().span()));
    }

    private PipelineDecl parsePipelineDecl() {
        TplToken start = expectWord("pipeline");
        String name = parseKebabIdent();
        expect(Kind.COLON, "':'");
        TypeRef inputType = parseTypeRef();
        expect(Kind.ARROW, "'->'");
        TypeRef outputType = parseTypeRef();
        expect(Kind.LBRACE, "'{'");

        Optional<PipelineBoundary> inputBoundary = Optional.empty();
        if (current().isWord("from")) {
            inputBoundary = Optional.of(parsePipelineBoundary("from"));
        }

        FlowChain flow = parseFlowChain();

        Optional<PipelineBoundary> outputBoundary = Optional.empty();
        if (current().isWord("to")) {
            outputBoundary = Optional.of(parsePipelineBoundary("to"));
        }

        TplToken close = expect(Kind.RBRACE, "'}'");
        return new PipelineDecl(
            name, inputType, outputType, inputBoundary, outputBoundary, flow,
            start.span().through(close.span()));
    }

    private PipelineBoundary parsePipelineBoundary(String keyword) {
        TplToken start = expectWord(keyword);
        String kind = "object";
        String target;
        Map<String, ValueExpr> options = new LinkedHashMap<>();
        if (current().isWord("subscription") || current().isWord("checkpoint")) {
            TplToken kindTok = advance();
            kind = kindTok.text();
            if ("from".equals(keyword) && "checkpoint".equals(kind)) {
                throw error(kindTok,
                    "Input boundary 'from' cannot use 'checkpoint(...)'; use 'from subscription(...)' on inputs and 'to checkpoint(...)' on outputs");
            }
            if ("to".equals(keyword) && "subscription".equals(kind)) {
                throw error(kindTok,
                    "Output boundary 'to' cannot use 'subscription(...)'; use 'to checkpoint(...)' on outputs and 'from subscription(...)' on inputs");
            }
            expect(Kind.LPAREN, "'('");
            target = at(Kind.STRING) ? advance().text() : parseKebabIdent();
            expect(Kind.RPAREN, "')'");
        } else {
            target = parseDottedKebabIdent();
            if (target.startsWith("source.")) {
                target = target.substring("source.".length());
            } else if (target.startsWith("publish.")) {
                target = target.substring("publish.".length());
            }
        }
        Optional<String> mapper = Optional.empty();
        Optional<String> javaType = Optional.empty();
        while (current().isWord("via") || current().isWord("as") || at(Kind.LBRACE)) {
            if (current().isWord("via")) {
                advance();
                mapper = Optional.of(parseDottedIdent());
            } else if (current().isWord("as")) {
                advance();
                javaType = Optional.of(parseDottedIdent());
            } else if (at(Kind.LBRACE)) {
                options.putAll(parseMapBlock().entries());
            }
        }
        return new PipelineBoundary(kind, target, mapper, javaType, options,
            start.span().through(previous().span()));
    }

    private FlowChain parseFlowChain() {
        SourceSpan startSpan = current().span();
        List<Stage> stages = new ArrayList<>();
        while (at(Kind.DOT)) {
            stages.add(parseStage());
        }
        SourceSpan endSpan = stages.isEmpty() ? startSpan : stages.get(stages.size() - 1).span();
        return new FlowChain(stages, startSpan.through(endSpan));
    }

    private Stage parseStage() {
        TplToken dot = expect(Kind.DOT, "'.'");
        TplToken verbTok = expect(Kind.IDENT, "pipeline stage combinator");
        if (verbTok.isWord("match")) {
            return parseMatchStage(dot.span());
        }
        if (verbTok.isWord("project")) {
            return parseProjectStage(dot.span());
        }
        if (verbTok.isWord("route")) {
            return parseRouteStage(dot.span());
        }
        if (verbTok.isWord("guard")) {
            return parseGuardStage(dot.span());
        }
        if (verbTok.isWord("par")) {
            return parseParallelStage(dot.span());
        }
        StepVerb verb = parseStepVerb(verbTok);
        expect(Kind.LPAREN, "'('");

        Optional<String> target = Optional.empty();
        Optional<String> connectorName = Optional.empty();
        Optional<String> operationName = Optional.empty();
        Optional<Integer> operationVersion = Optional.empty();
        Map<String, ValueExpr> namedArgs = new LinkedHashMap<>();

        if (!at(Kind.RPAREN)) {
            if (verb == StepVerb.QUERY || verb == StepVerb.QUERY_STREAM || verb == StepVerb.COMMAND) {
                ConnectorOpParsed op = parseConnectorOperationArgs();
                connectorName = op.connector();
                operationName = op.operation();
                operationVersion = op.version();
                namedArgs.putAll(op.namedArgs());
            } else if (verb == StepVerb.DYNAMIC) {
                parseNamedArgList(namedArgs);
            } else if (verb == StepVerb.RECURSE) {
                if (!at(Kind.RPAREN)) {
                    parseNamedArgList(namedArgs);
                }
            } else if (verb == StepVerb.CALL) {
                if (!isNamedArgAhead()) {
                    StringBuilder ref = new StringBuilder(parseDottedKebabIdent());
                    if (at(Kind.SLASH)) {
                        advance();
                        ref.append('/').append(parseDottedKebabIdent());
                    }
                    target = Optional.of(ref.toString());
                    if (at(Kind.COMMA)) {
                        advance();
                        parseNamedArgList(namedArgs);
                    }
                } else {
                    parseNamedArgList(namedArgs);
                }
            } else {
                // map / tap / flatMap / reduce / stream
                if (!isNamedArgAhead()) {
                    target = Optional.of(parseDottedIdent());
                    if (at(Kind.COMMA)) {
                        advance();
                        parseNamedArgList(namedArgs);
                    }
                } else {
                    parseNamedArgList(namedArgs);
                }
            }
        }
        expect(Kind.RPAREN, "')'");

        Optional<TypeRef> explicitOutputType = Optional.empty();
        if (at(Kind.ARROW)) {
            advance();
            explicitOutputType = Optional.of(parseTypeRef());
        }

        List<StepModifier> modifiers = new ArrayList<>();
        Optional<String> explicitName = Optional.empty();

        while (true) {
            if (current().isWord("as")) {
                advance();
                TplToken nameStr = expect(Kind.STRING, "step display name string");
                if (explicitName.isPresent()) {
                    throw error(nameStr, "Duplicate 'as' step name on stage");
                }
                explicitName = Optional.of(nameStr.text());
            } else if (at(Kind.DOT) && isModifierAhead()) {
                modifiers.add(parseStepModifier());
            } else {
                break;
            }
        }

        return new StepStage(
            verb, target, connectorName, operationName, operationVersion, namedArgs,
            explicitOutputType, modifiers, explicitName,
            dot.span().through(previous().span()));
    }

    private record ConnectorOpParsed(
        Optional<String> connector,
        Optional<String> operation,
        Optional<Integer> version,
        Map<String, ValueExpr> namedArgs
    ) {
    }

    private ConnectorOpParsed parseConnectorOperationArgs() {
        Optional<String> connector = Optional.empty();
        Optional<String> operation = Optional.empty();
        Optional<Integer> version = Optional.empty();
        Map<String, ValueExpr> namedArgs = new LinkedHashMap<>();

        if (!isNamedArgAhead()) {
            String first = parseKebabIdent();
            if (at(Kind.DOT)) {
                advance();
                String op = parseDottedKebabIdent();
                connector = Optional.of(first);
                operation = Optional.of(op);
            } else {
                // Single identifier e.g. archiveInvoice (native command shorthand)
                operation = Optional.of(first);
            }
            if (at(Kind.AT)) {
                advance();
                version = Optional.of(parseInt("operation version"));
            }
            if (at(Kind.COMMA)) {
                advance();
                parseNamedArgList(namedArgs);
            }
        } else {
            parseNamedArgList(namedArgs);
        }
        return new ConnectorOpParsed(connector, operation, version, namedArgs);
    }

    private boolean isNamedArgAhead() {
        if (at(Kind.IDENT) || at(Kind.STRING)) {
            Kind next = peekAt(1).kind();
            return next == Kind.EQUALS || next == Kind.COLON;
        }
        return false;
    }

    private void parseNamedArgList(Map<String, ValueExpr> out) {
        while (!at(Kind.RPAREN) && !at(Kind.EOF)) {
            String key = at(Kind.STRING) ? advance().text() : expect(Kind.IDENT, "argument name").text();
            if (at(Kind.EQUALS) || at(Kind.COLON)) {
                advance();
            } else {
                throw error(current(), "Expected '=' or ':' after argument '" + key + "'");
            }
            ValueExpr value = parseValueExpr();
            out.put(key, value);
            if (at(Kind.COMMA)) {
                advance();
            } else {
                break;
            }
        }
    }

    private StepVerb parseStepVerb(TplToken token) {
        return switch (token.text()) {
            case "map" -> StepVerb.MAP;
            case "tap" -> StepVerb.TAP;
            case "flatMap", "expand" -> StepVerb.FLAT_MAP;
            case "reduce", "collect" -> StepVerb.REDUCE;
            case "stream" -> StepVerb.STREAM;
            case "query" -> StepVerb.QUERY;
            case "queryStream" -> StepVerb.QUERY_STREAM;
            case "command" -> StepVerb.COMMAND;
            case "dynamic" -> StepVerb.DYNAMIC;
            case "call" -> StepVerb.CALL;
            case "recurse" -> StepVerb.RECURSE;
            default -> throw error(token, "Unknown pipeline stage combinator '." + token.text()
                + "' (expected map, tap, flatMap, reduce, stream, query, queryStream, command, dynamic, call, recurse, or match)");
        };
    }

    private boolean isModifierAhead() {
        TplToken next = peekAt(1);
        if (next.kind() != Kind.IDENT) {
            return false;
        }
        return switch (next.text()) {
            case "capture", "await", "after", "before", "inboundMapper", "outboundMapper", "terminal" -> true;
            default -> false;
        };
    }

    private StepModifier parseStepModifier() {
        TplToken dot = expect(Kind.DOT, "'.'");
        TplToken mod = expect(Kind.IDENT, "step modifier");
        return switch (mod.text()) {
            case "capture" -> {
                expect(Kind.LPAREN, "'('");
                List<String> fields = new ArrayList<>();
                while (!at(Kind.RPAREN) && !at(Kind.EOF)) {
                    fields.add(parseDottedIdent());
                    if (at(Kind.COMMA)) {
                        advance();
                    } else {
                        break;
                    }
                }
                TplToken close = expect(Kind.RPAREN, "')'");
                yield new CaptureModifier(fields, dot.span().through(close.span()));
            }
            case "await" -> {
                expect(Kind.LPAREN, "'('");
                Map<String, ValueExpr> args = new LinkedHashMap<>();
                if (!at(Kind.RPAREN)) {
                    parseNamedArgList(args);
                }
                TplToken close = expect(Kind.RPAREN, "')'");
                yield new AwaitModifier(args, dot.span().through(close.span()));
            }
            case "after", "before" -> {
                boolean before = mod.isWord("before");
                expect(Kind.LPAREN, "'('");
                String aspectName = parseKebabIdent();
                TplToken close = expect(Kind.RPAREN, "')'");
                yield new AspectModifier(before, aspectName, dot.span().through(close.span()));
            }
            case "inboundMapper", "outboundMapper" -> {
                boolean inbound = mod.isWord("inboundMapper");
                expect(Kind.LPAREN, "'('");
                String mapperRef = parseDottedIdent();
                TplToken close = expect(Kind.RPAREN, "')'");
                yield new MapperModifier(inbound, mapperRef, dot.span().through(close.span()));
            }
            case "terminal" -> new TerminalModifier(dot.span().through(mod.span()));
            default -> throw error(mod, "Unknown step modifier '." + mod.text() + "'");
        };
    }

    private MatchStage parseMatchStage(SourceSpan startSpan) {
        if (matchDepth >= MAX_MATCH_DEPTH) {
            throw new TplDiagnosticException(startSpan,
                "Nested .match exceeds maximum supported depth (" + MAX_MATCH_DEPTH + ")");
        }
        matchDepth++;
        try {
            Optional<String> explicitTargetUnion = Optional.empty();
            if (at(Kind.ARROW)) {
                advance();
                explicitTargetUnion = Optional.of(parseDottedIdent());
            }
            expect(Kind.LBRACE, "'{'");
            List<MatchArm> arms = new ArrayList<>();
            while (!at(Kind.RBRACE) && !at(Kind.EOF)) {
                arms.add(parseMatchArm());
                if (at(Kind.COMMA) || at(Kind.SEMICOLON)) {
                    advance();
                }
            }
            TplToken close = expect(Kind.RBRACE, "'}'");
            if (at(Kind.ARROW)) {
                if (explicitTargetUnion.isPresent()) {
                    throw error(current(), "Duplicate target union annotation on .match");
                }
                advance();
                explicitTargetUnion = Optional.of(parseDottedIdent());
            }
            if (arms.isEmpty()) {
                throw new TplDiagnosticException(startSpan.through(close.span()), ".match block must declare at least one arm");
            }
            return new MatchStage(explicitTargetUnion, arms, startSpan.through(previous().span()));
        } finally {
            matchDepth--;
        }
    }

    private MatchArm parseMatchArm() {
        TplToken variant = expect(Kind.IDENT, "union variant name");
        Optional<String> binding = Optional.empty();
        if (at(Kind.LPAREN)) {
            advance();
            binding = Optional.of(expect(Kind.IDENT, "variant binding variable").text());
            expect(Kind.RPAREN, "')'");
        }
        expect(Kind.FAT_ARROW, "'=>'");
        ArmBody body = parseArmBody(binding);
        return new MatchArm(variant.text(), binding, body, variant.span().through(body.span()));
    }

    private ArmBody parseArmBody(Optional<String> binding) {
        TplToken tok = current();
        if (tok.isWord("bypass")) {
            advance();
            return new BypassArm(tok.span());
        }
        if (tok.isWord("terminal")) {
            advance();
            if (at(Kind.LPAREN)) {
                advance();
                if (at(Kind.DOT)) {
                    FlowChain flow = parseFlowChain();
                    TplToken close = expect(Kind.RPAREN, "')'");
                    return new TerminalArm(Optional.of(flow), tok.span().through(close.span()));
                }
                // terminal(a) pass-through
                if (at(Kind.IDENT)) {
                    TplToken identTok = advance();
                    if (binding.isEmpty() || !identTok.text().equals(binding.orElseThrow())) {
                        throw error(identTok,
                            binding.isPresent()
                                ? "Unknown binding '" + identTok.text() + "' in terminal(...); expected '"
                                    + binding.orElseThrow() + "'"
                                : "Unexpected identifier '" + identTok.text()
                                    + "' in terminal(...); arm declares no binding");
                    }
                }
                TplToken close = expect(Kind.RPAREN, "')'");
                return new TerminalArm(Optional.empty(), tok.span().through(close.span()));
            }
            return new TerminalArm(Optional.empty(), tok.span());
        }
        if (at(Kind.DOT)) {
            FlowChain flow = parseFlowChain();
            return new FlowArm(flow, flow.span());
        }
        if (at(Kind.IDENT) && binding.isPresent() && tok.text().equals(binding.orElseThrow())) {
            advance();
            return new BypassArm(tok.span());
        }
        throw error(tok, "Expected match arm body ('.stage...', 'bypass', '"
            + binding.orElse("<binding>") + "', or 'terminal(...)')");
    }

    private ValueExpr parseValueExpr() {
        ValueExpr left = parsePrimaryValue();
        if (at(Kind.PIPE_GT)) {
            advance();
            ValueExpr right = at(Kind.LPAREN) ? parseInlineProjectorVal() : parsePrimaryValue();
            return new PipeVal(left, right, left.span().through(right.span()));
        }
        return left;
    }

    private InlineProjectorVal parseInlineProjectorVal() {
        TplToken open = expect(Kind.LPAREN, "'('");
        String pendingParam = expect(Kind.IDENT, "pending operation output parameter name").text();
        expect(Kind.COMMA, "','");
        String answerParam = expect(Kind.IDENT, "completion payload parameter name").text();
        expect(Kind.RPAREN, "')'");
        expect(Kind.FAT_ARROW, "'=>'");
        ExprAst body = parsePureExpr();
        return new InlineProjectorVal(pendingParam, answerParam, body, open.span().through(body.span()));
    }

    private ProjectStage parseProjectStage(SourceSpan startSpan) {
        String inputParam = "it";
        Optional<String> explicitOutputType = Optional.empty();
        if (at(Kind.LPAREN)) {
            advance();
            inputParam = expect(Kind.IDENT, "projection input parameter name").text();
            expect(Kind.RPAREN, "')'");
            if (at(Kind.FAT_ARROW)) {
                advance();
            }
        }
        if (at(Kind.ARROW)) {
            advance();
            explicitOutputType = Optional.of(expect(Kind.IDENT, "target record type").text());
        } else if (at(Kind.IDENT) && peekAt(1).kind() == Kind.LBRACE) {
            explicitOutputType = Optional.of(advance().text());
        }
        Map<String, ExprAst> fields = parseRecordFieldExprBlock();
        StageTail tail = parseStageTail();
        return new ProjectStage(
            inputParam, explicitOutputType, fields, tail.explicitName(), tail.modifiers(),
            startSpan.through(previous().span()));
    }

    private RouteStage parseRouteStage(SourceSpan startSpan) {
        String inputParam = "it";
        Optional<String> explicitOutputType = Optional.empty();
        if (at(Kind.LPAREN)) {
            advance();
            inputParam = expect(Kind.IDENT, "route input parameter name").text();
            expect(Kind.RPAREN, "')'");
            if (at(Kind.FAT_ARROW)) {
                advance();
            }
        }
        if (at(Kind.ARROW)) {
            advance();
            explicitOutputType = Optional.of(expect(Kind.IDENT, "target union or record type").text());
        }
        expect(Kind.LBRACE, "'{'");
        List<RouteBranch> branches = new ArrayList<>();
        ExprAst otherwise = null;
        while (!at(Kind.RBRACE) && !at(Kind.EOF)) {
            if (current().isWord("when")) {
                TplToken whenTok = advance();
                ExprAst condition = parsePureExpr();
                expect(Kind.FAT_ARROW, "'=>'");
                ExprAst result = parseRouteArmResult();
                branches.add(new RouteBranch(condition, result, whenTok.span().through(result.span())));
            } else if (current().isWord("otherwise")) {
                TplToken otherTok = advance();
                if (otherwise != null) {
                    throw error(otherTok, "Duplicate 'otherwise' branch in .route");
                }
                expect(Kind.FAT_ARROW, "'=>'");
                otherwise = parseRouteArmResult();
            } else {
                throw error(current(), "Expected 'when' or 'otherwise' inside .route block, got '" + current().text() + "'");
            }
            if (at(Kind.COMMA) || at(Kind.SEMICOLON)) {
                advance();
            }
        }
        TplToken close = expect(Kind.RBRACE, "'}'");
        if (branches.isEmpty()) {
            throw new TplDiagnosticException(startSpan.through(close.span()),
                ".route block must declare at least one 'when' branch");
        }
        if (otherwise == null) {
            throw new TplDiagnosticException(startSpan.through(close.span()),
                ".route block must declare a total 'otherwise => ...' fallback branch");
        }
        StageTail tail = parseStageTail();
        return new RouteStage(
            inputParam, explicitOutputType, branches, otherwise, tail.explicitName(), tail.modifiers(),
            startSpan.through(previous().span()));
    }

    private GuardStage parseGuardStage(SourceSpan startSpan) {
        expect(Kind.LPAREN, "'('");
        String inputParam = "it";
        if (at(Kind.IDENT) && peekAt(1).kind() == Kind.FAT_ARROW) {
            inputParam = advance().text();
            advance(); // '=>'
        }
        ExprAst predicate = parsePureExpr();
        expect(Kind.COMMA, "',' before guard rejection specification");
        String rejectCode = null;
        ExprAst rejectReason = null;
        if (current().isWord("reject")) {
            advance();
            if (at(Kind.EQUALS) || at(Kind.COLON)) {
                advance();
            } else {
                throw error(current(), "Expected '=' or ':' after 'reject'");
            }
            expect(Kind.LBRACE, "'{'");
            while (!at(Kind.RBRACE) && !at(Kind.EOF)) {
                String key = expect(Kind.IDENT, "reject field ('code' or 'reason')").text();
                if (at(Kind.EQUALS) || at(Kind.COLON)) {
                    advance();
                } else {
                    throw error(current(), "Expected '=' or ':' after '" + key + "'");
                }
                if ("code".equals(key)) {
                    rejectCode = expect(Kind.STRING, "reject code string").text();
                } else if ("reason".equals(key)) {
                    rejectReason = parsePureExpr();
                } else {
                    throw error(previous(), "Unknown guard reject property '" + key + "' (expected 'code' or 'reason')");
                }
                if (at(Kind.COMMA) || at(Kind.SEMICOLON)) {
                    advance();
                }
            }
            expect(Kind.RBRACE, "'}'");
        } else {
            while (!at(Kind.RPAREN) && !at(Kind.EOF)) {
                String key = expect(Kind.IDENT, "guard argument ('code' or 'reason')").text();
                if (at(Kind.EQUALS) || at(Kind.COLON)) {
                    advance();
                } else {
                    throw error(current(), "Expected '=' or ':' after '" + key + "'");
                }
                if ("code".equals(key)) {
                    rejectCode = expect(Kind.STRING, "reject code string").text();
                } else if ("reason".equals(key)) {
                    rejectReason = parsePureExpr();
                } else {
                    throw error(previous(), "Unknown guard argument '" + key + "' (expected 'reject', 'code', or 'reason')");
                }
                if (at(Kind.COMMA)) {
                    advance();
                } else {
                    break;
                }
            }
        }
        TplToken close = expect(Kind.RPAREN, "')'");
        if (rejectCode == null || rejectCode.isBlank()) {
            throw new TplDiagnosticException(startSpan.through(close.span()),
                ".guard requires a non-blank reject code string");
        }
        if (rejectReason == null) {
            throw new TplDiagnosticException(startSpan.through(close.span()),
                ".guard requires a reject reason expression");
        }
        StageTail tail = parseStageTail();
        return new GuardStage(
            inputParam, predicate, rejectCode, rejectReason, tail.explicitName(), tail.modifiers(),
            startSpan.through(previous().span()));
    }

    private ParallelStage parseParallelStage(SourceSpan startSpan) {
        Optional<String> explicitOutputType = Optional.empty();
        if (at(Kind.ARROW)) {
            advance();
            explicitOutputType = Optional.of(expect(Kind.IDENT, "join record type").text());
        }
        expect(Kind.LBRACE, "'{'");
        List<ParallelArm> arms = new ArrayList<>();
        while (!at(Kind.RBRACE) && !at(Kind.EOF)) {
            TplToken armNameTok = expect(Kind.IDENT, "parallel arm name");
            if (at(Kind.EQUALS) || at(Kind.COLON)) {
                advance();
            } else {
                throw error(current(), "Expected '=' or ':' after parallel arm name '" + armNameTok.text() + "'");
            }
            FlowChain armFlow = parseFlowChain();
            if (armFlow.stages().isEmpty()) {
                throw error(current(), "Parallel arm '" + armNameTok.text() + "' must declare at least one chained stage");
            }
            arms.add(new ParallelArm(armNameTok.text(), armFlow, armNameTok.span().through(armFlow.span())));
            if (at(Kind.COMMA) || at(Kind.SEMICOLON)) {
                advance();
            }
        }
        TplToken close = expect(Kind.RBRACE, "'}'");
        if (at(Kind.ARROW)) {
            if (explicitOutputType.isPresent()) {
                throw error(current(), "Duplicate join target record type on .par");
            }
            advance();
            explicitOutputType = Optional.of(expect(Kind.IDENT, "join record type").text());
        }
        StageTail tail = parseStageTail();
        return new ParallelStage(
            explicitOutputType, arms, tail.explicitName(), tail.modifiers(),
            startSpan.through(previous().span()));
    }

    private record StageTail(Optional<String> explicitName, List<StepModifier> modifiers) {
    }

    private StageTail parseStageTail() {
        List<StepModifier> modifiers = new ArrayList<>();
        Optional<String> explicitName = Optional.empty();
        while (true) {
            if (current().isWord("as")) {
                advance();
                TplToken nameStr = expect(Kind.STRING, "step display name string");
                if (explicitName.isPresent()) {
                    throw error(nameStr, "Duplicate 'as' step name on stage");
                }
                explicitName = Optional.of(nameStr.text());
            } else if (at(Kind.DOT) && isModifierAhead()) {
                modifiers.add(parseStepModifier());
            } else {
                break;
            }
        }
        return new StageTail(explicitName, modifiers);
    }

    private ExprAst parseRouteArmResult() {
        TplToken tok = current();
        if (at(Kind.IDENT) && Character.isLowerCase(tok.text().charAt(0))) {
            if (peekAt(1).kind() == Kind.LBRACE) {
                advance();
                Map<String, ExprAst> fields = parseRecordFieldExprBlock();
                SourceSpan span = tok.span().through(previous().span());
                return new VariantExpr(tok.text(), new RecordExpr(Optional.empty(), fields, span), span);
            }
            if (peekAt(1).kind() == Kind.LPAREN) {
                // Distinguish known pure builtins (e.g. concat(...)) from variant(payload)
                String name = tok.text();
                boolean isKnownFunc = org.pipelineframework.config.expression.PureExpr.Builtin.fromSymbol(name).isPresent()
                    || "present".equals(name) || "absent".equals(name) || "isNull".equals(name) || "round".equals(name);
                if (!isKnownFunc) {
                    advance();
                    advance(); // '('
                    ExprAst payload = parsePureExpr();
                    TplToken close = expect(Kind.RPAREN, "')'");
                    return new VariantExpr(name, payload, tok.span().through(close.span()));
                }
            }
        }
        return parsePureExpr();
    }

    private Map<String, ExprAst> parseRecordFieldExprBlock() {
        expect(Kind.LBRACE, "'{'");
        Map<String, ExprAst> fields = new LinkedHashMap<>();
        while (!at(Kind.RBRACE) && !at(Kind.EOF)) {
            TplToken fieldTok = expect(Kind.IDENT, "field name");
            if (at(Kind.EQUALS) || at(Kind.COLON)) {
                advance();
            } else {
                throw error(current(), "Expected '=' or ':' after field '" + fieldTok.text() + "'");
            }
            ExprAst expr = parsePureExpr();
            if (fields.putIfAbsent(fieldTok.text(), expr) != null) {
                throw error(fieldTok, "Duplicate field '" + fieldTok.text() + "' in record projection");
            }
            if (at(Kind.COMMA) || at(Kind.SEMICOLON)) {
                advance();
            }
        }
        expect(Kind.RBRACE, "'}'");
        return fields;
    }

    // ---- Pure inline expression Pratt/precedence parser (ADR-0097) ----

    private ExprAst parsePureExpr() {
        return parseOrExpr();
    }

    private ExprAst parseOrExpr() {
        ExprAst left = parseAndExpr();
        while (at(Kind.OROR)) {
            advance();
            ExprAst right = parseAndExpr();
            left = new BinaryExpr("||", left, right, left.span().through(right.span()));
        }
        return left;
    }

    private ExprAst parseAndExpr() {
        ExprAst left = parseEqualityExpr();
        while (at(Kind.ANDAND)) {
            advance();
            ExprAst right = parseEqualityExpr();
            left = new BinaryExpr("&&", left, right, left.span().through(right.span()));
        }
        return left;
    }

    private ExprAst parseEqualityExpr() {
        ExprAst left = parseComparisonExpr();
        while (at(Kind.EQEQ) || at(Kind.BANGEQ)) {
            String op = advance().text();
            ExprAst right = parseComparisonExpr();
            left = new BinaryExpr(op, left, right, left.span().through(right.span()));
        }
        return left;
    }

    private ExprAst parseComparisonExpr() {
        ExprAst left = parseCoalesceExpr();
        while (at(Kind.LT) || at(Kind.LTE) || at(Kind.GT) || at(Kind.GTE)) {
            String op = advance().text();
            ExprAst right = parseCoalesceExpr();
            left = new BinaryExpr(op, left, right, left.span().through(right.span()));
        }
        return left;
    }

    private ExprAst parseCoalesceExpr() {
        ExprAst left = parseAdditiveExpr();
        if (at(Kind.QMARK_QMARK)) {
            advance();
            ExprAst right = parseCoalesceExpr(); // right-associative: a ?? b ?? c == a ?? (b ?? c)
            return new CoalesceExpr(left, right, left.span().through(right.span()));
        }
        return left;
    }

    private ExprAst parseAdditiveExpr() {
        ExprAst left = parseMultiplicativeExpr();
        while (at(Kind.PLUS) || at(Kind.MINUS)) {
            String op = advance().text();
            ExprAst right = parseMultiplicativeExpr();
            left = new BinaryExpr(op, left, right, left.span().through(right.span()));
        }
        return left;
    }

    private ExprAst parseMultiplicativeExpr() {
        ExprAst left = parseUnaryExpr();
        while (at(Kind.STAR) || at(Kind.SLASH)) {
            String op = advance().text();
            ExprAst right = parseUnaryExpr();
            left = new BinaryExpr(op, left, right, left.span().through(right.span()));
        }
        return left;
    }

    private ExprAst parseUnaryExpr() {
        if (at(Kind.BANG)) {
            TplToken tok = advance();
            ExprAst operand = parseUnaryExpr();
            return new UnaryExpr("!", operand, tok.span().through(operand.span()));
        }
        if (at(Kind.MINUS)) {
            TplToken tok = advance();
            if (at(Kind.INT)) {
                TplToken num = advance();
                SourceSpan fullSpan = tok.span().through(num.span());
                return new IntExpr(parseLongLiteral("-" + num.text(), fullSpan), fullSpan);
            }
            ExprAst operand = parseUnaryExpr();
            return new UnaryExpr("-", operand, tok.span().through(operand.span()));
        }
        return parsePostfixExpr();
    }

    private ExprAst parsePostfixExpr() {
        ExprAst expr = parsePrimaryExpr();
        while (at(Kind.DOT) && current().immediatelyFollows(previous())
            && peekAt(1).kind() == Kind.IDENT && peekAt(1).immediatelyFollows(current())) {
            advance(); // '.'
            TplToken field = advance();
            expr = new FieldExpr(expr, field.text(), expr.span().through(field.span()));
        }
        return expr;
    }

    private ExprAst parsePrimaryExpr() {
        TplToken tok = current();
        if (at(Kind.LPAREN)) {
            TplToken open = advance();
            enterValueNesting(open);
            try {
                ExprAst inner = parsePureExpr();
                expect(Kind.RPAREN, "')'");
                return inner;
            } finally {
                valueDepth--;
            }
        }
        if (at(Kind.STRING)) {
            advance();
            return new StringExpr(tok.text(), tok.span());
        }
        if (at(Kind.INT)) {
            advance();
            return new IntExpr(parseLongLiteral(tok.text(), tok.span()), tok.span());
        }
        if (at(Kind.DECIMAL)) {
            advance();
            return new DecimalExpr(new BigDecimal(tok.text()), tok.span());
        }
        if (tok.isWord("true") || tok.isWord("false")) {
            advance();
            return new BoolExpr(tok.isWord("true"), tok.span());
        }
        if (tok.isWord("null")) {
            advance();
            return new NullExpr(tok.span());
        }
        if (tok.isWord("absent")) {
            advance();
            return new AbsentExpr(tok.span());
        }
        if (tok.isWord("when") && peekAt(1).kind() == Kind.LBRACE) {
            return parseWhenExprAst();
        }
        if (at(Kind.LBRACE)) {
            Map<String, ExprAst> fields = parseRecordFieldExprBlock();
            return new RecordExpr(Optional.empty(), fields, tok.span().through(previous().span()));
        }
        if (at(Kind.IDENT)) {
            advance();
            if (at(Kind.LBRACE)) {
                Map<String, ExprAst> fields = parseRecordFieldExprBlock();
                SourceSpan span = tok.span().through(previous().span());
                if (Character.isLowerCase(tok.text().charAt(0))) {
                    return new VariantExpr(tok.text(), new RecordExpr(Optional.empty(), fields, span), span);
                }
                return new RecordExpr(Optional.of(tok.text()), fields, span);
            }
            if (at(Kind.LPAREN)) {
                advance();
                List<ExprAst> args = new ArrayList<>();
                while (!at(Kind.RPAREN) && !at(Kind.EOF)) {
                    args.add(parsePureExpr());
                    if (at(Kind.COMMA)) {
                        advance();
                    } else {
                        break;
                    }
                }
                TplToken close = expect(Kind.RPAREN, "')'");
                return new CallExpr(tok.text(), args, tok.span().through(close.span()));
            }
            return new VarExpr(tok.text(), tok.span());
        }
        throw error(tok, "Expected pure expression, got '" + tok.text() + "'");
    }

    private WhenExprAst parseWhenExprAst() {
        TplToken start = expectWord("when");
        expect(Kind.LBRACE, "'{'");
        List<RouteBranch> branches = new ArrayList<>();
        ExprAst otherwise = null;
        while (!at(Kind.RBRACE) && !at(Kind.EOF)) {
            if (current().isWord("when")) {
                TplToken w = advance();
                ExprAst cond = parsePureExpr();
                expect(Kind.FAT_ARROW, "'=>'");
                ExprAst res = parseRouteArmResult();
                branches.add(new RouteBranch(cond, res, w.span().through(res.span())));
            } else if (current().isWord("otherwise")) {
                TplToken o = advance();
                if (otherwise != null) {
                    throw error(o, "Duplicate 'otherwise' branch in when expression");
                }
                expect(Kind.FAT_ARROW, "'=>'");
                otherwise = parseRouteArmResult();
            } else {
                // Allow concise `cond => result` inside `when { ... }` as well
                ExprAst cond = parsePureExpr();
                expect(Kind.FAT_ARROW, "'=>'");
                ExprAst res = parseRouteArmResult();
                branches.add(new RouteBranch(cond, res, cond.span().through(res.span())));
            }
            if (at(Kind.COMMA) || at(Kind.SEMICOLON)) {
                advance();
            }
        }
        TplToken close = expect(Kind.RBRACE, "'}'");
        if (branches.isEmpty()) {
            throw new TplDiagnosticException(start.span().through(close.span()),
                "when expression requires at least one branch");
        }
        if (otherwise == null) {
            throw new TplDiagnosticException(start.span().through(close.span()),
                "when expression requires a total 'otherwise => ...' branch");
        }
        return new WhenExprAst(branches, otherwise, start.span().through(close.span()));
    }

    private ValueExpr parsePrimaryValue() {
        TplToken tok = current();
        if (at(Kind.STRING)) {
            advance();
            return new StringVal(tok.text(), tok.span());
        }
        if (at(Kind.DURATION)) {
            advance();
            return new DurationVal(tok.text(), tok.span());
        }
        if (at(Kind.INT)) {
            advance();
            return new IntVal(parseLongLiteral(tok.text(), tok.span()), tok.span());
        }
        if (at(Kind.DECIMAL)) {
            advance();
            return new DecimalVal(tok.text(), tok.span());
        }
        if (at(Kind.MINUS)) {
            advance();
            TplToken num = current();
            if (at(Kind.INT)) {
                advance();
                SourceSpan fullSpan = tok.span().through(num.span());
                return new IntVal(parseLongLiteral("-" + num.text(), fullSpan), fullSpan);
            }
            if (at(Kind.DECIMAL)) {
                advance();
                return new DecimalVal("-" + num.text(), tok.span().through(num.span()));
            }
            throw error(num, "Expected number after '-'");
        }
        if (at(Kind.LBRACKET)) {
            return parseListVal();
        }
        if (at(Kind.LBRACE)) {
            return parseMapBlock();
        }
        if (tok.isWord("true") || tok.isWord("false")) {
            advance();
            return new BoolVal(tok.isWord("true"), tok.span());
        }
        if (tok.isWord("include") && peekAt(1).kind() == Kind.LPAREN) {
            advance();
            advance(); // '('
            TplToken path = expect(Kind.STRING, "relative asset path string inside include(...)");
            TplToken close = expect(Kind.RPAREN, "')'");
            return new IncludeVal(path.text(), tok.span().through(close.span()));
        }
        if (at(Kind.IDENT)) {
            String ident = parseDottedKebabIdent();
            if (at(Kind.LPAREN)) {
                TplToken open = advance();
                enterValueNesting(open);
                try {
                    List<ValueExpr> positional = new ArrayList<>();
                    Map<String, ValueExpr> named = new LinkedHashMap<>();
                    while (!at(Kind.RPAREN) && !at(Kind.EOF)) {
                        if (isNamedArgAhead()) {
                            String key = at(Kind.STRING) ? advance().text() : expect(Kind.IDENT, "argument name").text();
                            advance(); // '=' or ':'
                            named.put(key, parseValueExpr());
                        } else {
                            positional.add(parseValueExpr());
                        }
                        if (at(Kind.COMMA)) {
                            advance();
                        } else {
                            break;
                        }
                    }
                    TplToken close = expect(Kind.RPAREN, "')'");
                    return new CallVal(ident, positional, named, tok.span().through(close.span()));
                } finally {
                    valueDepth--;
                }
            }
            return new IdentVal(ident, tok.span().through(previous().span()));
        }
        throw error(tok, "Expected value expression, got '" + tok.text() + "'");
    }

    private ListVal parseListVal() {
        TplToken open = expect(Kind.LBRACKET, "'['");
        enterValueNesting(open);
        try {
            List<ValueExpr> items = new ArrayList<>();
            while (!at(Kind.RBRACKET) && !at(Kind.EOF)) {
                items.add(parseValueExpr());
                if (at(Kind.COMMA)) {
                    advance();
                } else {
                    break;
                }
            }
            TplToken close = expect(Kind.RBRACKET, "']'");
            return new ListVal(items, open.span().through(close.span()));
        } finally {
            valueDepth--;
        }
    }

    private MapVal parseMapBlock() {
        TplToken open = expect(Kind.LBRACE, "'{'");
        enterValueNesting(open);
        try {
            Map<String, ValueExpr> entries = new LinkedHashMap<>();
            while (!at(Kind.RBRACE) && !at(Kind.EOF)) {
                String key;
                if (at(Kind.STRING)) {
                    key = advance().text();
                } else {
                    key = parseDottedKebabIdent();
                }
                if (at(Kind.EQUALS) || at(Kind.COLON)) {
                    advance();
                } else {
                    throw error(current(), "Expected '=' or ':' after key '" + key + "'");
                }
                ValueExpr value = parseValueExpr();
                entries.put(key, value);
                if (at(Kind.COMMA) || at(Kind.SEMICOLON)) {
                    advance();
                }
            }
            TplToken close = expect(Kind.RBRACE, "'}'");
            return new MapVal(entries, open.span().through(close.span()));
        } finally {
            valueDepth--;
        }
    }

    private void enterValueNesting(TplToken tok) {
        if (valueDepth >= MAX_VALUE_DEPTH) {
            throw error(tok, "Value nesting exceeds maximum supported depth (" + MAX_VALUE_DEPTH + ")");
        }
        valueDepth++;
    }

    private static long parseLongLiteral(String text, SourceSpan span) {
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            throw new TplDiagnosticException(span, "Integer literal out of 64-bit signed range: '" + text + "'", e);
        }
    }

    private String parseDottedIdent() {
        TplToken first = expect(Kind.IDENT, "identifier");
        StringBuilder sb = new StringBuilder(first.text());
        TplToken prev = first;
        while (at(Kind.DOT) && current().immediatelyFollows(prev)
            && peekAt(1).kind() == Kind.IDENT && peekAt(1).immediatelyFollows(current())) {
            advance();
            prev = advance();
            sb.append('.').append(prev.text());
        }
        return sb.toString();
    }

    private String parseKebabIdent() {
        TplToken first = expect(Kind.IDENT, "identifier");
        StringBuilder sb = new StringBuilder(first.text());
        TplToken prev = first;
        while (at(Kind.MINUS) && current().immediatelyFollows(prev)
            && peekAt(1).kind() == Kind.IDENT && peekAt(1).immediatelyFollows(current())) {
            advance(); // '-'
            prev = advance();
            sb.append('-').append(prev.text());
        }
        return sb.toString();
    }

    private String parseDottedKebabIdent() {
        StringBuilder sb = new StringBuilder(parseKebabIdent());
        while (at(Kind.DOT) && current().immediatelyFollows(previous())
            && peekAt(1).kind() == Kind.IDENT && peekAt(1).immediatelyFollows(current())) {
            advance();
            sb.append('.').append(parseKebabIdent());
        }
        return sb.toString();
    }

    private int parseInt(String description) {
        TplToken tok = expect(Kind.INT, description);
        try {
            return Integer.parseInt(tok.text());
        } catch (NumberFormatException e) {
            throw error(tok, "Invalid integer for " + description + ": '" + tok.text() + "'");
        }
    }

    private TplToken current() {
        return tokens.get(pos);
    }

    private TplToken previous() {
        return tokens.get(Math.max(0, pos - 1));
    }

    private TplToken peekAt(int offset) {
        int idx = Math.min(pos + offset, tokens.size() - 1);
        return tokens.get(idx);
    }

    private boolean at(Kind kind) {
        return current().kind() == kind;
    }

    private TplToken advance() {
        TplToken tok = current();
        if (pos < tokens.size() - 1) {
            pos++;
        }
        return tok;
    }

    private TplToken expect(Kind kind, String expected) {
        TplToken tok = current();
        if (tok.kind() != kind) {
            throw error(tok, "Expected " + expected + " but found '" + tok.text() + "'");
        }
        return advance();
    }

    private TplToken expectWord(String word) {
        TplToken tok = current();
        if (!tok.isWord(word)) {
            throw error(tok, "Expected '" + word + "' but found '" + tok.text() + "'");
        }
        return advance();
    }

    private TplDiagnosticException error(TplToken token, String message) {
        return new TplDiagnosticException(token.span(), message);
    }
}
