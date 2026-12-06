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
 *
 * <p>Uses spaces-only indentation blocks (no braces, no {@code =>}, no {@code |>}) and the
 * austere {@code <verb> <InputType>[*] [using <target>] [via <mapper>] [and <plugin>]* [(params)]}
 * sentence grammar.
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
        skipNewlines();
        SourceSpan startSpan = current().span();
        Optional<String> modulePackage = Optional.empty();
        Optional<AppDecl> app = Optional.empty();
        List<ImportDecl> imports = new ArrayList<>();
        List<JavaBindDecl> javaBindings = new ArrayList<>();
        List<ConnectorDecl> connectors = new ArrayList<>();
        List<BoundaryDecl> sources = new ArrayList<>();
        List<BoundaryDecl> publishes = new ArrayList<>();
        List<HttpPayloadDecl> httpPayloads = new ArrayList<>();
        List<RepresentationDecl> representations = new ArrayList<>();
        List<PluginDecl> plugins = new ArrayList<>();
        List<BlockUseDecl> blockUses = new ArrayList<>();
        List<TypeDecl> types = new ArrayList<>();
        List<PipelineDecl> pipelines = new ArrayList<>();

        while (!at(Kind.EOF)) {
            skipNewlines();
            if (at(Kind.EOF)) {
                break;
            }
            TplToken head = current();
            if (head.isWord("module")) {
                if (modulePackage.isPresent()) {
                    throw error(head, "Duplicate 'module' declaration");
                }
                advance();
                modulePackage = Optional.of(parseDottedIdent());
                expectLineEnd();
            } else if (head.isWord("app")) {
                if (app.isPresent()) {
                    throw error(head, "Duplicate 'app' declaration");
                }
                app = Optional.of(parseAppDecl());
            } else if (head.isWord("import")) {
                advance();
                if (current().isWord("java")) {
                    throw error(head,
                        "'import java' is not supported in .tpl; use 'bind <Name> = java <fully.qualified.ClassName>' (or a 'java <package>' block)");
                } else {
                    imports.add(parseModuleImport(head.span()));
                }
            } else if (head.isWord("bind")) {
                javaBindings.add(parseJavaBindDecl(Optional.empty()));
            } else if (head.isWord("connector")) {
                connectors.add(parseConnectorDecl());
            } else if (head.isWord("source")) {
                sources.add(parseBoundaryDecl("source"));
            } else if (head.isWord("publish")) {
                publishes.add(parseBoundaryDecl("publish"));
            } else if (head.isWord("payload")) {
                httpPayloads.add(parseHttpPayloadDecl());
            } else if (head.isWord("representation")) {
                representations.add(parseRepresentationDecl());
            } else if (head.isWord("plugin")) {
                plugins.add(parsePluginDecl());
            } else if (head.isWord("aspect")) {
                throw error(head, "'aspect' has been replaced by 'plugin' in .tpl (e.g. 'plugin persist = ...')");
            } else if (head.isWord("use")) {
                blockUses.add(parseBlockUseDecl());
            } else if (head.isWord("java")) {
                parseJavaPackageBlock(types, javaBindings);
            } else if (head.isWord("record") || head.isWord("wrap") || head.isWord("alias") || head.isWord("union")) {
                types.add(parseTypeDecl(Optional.empty()));
            } else if (head.isWord("pipeline")) {
                pipelines.add(parsePipelineDecl());
            } else {
                throw error(head, "Unexpected top-level token '" + head.text()
                    + "' (expected module, app, import, bind, connector, source, publish, payload, representation, plugin, use, java, record, wrap, alias, union, or pipeline)");
            }
        }

        SourceSpan endSpan = tokens.size() >= 2 ? tokens.get(tokens.size() - 2).span() : startSpan;
        return new TplFile(
            resource,
            startSpan.through(endSpan),
            modulePackage,
            app,
            imports,
            javaBindings,
            connectors,
            sources,
            publishes,
            httpPayloads,
            representations,
            plugins,
            blockUses,
            types,
            pipelines);
    }

    private AppDecl parseAppDecl() {
        TplToken kw = expectWord("app");
        TplToken nameTok = expect(Kind.STRING, "application name string");
        Optional<String> transport = Optional.empty();
        Optional<String> platform = Optional.empty();
        SourceSpan end = nameTok.span();
        if (current().isWord("via")) {
            advance();
            TplToken t = expect(Kind.IDENT, "transport mode (grpc, rest, or local)");
            transport = Optional.of(t.text());
            end = t.span();
        }
        if (current().isWord("on")) {
            advance();
            TplToken p = expect(Kind.IDENT, "platform mode (compute or function)");
            platform = Optional.of(p.text());
            end = p.span();
        }
        expectLineEnd();
        return new AppDecl(nameTok.text(), transport, platform, kw.span().through(end));
    }

    private JavaBindDecl parseJavaBindDecl(Optional<String> javaPackage) {
        TplToken kw = expectWord("bind");
        boolean protocolContribution = false;
        String target;
        if (at(Kind.LT)) {
            advance();
            target = parseDottedIdent();
            expect(Kind.GT, "'>'");
            protocolContribution = true;
        } else {
            target = expect(Kind.IDENT, "canonical type or symbol name").text();
        }
        Optional<String> alias = Optional.empty();
        if (current().isWord("as")) {
            advance();
            alias = Optional.of(expect(Kind.IDENT, "short alias name").text());
        }
        String javaClass;
        SourceSpan end;
        if (at(Kind.EQUALS)) {
            advance();
            if (javaPackage.isEmpty()) {
                expectWord("java");
            } else if (current().isWord("java")) {
                advance();
            }
            String rawClass = parseDottedIdent();
            if (javaPackage.isPresent() && !rawClass.contains(".")) {
                javaClass = javaPackage.orElseThrow() + "." + rawClass;
            } else {
                javaClass = rawClass;
            }
            end = previous().span();
        } else if (javaPackage.isPresent()) {
            String simple = protocolContribution
                ? target.substring(target.lastIndexOf('.') + 1)
                : target;
            javaClass = javaPackage.orElseThrow() + "." + simple;
            end = previous().span();
        } else {
            throw error(current(),
                "Expected '= java <fully.qualified.ClassName>' after 'bind "
                    + (protocolContribution ? "<" + target + ">" : target) + "'");
        }
        expectLineEnd();
        return new JavaBindDecl(target, protocolContribution, alias, javaClass, kw.span().through(end));
    }

    private ImportDecl parseModuleImport(SourceSpan importSpan) {
        if (at(Kind.STRING)) {
            TplToken pathTok = advance();
            if (!pathTok.text().endsWith(".tpl")) {
                throw new TplDiagnosticException(importSpan.through(pathTok.span()),
                    "Imported TPL module path must end with '.tpl', got '" + pathTok.text() + "'");
            }
            expectLineEnd();
            return new ImportDecl(pathTok.text(), importSpan.through(pathTok.span()));
        }
        StringBuilder sb = new StringBuilder();
        TplToken first = current();
        SourceSpan end = first.span();
        if (at(Kind.DOT)) {
            sb.append(advance().text());
        } else if (at(Kind.DOTDOT)) {
            sb.append(advance().text());
        } else if (at(Kind.IDENT)) {
            sb.append(advance().text());
        } else {
            throw error(first, "Expected relative .tpl import path (e.g. ./types/common.tpl)");
        }
        while (!at(Kind.EOF) && !at(Kind.NEWLINE) && !at(Kind.DEDENT)) {
            TplToken next = current();
            if (next.kind() == Kind.SLASH || next.kind() == Kind.DOT || next.kind() == Kind.DOTDOT
                || next.kind() == Kind.MINUS || next.kind() == Kind.IDENT || next.kind() == Kind.INT) {
                if (!next.immediatelyFollows(previous())) {
                    break;
                }
                sb.append(advance().text());
                end = next.span();
            } else {
                break;
            }
        }
        String raw = sb.toString();
        if (!raw.endsWith(".tpl")) {
            throw new TplDiagnosticException(importSpan.through(end),
                "Imported TPL module path must end with '.tpl', got '" + raw + "'");
        }
        expectLineEnd();
        return new ImportDecl(raw, importSpan.through(end));
    }

    private ConnectorDecl parseConnectorDecl() {
        TplToken kw = expectWord("connector");
        String name = parseKebabIdent();
        expect(Kind.EQUALS, "'='");
        String provider = parseDottedKebabIdent();
        int version = 1;
        SourceSpan end = previous().span();
        if (at(Kind.AT)) {
            advance();
            TplToken verTok = expect(Kind.INT, "connector version integer");
            version = parsePositiveInt(verTok, "connector version");
            end = verTok.span();
        }
        Map<String, ValueExpr> config = new LinkedHashMap<>();
        if (at(Kind.LPAREN)) {
            MapVal params = parseParamMap();
            config.putAll(params.entries());
            end = params.span();
        }
        expectLineEnd();
        return new ConnectorDecl(name, provider, version, config, kw.span().through(end));
    }

    private BoundaryDecl parseBoundaryDecl(String keyword) {
        TplToken kw = expectWord(keyword);
        String name = parseKebabIdent();
        expect(Kind.EQUALS, "'='");
        String kind = parseKebabIdent();
        expect(Kind.DOT, "'.'");
        String provider = parseDottedKebabIdent();
        SourceSpan end = previous().span();
        Map<String, ValueExpr> config = new LinkedHashMap<>();
        if (at(Kind.LPAREN)) {
            MapVal params = parseParamMap();
            config.putAll(params.entries());
            end = params.span();
        }
        expectLineEnd();
        return new BoundaryDecl(name, kind, provider, config, kw.span().through(end));
    }

    private HttpPayloadDecl parseHttpPayloadDecl() {
        TplToken kw = expectWord("payload");
        String name = parseKebabIdent();
        expect(Kind.EQUALS, "'='");
        TplToken dirTok = expect(Kind.IDENT, "'upload' or 'download'");
        String direction = dirTok.text();
        if (!"upload".equals(direction) && !"download".equals(direction)) {
            throw error(dirTok,
                "Payload boundary '" + name + "' direction must be 'upload' or 'download', found '" + direction + "'");
        }
        String objectName = parseKebabIdent();
        SourceSpan end = previous().span();
        Map<String, ValueExpr> config = new LinkedHashMap<>();
        if (at(Kind.LPAREN)) {
            MapVal params = parseParamMap();
            config.putAll(params.entries());
            end = params.span();
        }
        expectLineEnd();
        return new HttpPayloadDecl(name, direction, objectName, config, kw.span().through(end));
    }

    private RepresentationDecl parseRepresentationDecl() {
        TplToken kw = expectWord("representation");
        String key = parseDottedKebabIdent();
        MapVal params = parseParamMap();
        expectLineEnd();
        return new RepresentationDecl(key, params.entries(), kw.span().through(params.span()));
    }

    private PluginDecl parsePluginDecl() {
        TplToken kw = expectWord("plugin");
        String name = parseKebabIdent();
        expect(Kind.EQUALS, "'='");
        String impl = parseDottedIdent();
        SourceSpan end = previous().span();
        Map<String, ValueExpr> config = new LinkedHashMap<>();
        if (at(Kind.LPAREN)) {
            MapVal params = parseParamMap();
            config.putAll(params.entries());
            end = params.span();
        }
        expectLineEnd();
        return new PluginDecl(name, impl, config, kw.span().through(end));
    }

    private BlockUseDecl parseBlockUseDecl() {
        TplToken useKw = expectWord("use");
        expectWord("block");
        String namespace = parseDottedKebabIdent();
        expect(Kind.SLASH, "'/'");
        String blockName = parseKebabIdent();
        String qualifiedId = namespace + "/" + blockName;
        SourceSpan end = previous().span();
        Optional<String> alias = Optional.empty();
        if (current().isWord("as")) {
            advance();
            alias = Optional.of(parseKebabIdent());
            end = previous().span();
        }
        expectLineEnd();
        Map<String, ValueExpr> bindings = new LinkedHashMap<>();
        if (at(Kind.INDENT)) {
            advance();
            while (!at(Kind.DEDENT) && !at(Kind.EOF)) {
                skipNewlines();
                if (at(Kind.DEDENT) || at(Kind.EOF)) {
                    break;
                }
                expectWord("bind");
                String capability = parseDottedKebabIdent();
                expectWord("to");
                ValueExpr target = parseBlockBindValue();
                if (bindings.putIfAbsent(capability, target) != null) {
                    throw new TplDiagnosticException(target.span(),
                        "Duplicate block capability binding for '" + capability + "'");
                }
                end = target.span();
                expectLineEnd();
            }
            expect(Kind.DEDENT, "end of block bindings");
        }
        return new BlockUseDecl(qualifiedId, alias, bindings, useKw.span().through(end));
    }

    private ValueExpr parseBlockBindValue() {
        TplToken tok = current();
        if (at(Kind.LPAREN)) {
            MapVal raw = parseParamMap();
            Map<String, ValueExpr> normalized = new LinkedHashMap<>();
            mergeBlockBindParams(normalized, raw);
            return new MapVal(normalized, raw.span());
        }
        if (tok.isWord("command") || tok.isWord("query")) {
            advance();
        }
        if (at(Kind.IDENT)) {
            String connector = parseDottedKebabIdent();
            SourceSpan end = previous().span();
            Map<String, ValueExpr> entries = new LinkedHashMap<>();
            entries.put("using", new IdentVal(connector, tok.span().through(end)));
            if (at(Kind.LPAREN)) {
                MapVal params = parseParamMap();
                mergeBlockBindParams(entries, params);
                end = params.span();
            }
            return new MapVal(entries, tok.span().through(end));
        }
        return parseValueExpr();
    }

    private void mergeBlockBindParams(Map<String, ValueExpr> entries, MapVal params) {
        for (var e : params.entries().entrySet()) {
            String k = e.getKey();
            if ("kind".equals(k)) {
                throw new TplDiagnosticException(e.getValue().span(),
                    "Block capability binding parameter must not specify 'kind'");
            }
            String targetKey;
            if ("id".equals(k)) {
                targetKey = "commandIdGenerator";
            } else if ("duplicates".equals(k)) {
                targetKey = "duplicatePolicy";
            } else {
                targetKey = k;
            }
            if (entries.putIfAbsent(targetKey, e.getValue()) != null) {
                throw new TplDiagnosticException(e.getValue().span(),
                    "Duplicate or conflicting block capability binding parameter '" + k
                        + "' (maps to '" + targetKey + "')");
            }
        }
    }

    private void parseJavaPackageBlock(List<TypeDecl> outTypes, List<JavaBindDecl> outBindings) {
        expectWord("java");
        String pkg = parseDottedIdent();
        expectLineEnd();
        expect(Kind.INDENT, "indented type or bind declarations under 'java " + pkg + "'");
        while (!at(Kind.DEDENT) && !at(Kind.EOF)) {
            skipNewlines();
            if (at(Kind.DEDENT) || at(Kind.EOF)) {
                break;
            }
            if (current().isWord("bind")) {
                outBindings.add(parseJavaBindDecl(Optional.of(pkg)));
            } else {
                outTypes.add(parseTypeDecl(Optional.of(pkg)));
            }
        }
        expect(Kind.DEDENT, "end of java package block");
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
        TplToken kw = expectWord("record");
        TplToken nameTok = expect(Kind.IDENT, "record name");
        Optional<String> javaClass = resolveOptionalJavaClass(javaPackage, nameTok.text());
        SourceSpan end = previous().span();
        expectLineEnd();

        List<FieldDecl> fields = new ArrayList<>();
        List<MappingDecl> mappings = new ArrayList<>();
        if (at(Kind.INDENT)) {
            advance();
            while (!at(Kind.DEDENT) && !at(Kind.EOF)) {
                skipNewlines();
                if (at(Kind.DEDENT) || at(Kind.EOF)) {
                    break;
                }
                if (current().isWord("mapping") && !isFieldColonAhead()) {
                    MappingDecl m = parseMappingLine();
                    mappings.add(m);
                    end = m.span();
                } else {
                    FieldDecl f = parseFieldLine();
                    fields.add(f);
                    end = f.span();
                }
            }
            expect(Kind.DEDENT, "end of record '" + nameTok.text() + "'");
        }
        return new RecordDecl(nameTok.text(), fields, javaClass, mappings, kw.span().through(end));
    }

    private boolean isFieldColonAhead() {
        // Distinguish field named "mapping: string" / "mapping?: string" from "mapping persistence to ..."
        if (peekAt(1).kind() == Kind.COLON) {
            return true;
        }
        return peekAt(1).kind() == Kind.QUESTION && peekAt(2).kind() == Kind.COLON;
    }

    private FieldDecl parseFieldLine() {
        TplToken nameTok = expect(Kind.IDENT, "field name");
        boolean optionalPresence = false;
        if (at(Kind.QUESTION)) {
            advance();
            optionalPresence = true;
        }
        expect(Kind.COLON, "':'");
        TypeRef typeRef = parseTypeRef(false);
        SourceSpan end = typeRef.span();
        Map<String, ValueExpr> constraints = new LinkedHashMap<>();
        if (at(Kind.LPAREN)) {
            MapVal params = parseParamMap();
            constraints.putAll(params.entries());
            end = params.span();
        }
        expectLineEnd();
        return new FieldDecl(nameTok.text(), optionalPresence, typeRef, constraints, nameTok.span().through(end));
    }

    private WrapDecl parseWrapDecl(Optional<String> javaPackage) {
        TplToken kw = expectWord("wrap");
        TplToken nameTok = expect(Kind.IDENT, "wrapper type name");
        Optional<String> javaClass = resolveOptionalJavaClass(javaPackage, nameTok.text());
        expect(Kind.EQUALS, "'='");
        TypeRef wrapped = parseTypeRef(false);
        SourceSpan end = wrapped.span();
        Map<String, ValueExpr> constraints = new LinkedHashMap<>();
        if (at(Kind.LPAREN)) {
            MapVal params = parseParamMap();
            constraints.putAll(params.entries());
            end = params.span();
        }
        expectLineEnd();
        List<MappingDecl> mappings = parseIndentedMappings();
        if (!mappings.isEmpty()) {
            end = mappings.get(mappings.size() - 1).span();
        }
        return new WrapDecl(nameTok.text(), wrapped, constraints, javaClass, mappings, kw.span().through(end));
    }

    private AliasDecl parseAliasDecl(Optional<String> javaPackage) {
        TplToken kw = expectWord("alias");
        TplToken nameTok = expect(Kind.IDENT, "alias type name");
        Optional<String> javaClass = resolveOptionalJavaClass(javaPackage, nameTok.text());
        expect(Kind.EQUALS, "'='");
        TypeRef target = parseTypeRef(false);
        expectLineEnd();
        return new AliasDecl(nameTok.text(), target, javaClass, kw.span().through(target.span()));
    }

    private UnionDecl parseUnionDecl(Optional<String> javaPackage) {
        TplToken kw = expectWord("union");
        TplToken nameTok = expect(Kind.IDENT, "union type name");
        Optional<String> javaClass = resolveOptionalJavaClass(javaPackage, nameTok.text());
        expectLineEnd();
        expect(Kind.INDENT, "indented union variants under 'union " + nameTok.text() + "'");
        List<UnionVariantDecl> variants = new ArrayList<>();
        List<MappingDecl> mappings = new ArrayList<>();
        SourceSpan end = nameTok.span();
        while (!at(Kind.DEDENT) && !at(Kind.EOF)) {
            skipNewlines();
            if (at(Kind.DEDENT) || at(Kind.EOF)) {
                break;
            }
            if (current().isWord("mapping") && !isFieldColonAhead()) {
                MappingDecl m = parseMappingLine();
                mappings.add(m);
                end = m.span();
            } else {
                TplToken discTok = expect(Kind.IDENT, "union variant name");
                expect(Kind.COLON, "':'");
                TypeRef payload = parseTypeRef(false);
                expectLineEnd();
                variants.add(new UnionVariantDecl(discTok.text(), payload, discTok.span().through(payload.span())));
                end = payload.span();
            }
        }
        expect(Kind.DEDENT, "end of union '" + nameTok.text() + "'");
        if (variants.isEmpty()) {
            throw new TplDiagnosticException(kw.span(), "Union '" + nameTok.text() + "' must declare at least one variant");
        }
        return new UnionDecl(nameTok.text(), variants, javaClass, mappings, kw.span().through(end));
    }

    private List<MappingDecl> parseIndentedMappings() {
        List<MappingDecl> mappings = new ArrayList<>();
        if (at(Kind.INDENT)) {
            advance();
            while (!at(Kind.DEDENT) && !at(Kind.EOF)) {
                skipNewlines();
                if (at(Kind.DEDENT) || at(Kind.EOF)) {
                    break;
                }
                mappings.add(parseMappingLine());
            }
            expect(Kind.DEDENT, "end of mapping block");
        }
        return mappings;
    }

    private MappingDecl parseMappingLine() {
        TplToken kw = expectWord("mapping");
        String surface = parseDottedKebabIdent();
        SourceSpan end = previous().span();
        Optional<String> targetClass = Optional.empty();
        if (current().isWord("to")) {
            advance();
            if (current().isWord("java") && peekAt(1).kind() == Kind.IDENT) {
                advance();
            }
            targetClass = Optional.of(parseDottedIdent());
            end = previous().span();
        }
        Optional<String> mapper = Optional.empty();
        if (current().isWord("via")) {
            advance();
            if (current().isWord("java") && peekAt(1).kind() == Kind.IDENT) {
                advance();
            }
            mapper = Optional.of(parseDottedIdent());
            end = previous().span();
        }
        Map<String, ValueExpr> options = new LinkedHashMap<>();
        if (at(Kind.LPAREN)) {
            MapVal parsed = parseParamMap();
            options.putAll(parsed.entries());
            end = parsed.span();
        }
        if (targetClass.isEmpty() && mapper.isEmpty() && options.isEmpty()) {
            throw error(current(),
                "Expected 'to <TargetClass>', 'via <Mapper>', or '(options...)' after 'mapping " + surface + "'");
        }
        expectLineEnd();
        return new MappingDecl(surface, targetClass, mapper, options, kw.span().through(end));
    }

    private Optional<String> resolveOptionalJavaClass(Optional<String> javaPackage, String typeName) {
        if (current().isWord("from")) {
            advance();
            String explicit = parseDottedIdent();
            if (javaPackage.isPresent() && !explicit.contains(".")) {
                return Optional.of(javaPackage.orElseThrow() + "." + explicit);
            }
            if (javaPackage.isPresent() && Character.isUpperCase(explicit.charAt(0))) {
                return Optional.of(javaPackage.orElseThrow() + "." + explicit);
            }
            return Optional.of(explicit);
        }
        return javaPackage.map(pkg -> pkg + "." + typeName);
    }

    private TypeRef parseTypeRef(boolean allowStreaming) {
        return parseTypeRef(allowStreaming, false);
    }

    private TypeRef parseTypeRef(boolean allowStreaming, boolean insideList) {
        TplToken start = current();
        if (at(Kind.LT)) {
            advance();
            String protoType = parseDottedIdent();
            TplToken close = expect(Kind.GT, "'>'");
            boolean nullable = false;
            boolean streaming = false;
            SourceSpan end = close.span();
            if (at(Kind.QUESTION)) {
                if (insideList) {
                    throw error(current(), "Nullable list element types (list<T?>) are not supported");
                }
                advance();
                nullable = true;
                end = previous().span();
            }
            if (at(Kind.STAR)) {
                if (!allowStreaming) {
                    throw error(current(),
                        "'*' stream marker is for pipeline stages and headers; use 'list<Type>' for repeated fields");
                }
                advance();
                streaming = true;
                end = previous().span();
            }
            return new TypeRef(protoType, true, false, Optional.empty(), Optional.empty(), nullable, streaming, start.span().through(end));
        }

        TplToken nameTok = expect(Kind.IDENT, "type name");
        if (nameTok.isWord("list") && at(Kind.LT)) {
            if (insideList) {
                throw error(nameTok, "Nested repeated list<list<...>> types are not supported");
            }
            if (allowStreaming) {
                throw error(nameTok, "'list<T>' is a repeated record field type; use 'T*' for streaming pipeline stages");
            }
            advance();
            TypeRef elem = parseTypeRef(false, true);
            TplToken close = expect(Kind.GT, "'>'");
            SourceSpan end = close.span();
            Optional<Integer> min = Optional.empty();
            Optional<Integer> max = Optional.empty();
            if (at(Kind.LBRACKET)) {
                advance();
                if (!at(Kind.DOTDOT)) {
                    TplToken minTok = expect(Kind.INT, "minimum list size");
                    min = Optional.of(parseNonNegativeInt(minTok, "minItems"));
                }
                expect(Kind.DOTDOT, "'..'");
                if (!at(Kind.RBRACKET)) {
                    TplToken maxTok = expect(Kind.INT, "maximum list size");
                    max = Optional.of(parseNonNegativeInt(maxTok, "maxItems"));
                }
                TplToken closeB = expect(Kind.RBRACKET, "']'");
                end = closeB.span();
            }
            return new TypeRef(elem.name(), elem.protocolContribution(), true, min, max, elem.nullable(), false, start.span().through(end));
        }

        String name = nameTok.text();
        SourceSpan end = nameTok.span();
        boolean nullable = false;
        boolean streaming = false;
        if (at(Kind.QUESTION)) {
            if (insideList) {
                throw error(current(), "Nullable list element types (list<T?>) are not supported");
            }
            advance();
            nullable = true;
            end = previous().span();
        }
        if (at(Kind.STAR)) {
            if (!allowStreaming) {
                throw error(current(),
                    "'*' stream marker is for pipeline stages and headers; use 'list<Type>' for repeated record fields");
            }
            advance();
            streaming = true;
            end = previous().span();
        }
        return new TypeRef(name, false, false, Optional.empty(), Optional.empty(), nullable, streaming, start.span().through(end));
    }

    private PipelineDecl parsePipelineDecl() {
        TplToken kw = expectWord("pipeline");
        expectWord("of");
        TypeRef outputType = parseTypeRef(true);
        expect(Kind.COLON, "':'");
        String name = parseKebabIdent();
        List<PluginRef> ingressPlugins = parseInlinePlugins();
        expectLineEnd();

        expect(Kind.INDENT, "indented pipeline body under 'pipeline of " + outputType.name() + ": " + name + "'");

        Optional<PipelineBoundary> inputBoundary = Optional.empty();
        Optional<PipelineBoundary> outputBoundary = Optional.empty();
        List<Stage> stages = new ArrayList<>();
        SourceSpan flowStart = current().span();
        SourceSpan flowEnd = flowStart;

        while (!at(Kind.DEDENT) && !at(Kind.EOF)) {
            skipNewlines();
            if (at(Kind.DEDENT) || at(Kind.EOF)) {
                break;
            }
            if (current().isWord("from") && stages.isEmpty() && inputBoundary.isEmpty()) {
                inputBoundary = Optional.of(parseInputBoundaryLine());
                continue;
            }
            if (current().isWord("to")) {
                if (outputBoundary.isPresent()) {
                    throw error(current(), "Duplicate 'to' output boundary in pipeline '" + name + "'");
                }
                outputBoundary = Optional.of(parseOutputBoundaryLine());
                skipNewlines();
                if (!at(Kind.DEDENT) && !at(Kind.EOF)) {
                    throw error(current(), "'to' output boundary must be the final declaration in pipeline '" + name + "'");
                }
                break;
            }
            Stage stage = parseStage();
            if (stages.isEmpty()) {
                flowStart = stage.span();
            }
            stages.add(stage);
            flowEnd = stage.span();
        }
        expect(Kind.DEDENT, "end of pipeline '" + name + "'");

        if (stages.isEmpty()) {
            throw new TplDiagnosticException(kw.span(), "Pipeline '" + name + "' must declare at least one stage");
        }
        SourceSpan end = outputBoundary.map(PipelineBoundary::span).orElse(flowEnd);
        return new PipelineDecl(
            name,
            outputType,
            ingressPlugins,
            inputBoundary,
            outputBoundary,
            new FlowChain(stages, flowStart.through(flowEnd)),
            kw.span().through(end));
    }

    private PipelineBoundary parseInputBoundaryLine() {
        TplToken kw = expectWord("from");
        if (isStandaloneWord("checkpoint")) {
            throw error(current(), "'checkpoint' is an output boundary; use 'from subscription ...' for input");
        }
        if (isStandaloneWord("subscription")) {
            advance();
            String pub = at(Kind.STRING) ? advance().text() : parseKebabIdent();
            Optional<String> mapper = Optional.empty();
            Optional<String> javaType = Optional.empty();
            Map<String, ValueExpr> options = new LinkedHashMap<>();
            SourceSpan end = previous().span();
            while (!at(Kind.NEWLINE) && !at(Kind.DEDENT) && !at(Kind.EOF)) {
                if (current().isWord("via")) {
                    advance();
                    mapper = Optional.of(parseDottedIdent());
                    end = previous().span();
                } else if (current().isWord("as")) {
                    advance();
                    javaType = Optional.of(parseDottedIdent());
                    end = previous().span();
                } else if (at(Kind.LPAREN)) {
                    MapVal params = parseParamMap();
                    mergeBoundaryParams(options, params, "'from subscription' boundary");
                    end = params.span();
                } else {
                    throw error(current(), "Unexpected token '" + current().text() + "' in 'from subscription' boundary");
                }
            }
            expectLineEnd();
            return new PipelineBoundary("subscription", pub, mapper, javaType, options, kw.span().through(end));
        }
        String target = parseKebabIdent();
        Optional<String> mapper = Optional.empty();
        Optional<String> javaType = Optional.empty();
        Map<String, ValueExpr> options = new LinkedHashMap<>();
        SourceSpan end = previous().span();
        while (!at(Kind.NEWLINE) && !at(Kind.DEDENT) && !at(Kind.EOF)) {
            if (current().isWord("via")) {
                advance();
                mapper = Optional.of(parseDottedIdent());
                end = previous().span();
            } else if (current().isWord("as")) {
                advance();
                javaType = Optional.of(parseDottedIdent());
                end = previous().span();
            } else if (at(Kind.LPAREN)) {
                MapVal params = parseParamMap();
                mergeBoundaryParams(options, params, "'from' boundary");
                end = params.span();
            } else {
                throw error(current(), "Unexpected token '" + current().text() + "' in 'from' boundary");
            }
        }
        expectLineEnd();
        return new PipelineBoundary("object", target, mapper, javaType, options, kw.span().through(end));
    }

    private PipelineBoundary parseOutputBoundaryLine() {
        TplToken kw = expectWord("to");
        if (isStandaloneWord("subscription")) {
            throw error(current(), "'subscription' is an input boundary; use 'to checkpoint ...' for output");
        }
        if (isStandaloneWord("checkpoint")) {
            advance();
            String pub = at(Kind.STRING) ? advance().text() : parseKebabIdent();
            Optional<String> mapper = Optional.empty();
            Optional<String> javaType = Optional.empty();
            Map<String, ValueExpr> options = new LinkedHashMap<>();
            SourceSpan end = previous().span();
            while (!at(Kind.NEWLINE) && !at(Kind.DEDENT) && !at(Kind.EOF)) {
                if (current().isWord("via")) {
                    advance();
                    mapper = Optional.of(parseDottedIdent());
                    end = previous().span();
                } else if (current().isWord("as")) {
                    advance();
                    javaType = Optional.of(parseDottedIdent());
                    end = previous().span();
                } else if (at(Kind.LPAREN)) {
                    MapVal params = parseParamMap();
                    mergeBoundaryParams(options, params, "'to checkpoint' boundary");
                    end = params.span();
                } else {
                    throw error(current(), "Unexpected token '" + current().text() + "' in 'to checkpoint' boundary");
                }
            }
            expectLineEnd();
            return new PipelineBoundary("checkpoint", pub, mapper, javaType, options, kw.span().through(end));
        }
        String target = parseKebabIdent();
        Optional<String> mapper = Optional.empty();
        Optional<String> javaType = Optional.empty();
        Map<String, ValueExpr> options = new LinkedHashMap<>();
        SourceSpan end = previous().span();
        while (!at(Kind.NEWLINE) && !at(Kind.DEDENT) && !at(Kind.EOF)) {
            if (current().isWord("via")) {
                advance();
                mapper = Optional.of(parseDottedIdent());
                end = previous().span();
            } else if (current().isWord("as")) {
                advance();
                javaType = Optional.of(parseDottedIdent());
                end = previous().span();
            } else if (at(Kind.LPAREN)) {
                MapVal params = parseParamMap();
                mergeBoundaryParams(options, params, "'to' boundary");
                end = params.span();
            } else {
                throw error(current(), "Unexpected token '" + current().text() + "' in 'to' boundary");
            }
        }
        expectLineEnd();
        return new PipelineBoundary("object", target, mapper, javaType, options, kw.span().through(end));
    }

    private boolean isStandaloneWord(String word) {
        if (!current().isWord(word)) {
            return false;
        }
        TplToken next = peekAt(1);
        return !(next.kind() == Kind.MINUS && next.immediatelyFollows(current()));
    }

    private static void mergeBoundaryParams(Map<String, ValueExpr> options, MapVal params, String label) {
        for (var e : params.entries().entrySet()) {
            if (options.putIfAbsent(e.getKey(), e.getValue()) != null) {
                throw new TplDiagnosticException(e.getValue().span(),
                    "Duplicate option '" + e.getKey() + "' in " + label);
            }
        }
    }

    private Stage parseStage() {
        TplToken head = current();
        if (head.isWord("match")) {
            return parseMatchStage();
        }
        return parseStepStage();
    }

    private StepStage parseStepStage() {
        TplToken verbTok = expect(Kind.IDENT, "step verb");
        if (verbTok.isWord("from")) {
            throw error(verbTok, "'from' input boundary must appear at the start of a pipeline");
        }
        if (verbTok.isWord("to")) {
            throw error(verbTok, "'to' output boundary must appear at the end of a pipeline");
        }
        if (verbTok.isWord("before") || verbTok.isWord("after")) {
            throw error(verbTok,
                "'before'/'after' modifiers are not supported in .tpl; use 'and <plugin>' on the step "
                    + "(or 'pipeline of <Type>: <name> and <plugin>' for ingress)");
        }
        StepKind kind;
        if (verbTok.isWord("query")) {
            kind = StepKind.QUERY;
        } else if (verbTok.isWord("command")) {
            kind = StepKind.COMMAND;
        } else if (verbTok.isWord("pipeline")) {
            kind = StepKind.PIPELINE;
        } else if (verbTok.isWord("dynamic")) {
            kind = StepKind.DYNAMIC;
        } else {
            kind = StepKind.STEP;
        }

        TypeRef inputType = parseTypeRef(true);
        SourceSpan end = inputType.span();

        Optional<String> usingTarget = Optional.empty();
        Optional<String> connectorName = Optional.empty();
        Optional<String> operationName = Optional.empty();
        Optional<Integer> operationVersion = Optional.empty();
        Optional<String> viaMapper = Optional.empty();
        List<PluginRef> plugins = new ArrayList<>();
        Map<String, ValueExpr> params = new LinkedHashMap<>();
        List<StepModifier> modifiers = new ArrayList<>();
        Optional<String> explicitName = Optional.empty();
        boolean terminal = false;

        // Parse inline clauses on the step line in clean, flexible order
        while (!at(Kind.NEWLINE) && !at(Kind.DEDENT) && !at(Kind.EOF)) {
            TplToken tok = current();
            if (tok.isWord("using")) {
                if (usingTarget.isPresent() || connectorName.isPresent() || operationName.isPresent()) {
                    throw error(tok, "Duplicate 'using' clause on step '" + verbTok.text() + "'");
                }
                advance();
                if (kind == StepKind.QUERY || kind == StepKind.COMMAND) {
                    ParsedOperationTarget op = parseOperationTarget(kind == StepKind.COMMAND);
                    connectorName = op.connectorName();
                    operationName = op.operationName();
                    operationVersion = op.version();
                    end = op.span();
                } else if (kind == StepKind.DYNAMIC && at(Kind.STRING)) {
                    TplToken str = advance();
                    usingTarget = Optional.of(str.text());
                    end = str.span();
                } else {
                    boolean explicitJavaTarget = false;
                    if (kind == StepKind.STEP && current().isWord("java") && peekAt(1).kind() == Kind.IDENT) {
                        advance();
                        explicitJavaTarget = true;
                    }
                    String target = explicitJavaTarget ? parseDottedIdent() : parseDottedKebabIdent();
                    if (explicitJavaTarget && !target.contains(".") && !Character.isUpperCase(target.charAt(0))) {
                        throw error(previous(),
                            "Expected a qualified or UpperCamelCase Java class name after 'using java', got '" + target + "'");
                    }
                    usingTarget = Optional.of(target);
                    end = previous().span();
                }
            } else if (tok.isWord("via")) {
                if (viaMapper.isPresent()) {
                    throw error(tok, "Duplicate 'via' mapper clause on step '" + verbTok.text() + "'");
                }
                advance();
                if (current().isWord("java") && peekAt(1).kind() == Kind.IDENT) {
                    advance();
                }
                viaMapper = Optional.of(parseDottedIdent());
                end = previous().span();
            } else if (tok.isWord("and")) {
                plugins.addAll(parseInlinePlugins());
                end = previous().span();
            } else if (at(Kind.LPAREN)) {
                MapVal parsedParams = parseParamMap();
                for (var e : parsedParams.entries().entrySet()) {
                    if (params.putIfAbsent(e.getKey(), e.getValue()) != null) {
                        throw new TplDiagnosticException(e.getValue().span(),
                            "Duplicate parameter '" + e.getKey() + "' on step '" + verbTok.text() + "'");
                    }
                }
                end = parsedParams.span();
            } else if (tok.isWord("as")) {
                if (explicitName.isPresent()) {
                    throw error(tok, "Duplicate 'as' display name on step '" + verbTok.text() + "'");
                }
                advance();
                TplToken nameStr = expect(Kind.STRING, "step display name string");
                explicitName = Optional.of(nameStr.text());
                end = nameStr.span();
            } else if (tok.isWord("terminal")) {
                advance();
                terminal = true;
                end = tok.span();
            } else if (tok.isWord("before") || tok.isWord("after")) {
                throw error(tok,
                    "'before'/'after' modifiers are not supported in .tpl; use 'and <plugin>' on the step "
                        + "(or 'pipeline of <Type>: <name> and <plugin>' for ingress)");
            } else {
                throw error(tok, "Unexpected token '" + tok.text() + "' on step '" + verbTok.text()
                    + "' (expected using, via, and, (...), as \"...\", or terminal)");
            }
        }
        expectLineEnd();

        // Parse optional indented modifier block under this step (await, via, and, as, terminal)
        if (at(Kind.INDENT)) {
            advance();
            while (!at(Kind.DEDENT) && !at(Kind.EOF)) {
                skipNewlines();
                if (at(Kind.DEDENT) || at(Kind.EOF)) {
                    break;
                }
                TplToken modTok = current();
                if (modTok.isWord("await")) {
                    if (modifiers.stream().anyMatch(m -> m instanceof AwaitModifier)) {
                        throw error(modTok, "Duplicate 'await' modifier on step '" + verbTok.text() + "'");
                    }
                    AwaitModifier aw = parseAwaitModifier();
                    modifiers.add(aw);
                    end = aw.span();
                } else if (modTok.isWord("and")) {
                    plugins.addAll(parseInlinePlugins());
                    end = previous().span();
                    expectLineEnd();
                } else if (modTok.isWord("via")) {
                    if (viaMapper.isPresent()) {
                        throw error(modTok, "Duplicate 'via' mapper clause on step '" + verbTok.text() + "'");
                    }
                    advance();
                    if (current().isWord("java") && peekAt(1).kind() == Kind.IDENT) {
                        advance();
                    }
                    viaMapper = Optional.of(parseDottedIdent());
                    end = previous().span();
                    expectLineEnd();
                } else if (modTok.isWord("as")) {
                    if (explicitName.isPresent()) {
                        throw error(modTok, "Duplicate 'as' display name on step '" + verbTok.text() + "'");
                    }
                    advance();
                    TplToken nameStr = expect(Kind.STRING, "step display name string");
                    explicitName = Optional.of(nameStr.text());
                    end = nameStr.span();
                    expectLineEnd();
                } else if (modTok.isWord("terminal")) {
                    advance();
                    terminal = true;
                    end = modTok.span();
                    expectLineEnd();
                } else if (modTok.isWord("before") || modTok.isWord("after")) {
                    throw error(modTok,
                        "'before'/'after' modifiers are not supported in .tpl; use 'and <plugin>' on the step "
                            + "(or 'pipeline of <Type>: <name> and <plugin>' for ingress)");
                } else {
                    throw error(modTok, "Unexpected indented modifier '" + modTok.text()
                        + "' under step '" + verbTok.text() + "' (expected await, and, via, as, or terminal)");
                }
            }
            expect(Kind.DEDENT, "end of step modifiers");
        }

        return new StepStage(
            kind,
            verbTok.text(),
            Optional.of(inputType),
            usingTarget,
            connectorName,
            operationName,
            operationVersion,
            viaMapper,
            plugins,
            params,
            modifiers,
            explicitName,
            terminal,
            verbTok.span().through(end));
    }

    private record ParsedOperationTarget(
        Optional<String> connectorName,
        Optional<String> operationName,
        Optional<Integer> version,
        SourceSpan span
    ) {
    }

    private ParsedOperationTarget parseOperationTarget(boolean allowBareCommand) {
        SourceSpan start = current().span();
        String ref = parseDottedKebabIdent();
        SourceSpan end = previous().span();
        if (at(Kind.SLASH)) {
            advance();
            String op = parseDottedKebabIdent();
            end = previous().span();
            Optional<Integer> version = Optional.empty();
            if (at(Kind.AT)) {
                advance();
                TplToken verTok = expect(Kind.INT, "operation version integer");
                version = Optional.of(parsePositiveInt(verTok, "operation version"));
                end = verTok.span();
            }
            return new ParsedOperationTarget(Optional.of(ref), Optional.of(op), version, start.through(end));
        }
        Optional<Integer> version = Optional.empty();
        if (at(Kind.AT)) {
            advance();
            TplToken verTok = expect(Kind.INT, "operation version integer");
            version = Optional.of(parsePositiveInt(verTok, "operation version"));
            end = verTok.span();
        }
        if (version.isEmpty() && at(Kind.LPAREN)) {
            // Allow `using <capability> (operation = <op>, version = 1)` without splitting dotted capability names
            int firstDot = ref.indexOf('.');
            if (firstDot <= 0) {
                return new ParsedOperationTarget(Optional.of(ref), Optional.empty(), Optional.empty(), start.through(end));
            }
            // Wait to see if params specify `operation`/`op` at lowering time: preserve raw ref when ambiguous
            return new ParsedOperationTarget(Optional.of(ref), Optional.empty(), Optional.empty(), start.through(end));
        }
        int firstDot = ref.indexOf('.');
        if (firstDot > 0 && firstDot < ref.length() - 1) {
            String connector = ref.substring(0, firstDot);
            String operation = ref.substring(firstDot + 1);
            return new ParsedOperationTarget(Optional.of(connector), Optional.of(operation), version, start.through(end));
        }
        if (allowBareCommand && version.isEmpty()) {
            return new ParsedOperationTarget(Optional.empty(), Optional.of(ref), Optional.empty(), start.through(end));
        }
        throw new TplDiagnosticException(start.through(end),
            "Expected '<connector>.<operation>[@version]' or '<capability>/<operation>[@version]' after 'using', got '" + ref + "'");
    }

    private AwaitModifier parseAwaitModifier() {
        TplToken kw = expectWord("await");
        Optional<TypeRef> immediateType = Optional.empty();
        SourceSpan end = kw.span();
        if (!at(Kind.LPAREN) && !at(Kind.NEWLINE) && !at(Kind.DEDENT) && !at(Kind.EOF)) {
            TypeRef imm = parseTypeRef(false);
            immediateType = Optional.of(imm);
            end = imm.span();
        }
        Map<String, ValueExpr> params = new LinkedHashMap<>();
        if (at(Kind.LPAREN)) {
            MapVal parsed = parseParamMap();
            params.putAll(parsed.entries());
            end = parsed.span();
        }
        expectLineEnd();
        return new AwaitModifier(immediateType, params, kw.span().through(end));
    }

    private List<PluginRef> parseInlinePlugins() {
        List<PluginRef> plugins = new ArrayList<>();
        while (current().isWord("and")) {
            TplToken andTok = advance();
            String pluginName = parseKebabIdent();
            plugins.add(new PluginRef(pluginName, andTok.span().through(previous().span())));
        }
        return plugins;
    }

    private MatchStage parseMatchStage() {
        TplToken kw = expectWord("match");
        if (matchDepth >= MAX_MATCH_DEPTH) {
            throw new TplDiagnosticException(kw.span(),
                "Nested match exceeds maximum supported depth (" + MAX_MATCH_DEPTH + ")");
        }
        matchDepth++;
        try {
            TypeRef matchType = parseTypeRef(true);
            Optional<TypeRef> targetUnion = Optional.empty();
            if (current().isWord("to")) {
                advance();
                targetUnion = Optional.of(parseTypeRef(true));
            }
            expectLineEnd();
            expect(Kind.INDENT, "indented match arms under 'match " + matchType.name() + "'");
            List<MatchArm> arms = new ArrayList<>();
            SourceSpan end = matchType.span();
            while (!at(Kind.DEDENT) && !at(Kind.EOF)) {
                skipNewlines();
                if (at(Kind.DEDENT) || at(Kind.EOF)) {
                    break;
                }
                MatchArm arm = parseMatchArm();
                arms.add(arm);
                end = arm.span();
            }
            expect(Kind.DEDENT, "end of match block");
            if (arms.isEmpty()) {
                throw new TplDiagnosticException(kw.span(), "match block must declare at least one arm");
            }
            return new MatchStage(matchType, targetUnion, arms, kw.span().through(end));
        } finally {
            matchDepth--;
        }
    }

    private MatchArm parseMatchArm() {
        TplToken variant = expect(Kind.IDENT, "union variant name");
        Optional<TypeRef> explicitArmOut = Optional.empty();
        if (current().isWord("of")) {
            advance();
            explicitArmOut = Optional.of(parseTypeRef(true));
        }
        expect(Kind.COLON, "':'");

        ArmBody body;
        if (at(Kind.NEWLINE)) {
            advance();
            expect(Kind.INDENT, "indented body for match arm '" + variant.text() + "'");
            body = parseIndentedArmBody(variant.text(), explicitArmOut);
            expect(Kind.DEDENT, "end of match arm '" + variant.text() + "'");
        } else {
            body = parseInlineArmBody(variant.text(), explicitArmOut);
        }
        return new MatchArm(variant.text(), explicitArmOut, body, variant.span().through(body.span()));
    }

    private ArmBody parseInlineArmBody(String variantName, Optional<TypeRef> explicitArmOut) {
        TplToken tok = current();
        if (tok.isWord("bypass")) {
            if (explicitArmOut.isPresent()) {
                throw error(tok, "Match arm '" + variantName + "' cannot combine 'of <Type>' with 'bypass'");
            }
            advance();
            expectLineEnd();
            return new BypassArm(tok.span());
        }
        if (tok.isWord("terminal")) {
            advance();
            expectLineEnd();
            if (at(Kind.INDENT)) {
                advance();
                List<Stage> stages = new ArrayList<>();
                SourceSpan start = current().span();
                SourceSpan end = start;
                while (!at(Kind.DEDENT) && !at(Kind.EOF)) {
                    skipNewlines();
                    if (at(Kind.DEDENT) || at(Kind.EOF)) {
                        break;
                    }
                    Stage s = parseStage();
                    stages.add(s);
                    end = s.span();
                }
                expect(Kind.DEDENT, "end of terminal match arm '" + variantName + "'");
                if (stages.isEmpty()) {
                    throw error(tok, "Terminal match arm '" + variantName + "' must not have an empty indented block");
                }
                FlowChain flow = new FlowChain(stages, start.through(end));
                return new TerminalArm(Optional.of(flow), tok.span().through(end));
            }
            if (explicitArmOut.isPresent()) {
                throw error(tok, "Match arm '" + variantName + "' cannot combine 'of <Type>' with bare 'terminal'");
            }
            return new TerminalArm(Optional.empty(), tok.span());
        }
        Stage single = parseStage();
        FlowChain flow = new FlowChain(List.of(single), single.span());
        if (isExplicitlyTerminalFlow(flow)) {
            return new TerminalArm(Optional.of(flow), flow.span());
        }
        return new FlowArm(flow, flow.span());
    }

    private ArmBody parseIndentedArmBody(String variantName, Optional<TypeRef> explicitArmOut) {
        skipNewlines();
        if (current().isWord("bypass") && (peekAt(1).kind() == Kind.NEWLINE || peekAt(1).kind() == Kind.DEDENT)) {
            if (explicitArmOut.isPresent()) {
                throw error(current(), "Match arm '" + variantName + "' cannot combine 'of <Type>' with 'bypass'");
            }
            TplToken tok = advance();
            expectLineEnd();
            skipNewlines();
            if (!at(Kind.DEDENT) && !at(Kind.EOF)) {
                throw error(current(), "Unexpected stage after 'bypass' in match arm '" + variantName + "'");
            }
            return new BypassArm(tok.span());
        }
        if (current().isWord("terminal") && (peekAt(1).kind() == Kind.NEWLINE || peekAt(1).kind() == Kind.DEDENT)) {
            if (explicitArmOut.isPresent()) {
                throw error(current(), "Match arm '" + variantName + "' cannot combine 'of <Type>' with bare 'terminal'");
            }
            TplToken tok = advance();
            expectLineEnd();
            skipNewlines();
            if (!at(Kind.DEDENT) && !at(Kind.EOF)) {
                throw error(current(), "Unexpected stage after 'terminal' in match arm '" + variantName + "'");
            }
            return new TerminalArm(Optional.empty(), tok.span());
        }

        List<Stage> stages = new ArrayList<>();
        SourceSpan start = current().span();
        SourceSpan end = start;
        while (!at(Kind.DEDENT) && !at(Kind.EOF)) {
            skipNewlines();
            if (at(Kind.DEDENT) || at(Kind.EOF)) {
                break;
            }
            Stage s = parseStage();
            stages.add(s);
            end = s.span();
        }
        if (stages.isEmpty()) {
            throw new TplDiagnosticException(start, "Match arm '" + variantName + "' must not be empty");
        }
        FlowChain flow = new FlowChain(stages, start.through(end));
        if (isExplicitlyTerminalFlow(flow)) {
            return new TerminalArm(Optional.of(flow), flow.span());
        }
        return new FlowArm(flow, flow.span());
    }

    private static boolean isExplicitlyTerminalFlow(FlowChain flow) {
        if (flow.stages().isEmpty()) {
            return false;
        }
        Stage last = flow.stages().get(flow.stages().size() - 1);
        return last instanceof StepStage s && s.terminal();
    }

    private MapVal parseParamMap() {
        enterValueDepth();
        try {
            TplToken open = expect(Kind.LPAREN, "'('");
            Map<String, ValueExpr> entries = new LinkedHashMap<>();
            while (!at(Kind.RPAREN) && !at(Kind.EOF)) {
                TplToken keyTok = at(Kind.STRING) ? advance() : expect(Kind.IDENT, "parameter name");
                String key = keyTok.text();
                expect(Kind.EQUALS, "'='");
                ValueExpr value = parseValueExpr();
                if (entries.putIfAbsent(key, value) != null) {
                    throw new TplDiagnosticException(keyTok.span(), "Duplicate parameter '" + key + "'");
                }
                if (at(Kind.COMMA)) {
                    advance();
                } else {
                    break;
                }
            }
            TplToken close = expect(Kind.RPAREN, "')'");
            return new MapVal(entries, open.span().through(close.span()));
        } finally {
            valueDepth--;
        }
    }

    private ValueExpr parseValueExpr() {
        enterValueDepth();
        try {
            ValueExpr left = parsePrimaryValue();
            if (left instanceof IdentVal id && current().isWord("via")) {
                advance();
                String projector = parseDottedIdent();
                return new CompletionVal(id.value(), projector, left.span().through(previous().span()));
            }
            return left;
        } finally {
            valueDepth--;
        }
    }

    private ValueExpr parsePrimaryValue() {
        TplToken tok = current();
        return switch (tok.kind()) {
            case STRING -> {
                advance();
                yield new StringVal(tok.text(), tok.span());
            }
            case DURATION -> {
                advance();
                yield new DurationVal(tok.text(), tok.span());
            }
            case INT -> {
                advance();
                yield new IntVal(parseLong(tok, false), tok.span());
            }
            case DECIMAL -> {
                advance();
                yield new DecimalVal(tok.text(), tok.span());
            }
            case MINUS -> {
                advance();
                TplToken num = current();
                if (num.kind() == Kind.INT) {
                    advance();
                    yield new IntVal(parseLong(num, true), tok.span().through(num.span()));
                }
                if (num.kind() == Kind.DECIMAL) {
                    advance();
                    yield new DecimalVal("-" + num.text(), tok.span().through(num.span()));
                }
                throw error(num, "Expected number after '-'");
            }
            case LBRACKET -> parseListVal();
            case LPAREN -> parseParamMap();
            case IDENT -> parseIdentOrCallValue();
            default -> throw error(tok, "Unexpected value token '" + tok.text() + "'");
        };
    }

    private ListVal parseListVal() {
        TplToken open = expect(Kind.LBRACKET, "'['");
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
    }

    private ValueExpr parseIdentOrCallValue() {
        TplToken first = current();
        if (first.isWord("true") || first.isWord("false")) {
            advance();
            return new BoolVal(first.isWord("true"), first.span());
        }
        if (first.isWord("include") && peekAt(1).kind() == Kind.LPAREN) {
            advance();
            expect(Kind.LPAREN, "'('");
            TplToken pathTok = expect(Kind.STRING, "relative asset path string inside include(...)");
            TplToken close = expect(Kind.RPAREN, "')'");
            return new IncludeVal(pathTok.text(), first.span().through(close.span()));
        }
        String ident = parseDottedKebabIdent();
        SourceSpan end = previous().span();
        if (at(Kind.LPAREN)) {
            advance();
            List<ValueExpr> positional = new ArrayList<>();
            Map<String, ValueExpr> named = new LinkedHashMap<>();
            while (!at(Kind.RPAREN) && !at(Kind.EOF)) {
                if ((at(Kind.IDENT) || at(Kind.STRING)) && peekAt(1).kind() == Kind.EQUALS) {
                    TplToken keyTok = advance();
                    advance(); // '='
                    ValueExpr val = parseValueExpr();
                    if (named.putIfAbsent(keyTok.text(), val) != null) {
                        throw new TplDiagnosticException(keyTok.span(), "Duplicate parameter '" + keyTok.text() + "'");
                    }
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
            return new CallVal(ident, positional, named, first.span().through(close.span()));
        }
        return new IdentVal(ident, first.span().through(end));
    }

    private String parseDottedIdent() {
        StringBuilder sb = new StringBuilder();
        sb.append(expect(Kind.IDENT, "identifier").text());
        while (at(Kind.DOT) && peekAt(1).kind() == Kind.IDENT) {
            advance();
            sb.append('.').append(advance().text());
        }
        return sb.toString();
    }

    private String parseKebabIdent() {
        StringBuilder sb = new StringBuilder();
        sb.append(expect(Kind.IDENT, "identifier").text());
        while (at(Kind.MINUS) && current().immediatelyFollows(previous())
            && (peekAt(1).kind() == Kind.IDENT || peekAt(1).kind() == Kind.INT)
            && peekAt(1).immediatelyFollows(current())) {
            advance();
            sb.append('-').append(advance().text());
        }
        return sb.toString();
    }

    private String parseDottedKebabIdent() {
        StringBuilder sb = new StringBuilder();
        sb.append(parseKebabIdent());
        while (at(Kind.DOT) && peekAt(1).kind() == Kind.IDENT) {
            advance();
            sb.append('.').append(parseKebabIdent());
        }
        return sb.toString();
    }

    private int parsePositiveInt(TplToken tok, String label) {
        try {
            int value = Integer.parseInt(tok.text());
            if (value < 1) {
                throw error(tok, label + " must be >= 1");
            }
            return value;
        } catch (NumberFormatException e) {
            throw error(tok, label + " out of 32-bit integer range: " + tok.text());
        }
    }

    private int parseNonNegativeInt(TplToken tok, String label) {
        try {
            int value = Integer.parseInt(tok.text());
            if (value < 0) {
                throw error(tok, label + " must be >= 0");
            }
            return value;
        } catch (NumberFormatException e) {
            throw error(tok, label + " out of 32-bit integer range: " + tok.text());
        }
    }

    private long parseLong(TplToken tok, boolean negate) {
        String raw = negate ? "-" + tok.text() : tok.text();
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            throw error(tok, "Integer literal out of 64-bit signed range: " + raw);
        }
    }

    private void enterValueDepth() {
        if (valueDepth >= MAX_VALUE_DEPTH) {
            throw error(current(), "Nested value expression exceeds maximum depth (" + MAX_VALUE_DEPTH + ")");
        }
        valueDepth++;
    }

    private void skipNewlines() {
        while (at(Kind.NEWLINE)) {
            advance();
        }
    }

    private void expectLineEnd() {
        if (at(Kind.NEWLINE)) {
            advance();
            return;
        }
        if (at(Kind.DEDENT) || at(Kind.EOF)) {
            return;
        }
        throw error(current(), "Expected end of line, found '" + current().text() + "'");
    }

    private TplToken current() {
        return tokens.get(pos);
    }

    private TplToken previous() {
        return tokens.get(Math.max(0, pos - 1));
    }

    private TplToken peekAt(int offset) {
        int idx = pos + offset;
        return idx < tokens.size() ? tokens.get(idx) : tokens.get(tokens.size() - 1);
    }

    private boolean at(Kind kind) {
        return current().kind() == kind;
    }

    private TplToken advance() {
        TplToken tok = tokens.get(pos);
        if (pos < tokens.size() - 1) {
            pos++;
        }
        return tok;
    }

    private TplToken expect(Kind kind, String expected) {
        if (at(kind)) {
            return advance();
        }
        throw error(current(), "Expected " + expected + ", found '" + current().text() + "'");
    }

    private TplToken expectWord(String keyword) {
        if (current().isWord(keyword)) {
            return advance();
        }
        throw error(current(), "Expected '" + keyword + "', found '" + current().text() + "'");
    }

    private TplDiagnosticException error(TplToken tok, String message) {
        return new TplDiagnosticException(tok.span(), message);
    }

    private TplDiagnosticException error(SourceSpan span, String message) {
        return new TplDiagnosticException(span, message);
    }
}
