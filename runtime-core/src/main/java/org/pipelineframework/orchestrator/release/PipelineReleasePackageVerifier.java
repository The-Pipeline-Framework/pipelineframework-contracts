package org.pipelineframework.orchestrator.release;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.zip.ZipFile;

/** Verifies packaged compiler resources and selected Java entry bytes, without executing application code. */
public final class PipelineReleasePackageVerifier {
    private static final String PREFIX = "META-INF/pipeline/";
    private static final int MAX_PACKAGE_BYTES = 64 * 1024 * 1024;
    private static final int MAX_METADATA_BYTES = 8 * 1024 * 1024;
    private static final int MAX_ENTRIES = 100_000;

    /** Checks every physical entry against the full Compiled Truth and declared runtime capabilities. */
    public void verify(PipelineReleaseDescriptor release, Map<String,Path> artifacts, Path metadataDirectory) throws IOException {
        if (release.deployment() == null) return; // Schema 1 retains its existing validation contract.
        new PipelineReleaseDescriptorValidator().validateHosted(release);
        Map<String,byte[]> expected = new HashMap<>();
        long metadataSize = 0;
        try (var files = Files.walk(metadataDirectory)) {
            var iterator = files.iterator();
            while (iterator.hasNext()) {
                Path file = iterator.next();
                if (Files.isSymbolicLink(file)) throw new IllegalArgumentException("Compiled Truth contains a symbolic link");
                if (Files.isRegularFile(file)) {
                    try (var input = Files.newInputStream(file)) {
                        byte[] resource = readBounded(input, MAX_METADATA_BYTES);
                        metadataSize += resource.length;
                        if (metadataSize > MAX_METADATA_BYTES || expected.size() >= 4096)
                            throw new IllegalArgumentException("Compiled Truth exceeds supported resource bounds");
                        expected.put(PREFIX + metadataDirectory.relativize(file).toString().replace('\\', '/'), resource);
                    }
                }
            }
        }
        if (!expected.containsKey(PipelineContractDescriptor.RESOURCE_PATH)) throw new IllegalArgumentException("Compiled Truth Contract is missing");
        boolean polyglot = PipelineReleaseDeployment.isPolyglotProfile(release.deployment().profile());
        boolean polyglotPython313 = PipelineReleaseDeployment.isPolyglotPython313Profile(release.deployment().profile());
        if (polyglot) {
            boolean hasReadQueriesResource = expected.containsKey(PipelineReadQueriesDescriptor.RESOURCE_PATH);
            boolean hasReadQueryEntry = release.deployment().entries().stream().anyMatch(entry ->
                PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_READ_QUERY_HOST.equals(entry.trigger()));
            if (hasReadQueriesResource != hasReadQueryEntry) {
                throw new IllegalArgumentException(
                    "Polyglot read-queries.json presence (" + hasReadQueriesResource
                        + ") must match " + PipelineReleaseDeployment.TRIGGER_AWS_DURABLE_POLYGLOT_READ_QUERY_HOST
                        + " entry presence (" + hasReadQueryEntry + ")");
            }
            if (hasReadQueriesResource) {
                String rqText = new String(expected.get(PipelineReadQueriesDescriptor.RESOURCE_PATH),
                    java.nio.charset.StandardCharsets.UTF_8);
                validateReadQueriesJson(rqText);
            }
        }
        for (var entry : release.deployment().entries()) {
            var artifact = release.artifacts().stream().filter(a -> a.artifactId().equals(entry.artifactId())).findFirst().orElseThrow();
            var kind = PipelineReleaseArtifactKind.fromWireValue(artifact.kind());
            if (!kind.supportsJavaEntryAssociation())
                throw new IllegalArgumentException("No executing-package association verifier for " + artifact.kind());
            Path file = artifacts.get(entry.artifactId());
            if (file == null) throw new IllegalArgumentException("Missing executing artifact " + entry.artifactId());
            try (var zip = new ZipFile(file.toFile())) {
                validateNames(zip);
                Map<String,byte[]> packagedTruth = readPackage(zip, entry.packagePath(), Optional.empty());
                byte[] runtimeFacts = packagedTruth.remove(PipelineReleaseRuntimeCapabilities.RESOURCE_PATH);
                compare(expected, packagedTruth);
                var stores = release.deployment().bindings().stream()
                    .filter(binding -> entry.bindingIds().contains(binding.bindingId()))
                    .map(PipelineReleaseDeployment.Binding::capability)
                    .filter(PipelineReleaseRuntimeCapabilities::isStoreCapability).distinct().toList();
                if (!stores.isEmpty()) {
                    if (kind == PipelineReleaseArtifactKind.LAMBDA_ZIP && !entry.packagePath().equals(".")) {
                        runtimeFacts = lambdaRuntimeFacts(zip, runtimeFacts);
                    }
                    var capabilities = PipelineReleaseRuntimeCapabilities.parse(runtimeFacts);
                    stores.forEach(capabilities::requireRecoverable);
                }
                if (polyglotPython313) {
                    verifyPythonHandlerEntry(zip, entry.entryClass());
                    continue;
                }
                if (polyglot) {
                    verifyNodejsHandlerEntry(zip, entry.entryClass());
                    continue;
                }
                readPackage(zip, entry.entryPackagePath(), Optional.of(entry.entryClass()));
                if (kind == PipelineReleaseArtifactKind.LAMBDA_ZIP) {
                    rejectShadowedEntry(zip, entry.entryPackagePath(), entry.entryClass());
                }
            }
        }
    }

    /** Verifies that a Python Lambda handler {@code <module>.<symbol>} maps to a non-empty {@code .py} module defining that symbol. */
    private static void verifyPythonHandlerEntry(ZipFile zip, String handler) throws IOException {
        int sep = handler.lastIndexOf('.');
        if (sep <= 0 || sep == handler.length() - 1) {
            throw new IllegalArgumentException("Invalid Python Lambda handler: " + handler);
        }
        String modulePath = handler.substring(0, sep).replace('.', '/');
        String symbolName = handler.substring(sep + 1);
        // Python resolves a package directory (<module>/__init__.py) before a sibling module (<module>.py).
        for (String candidateName : new String[] {modulePath + "/__init__.py", modulePath + ".py"}) {
            var candidate = zip.getEntry(candidateName);
            if (candidate != null && !candidate.isDirectory()) {
                try (var input = zip.getInputStream(candidate)) {
                    byte[] bytes = readBounded(input, MAX_PACKAGE_BYTES);
                    if (bytes.length == 0) {
                        throw new IllegalArgumentException(
                            "Selected Python Lambda handler module is empty: " + candidate.getName());
                    }
                    String rawSource = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
                    String stripped = stripPythonCommentsAndStrings(rawSource);
                    if (!definesPythonHandlerSymbol(stripped, symbolName)) {
                        throw new IllegalArgumentException(
                            "Python Lambda handler module '" + candidate.getName()
                                + "' does not define symbol '" + symbolName + "'");
                    }
                    return;
                }
            }
        }
        throw new IllegalArgumentException(
            "Selected Python Lambda handler module is absent or empty for handler " + handler);
    }

    /** Strips Python {@code #} line comments and quoted string/docstring literals while preserving line structure. */
    private static String stripPythonCommentsAndStrings(String source) {
        String normalized = source.startsWith("\uFEFF") ? source.substring(1) : source;
        normalized = normalized.replace("\r\n", "\n").replace('\r', '\n');
        StringBuilder out = new StringBuilder(normalized.length());
        int len = normalized.length();
        int i = 0;
        while (i < len) {
            char c = normalized.charAt(i);
            if (c == '#') {
                while (i < len && normalized.charAt(i) != '\n') {
                    i++;
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                boolean triple = i + 2 < len
                    && normalized.charAt(i + 1) == c
                    && normalized.charAt(i + 2) == c;
                if (triple) {
                    i += 3;
                    out.append("\"\"");
                    while (i < len) {
                        char sc = normalized.charAt(i);
                        if (sc == '\\' && i + 1 < len) {
                            if (normalized.charAt(i + 1) == '\n') {
                                out.append('\n');
                            }
                            i += 2;
                            continue;
                        }
                        if (sc == c && i + 2 < len
                            && normalized.charAt(i + 1) == c
                            && normalized.charAt(i + 2) == c) {
                            i += 3;
                            break;
                        }
                        if (sc == '\n') {
                            out.append('\n');
                        }
                        i++;
                    }
                } else {
                    i++;
                    out.append("\"\"");
                    while (i < len) {
                        char sc = normalized.charAt(i);
                        if (sc == '\\' && i + 1 < len) {
                            if (normalized.charAt(i + 1) == '\n') {
                                out.append('\n');
                            }
                            i += 2;
                            continue;
                        }
                        i++;
                        if (sc == c) {
                            break;
                        }
                        if (sc == '\n') {
                            out.append('\n');
                            break;
                        }
                    }
                }
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static boolean definesPythonHandlerSymbol(String strippedSource, String symbolName) {
        String quoted = java.util.regex.Pattern.quote(symbolName);
        java.util.regex.Pattern defPattern = java.util.regex.Pattern.compile(
            "^(?:async[ \\t]+)?def[ \\t]+" + quoted + "[ \\t]*\\(");
        java.util.regex.Pattern assignPattern = java.util.regex.Pattern.compile(
            "^" + quoted + "(?:[ \\t]*:[^=\\n]+)?[ \\t]*=(?!=)");
        java.util.regex.Pattern fromImportPattern = java.util.regex.Pattern.compile(
            "^from[ \\t]+[^\\n]+?[ \\t]+import[ \\t]+.*\\b" + quoted + "\\b(?![ \\t]+as\\b)");
        java.util.regex.Pattern importAsPattern = java.util.regex.Pattern.compile(
            "^import[ \\t]+[^\\n]+?[ \\t]+as[ \\t]+" + quoted + "\\b");
        java.util.regex.Pattern fromImportOpenParen = java.util.regex.Pattern.compile(
            "^from[ \\t]+[^\\n]+?[ \\t]+import[ \\t]*\\(");
        java.util.regex.Pattern parenImportSymbol = java.util.regex.Pattern.compile(
            "\\b" + quoted + "\\b(?![ \\t]+as\\b)");
        java.util.regex.Pattern nonModuleScopeHeader = java.util.regex.Pattern.compile(
            "^(?:class|(?:async[ \\t]+)?def)[ \\t]+");

        java.util.ArrayDeque<Integer> nonModuleScopeIndents = new java.util.ArrayDeque<>();
        boolean inModuleFromImportParens = false;

        for (String line : strippedSource.split("\n", -1)) {
            int indent = 0;
            int idx = 0;
            while (idx < line.length()) {
                char ch = line.charAt(idx);
                if (ch == ' ') {
                    indent++;
                    idx++;
                } else if (ch == '\t') {
                    indent += 4;
                    idx++;
                } else {
                    break;
                }
            }
            if (idx == line.length()) {
                continue;
            }
            String trimmed = line.substring(idx);
            if (inModuleFromImportParens) {
                int closeIdx = trimmed.indexOf(')');
                String segment = closeIdx >= 0 ? trimmed.substring(0, closeIdx) : trimmed;
                if (parenImportSymbol.matcher(segment).find()) {
                    return true;
                }
                if (closeIdx >= 0) {
                    inModuleFromImportParens = false;
                }
                continue;
            }

            while (!nonModuleScopeIndents.isEmpty() && indent <= nonModuleScopeIndents.peek()) {
                nonModuleScopeIndents.pop();
            }
            boolean atModuleScope = nonModuleScopeIndents.isEmpty();
            if (atModuleScope) {
                if (defPattern.matcher(trimmed).find()
                    || assignPattern.matcher(trimmed).find()
                    || fromImportPattern.matcher(trimmed).find()
                    || importAsPattern.matcher(trimmed).find()) {
                    return true;
                }
                if (fromImportOpenParen.matcher(trimmed).find() && !trimmed.contains(")")) {
                    inModuleFromImportParens = true;
                }
            }
            if (nonModuleScopeHeader.matcher(trimmed).find()) {
                nonModuleScopeIndents.push(indent);
            }
        }
        return false;
    }

    /** Verifies that a Node.js Lambda handler {@code <module>.<export>} maps to a non-empty archive module exporting that symbol. */
    private static void verifyNodejsHandlerEntry(ZipFile zip, String handler) throws IOException {
        int sep = handler.lastIndexOf('.');
        if (sep <= 0 || sep == handler.length() - 1) {
            throw new IllegalArgumentException("Invalid Node.js Lambda handler: " + handler);
        }
        String moduleBase = handler.substring(0, sep);
        String exportName = handler.substring(sep + 1);
        for (String ext : new String[] {".mjs", ".js", ".cjs"}) {
            var candidate = zip.getEntry(moduleBase + ext);
            if (candidate != null && !candidate.isDirectory()) {
                try (var input = zip.getInputStream(candidate)) {
                    byte[] bytes = readBounded(input, MAX_PACKAGE_BYTES);
                    if (bytes.length == 0) {
                        throw new IllegalArgumentException(
                            "Selected Node.js Lambda handler module is empty: " + candidate.getName());
                    }
                    String source = stripJsComments(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
                    if (!exportsHandlerSymbol(source, exportName)) {
                        throw new IllegalArgumentException(
                            "Node.js Lambda handler module '" + candidate.getName()
                                + "' does not export symbol '" + exportName + "'");
                    }
                    return;
                }
            }
        }
        throw new IllegalArgumentException(
            "Selected Node.js Lambda handler module is absent or empty for handler " + handler);
    }

    private static String stripJsComments(String source) {
        StringBuilder out = new StringBuilder(source.length());
        int len = source.length();
        int i = 0;
        while (i < len) {
            char c = source.charAt(i);
            if (c == '"' || c == '\'' || c == '`') {
                char quote = c;
                out.append(c);
                i++;
                while (i < len) {
                    char sc = source.charAt(i);
                    out.append(sc);
                    if (sc == '\\' && i + 1 < len) {
                        out.append(source.charAt(i + 1));
                        i += 2;
                        continue;
                    }
                    i++;
                    if (sc == quote) break;
                }
            } else if (c == '/' && i + 1 < len && source.charAt(i + 1) == '/') {
                i += 2;
                while (i < len && source.charAt(i) != '\n') i++;
            } else if (c == '/' && i + 1 < len && source.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < len && !(source.charAt(i) == '*' && source.charAt(i + 1) == '/')) i++;
                i = Math.min(len, i + 2);
                out.append(' ');
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static void validateReadQueriesJson(String raw) {
        Object parsed = new StrictJsonReader(raw).parseRoot();
        if (!(parsed instanceof Map<?, ?> obj)) {
            throw new IllegalArgumentException(
                "Packaged " + PipelineReadQueriesDescriptor.RESOURCE_PATH + " must be a JSON object");
        }
        Object schemaVersion = obj.get("schemaVersion");
        if (!(schemaVersion instanceof Number n) || n.intValue() != PipelineReadQueriesDescriptor.CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException(
                "Packaged " + PipelineReadQueriesDescriptor.RESOURCE_PATH + " must declare schemaVersion="
                    + PipelineReadQueriesDescriptor.CURRENT_SCHEMA_VERSION);
        }
        Object queries = obj.get("queries");
        if (!(queries instanceof java.util.List<?> list)) {
            throw new IllegalArgumentException(
                "Packaged " + PipelineReadQueriesDescriptor.RESOURCE_PATH + " must declare a 'queries' JSON array");
        }
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> q)
                || !(q.get("queryId") instanceof String qid) || qid.isBlank()
                || !(q.get("methods") instanceof java.util.List<?> methods) || methods.isEmpty()) {
                throw new IllegalArgumentException(
                    "Packaged " + PipelineReadQueriesDescriptor.RESOURCE_PATH + " contains an invalid query entry");
            }
        }
    }

    /** Zero-dependency strict RFC-8259 JSON parser for runtime-core descriptor validation. */
    private static final class StrictJsonReader {
        private final String s;
        private int pos;
        private int depth;

        private StrictJsonReader(String s) { this.s = s; }

        Object parseRoot() {
            skipWs();
            Object v = parseValue();
            skipWs();
            if (pos != s.length()) {
                throw new IllegalArgumentException("Trailing content in read-queries.json");
            }
            return v;
        }

        private Object parseValue() {
            if (++depth > 32) throw new IllegalArgumentException("read-queries.json nesting exceeds limit");
            try {
                skipWs();
                if (pos >= s.length()) throw new IllegalArgumentException("Unexpected EOF in read-queries.json");
                return switch (s.charAt(pos)) {
                    case '{' -> parseObject();
                    case '[' -> parseArray();
                    case '"' -> parseString();
                    case 't' -> expectLiteral("true", Boolean.TRUE);
                    case 'f' -> expectLiteral("false", Boolean.FALSE);
                    case 'n' -> expectLiteral("null", null);
                    default -> parseNumber();
                };
            } finally {
                depth--;
            }
        }

        private Map<String, Object> parseObject() {
            pos++;
            Map<String, Object> map = new HashMap<>();
            skipWs();
            if (pos < s.length() && s.charAt(pos) == '}') { pos++; return map; }
            while (true) {
                skipWs();
                String key = parseString();
                if (map.containsKey(key)) throw new IllegalArgumentException("Duplicate JSON key '" + key + "'");
                skipWs();
                expect(':');
                map.put(key, parseValue());
                skipWs();
                if (pos < s.length() && s.charAt(pos) == ',') { pos++; continue; }
                expect('}');
                return map;
            }
        }

        private java.util.List<Object> parseArray() {
            pos++;
            java.util.List<Object> list = new java.util.ArrayList<>();
            skipWs();
            if (pos < s.length() && s.charAt(pos) == ']') { pos++; return list; }
            while (true) {
                list.add(parseValue());
                skipWs();
                if (pos < s.length() && s.charAt(pos) == ',') { pos++; continue; }
                expect(']');
                return list;
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (pos >= s.length()) throw new IllegalArgumentException("Unterminated escape");
                    char e = s.charAt(pos++);
                    switch (e) {
                        case '"', '\\', '/' -> sb.append(e);
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (pos + 4 > s.length()) throw new IllegalArgumentException("Bad unicode escape");
                            sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                            pos += 4;
                        }
                        default -> throw new IllegalArgumentException("Invalid escape \\" + e);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated string in read-queries.json");
        }

        private Number parseNumber() {
            int start = pos;
            if (pos < s.length() && s.charAt(pos) == '-') pos++;
            while (pos < s.length() && Character.isDigit(s.charAt(pos))) pos++;
            boolean frac = false;
            if (pos < s.length() && s.charAt(pos) == '.') { frac = true; pos++; while (pos < s.length() && Character.isDigit(s.charAt(pos))) pos++; }
            if (pos < s.length() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                frac = true; pos++;
                if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) pos++;
                while (pos < s.length() && Character.isDigit(s.charAt(pos))) pos++;
            }
            if (pos == start) throw new IllegalArgumentException("Unexpected token in read-queries.json");
            String token = s.substring(start, pos);
            return frac ? Double.parseDouble(token) : Long.parseLong(token);
        }

        private Object expectLiteral(String lit, Object val) {
            if (!s.startsWith(lit, pos)) throw new IllegalArgumentException("Expected " + lit + " in read-queries.json");
            pos += lit.length();
            return val;
        }

        private void expect(char c) {
            if (pos >= s.length() || s.charAt(pos) != c) {
                throw new IllegalArgumentException("Expected '" + c + "' in read-queries.json");
            }
            pos++;
        }

        private void skipWs() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') pos++;
                else break;
            }
        }
    }

    private static boolean exportsHandlerSymbol(String source, String exportName) {
        String quoted = java.util.regex.Pattern.quote(exportName);
        java.util.regex.Pattern pattern = java.util.regex.Pattern.compile(
            "(?:export\\s+(?:async\\s+)?(?:function|const|let|var)\\s+" + quoted + "\\b)"
                + "|(?:export\\s*\\{[^}]*(?:\\bas\\s+" + quoted + "\\b|\\b" + quoted + "\\s*(?:,|\\})))"
                + "|(?:exports\\." + quoted + "\\s*=)"
                + "|(?:module\\.exports\\s*=\\s*\\{[^}]*\\b" + quoted + "\\b)");
        return pattern.matcher(source).find();
    }

    /** Resolves Lambda root facts only when no second nested copy competes with them. */
    private static byte[] lambdaRuntimeFacts(ZipFile zip, byte[] nestedFacts) throws IOException {
        var rootFacts = zip.getEntry(PipelineReleaseRuntimeCapabilities.RESOURCE_PATH);
        if (rootFacts == null) return nestedFacts;
        if (nestedFacts != null)
            throw new IllegalArgumentException("Lambda ZIP has runtime capability facts in multiple locations");
        try (var input = zip.getInputStream(rootFacts)) {
            return readBounded(input, PipelineReleaseRuntimeCapabilities.MAX_BYTES);
        }
    }

    /** Reads bounded metadata or entry bytes, requiring a complete central directory for nested archives. */
    private static Map<String,byte[]> readPackage(ZipFile outer, String path, Optional<String> entryClass) throws IOException {
        Map<String,byte[]> resources = new HashMap<>();
        String selectedClass = entryClass.map(name -> name.replace('.', '/') + ".class").orElse("");
        boolean entryFound = entryClass.isEmpty();
        long metadataSize = 0;
        if (path.equals(".")) {
            var names = outer.entries();
            while (names.hasMoreElements()) {
                var item = names.nextElement();
                if (item.isDirectory()) continue;
                if (entryClass.isPresent() && item.getName().equals(selectedClass)) {
                    try (var input = outer.getInputStream(item)) {
                        entryFound = readBounded(input, MAX_PACKAGE_BYTES).length > 0;
                    }
                }
                if (entryClass.isEmpty() && (item.getName().startsWith(PREFIX) || item.getName().equals(PipelineReleaseRuntimeCapabilities.RESOURCE_PATH))) {
                    try (var input = outer.getInputStream(item)) {
                        byte[] value = readBounded(input, MAX_METADATA_BYTES);
                        metadataSize += value.length;
                        checkMetadataSize(metadataSize, resources.size());
                        resources.put(item.getName(), value);
                    }
                }
            }
        } else {
            Path file = nestedPackage(outer, path);
            try (var zip = new ZipFile(file.toFile())) {
                validateNames(zip);
                long expanded = 0;
                var entries = zip.entries();
                while (entries.hasMoreElements()) {
                    var item = entries.nextElement();
                    if (item.isDirectory()) continue;
                    byte[] value;
                    try (var input = zip.getInputStream(item)) { value = readBounded(input, MAX_PACKAGE_BYTES); }
                    expanded += value.length;
                    if (expanded > MAX_PACKAGE_BYTES) throw new IllegalArgumentException("Expanded package JAR exceeds 64 MiB");
                    if (entryClass.isEmpty() && (item.getName().startsWith(PREFIX) || item.getName().equals(PipelineReleaseRuntimeCapabilities.RESOURCE_PATH))) {
                        metadataSize += value.length;
                        checkMetadataSize(metadataSize, resources.size());
                        resources.put(item.getName(), value);
                    }
                    if (item.getName().equals(selectedClass) && value.length > 0) entryFound = true;
                }
            } finally {
                Files.deleteIfExists(file);
            }
        }
        if (!entryFound) throw new IllegalArgumentException("Selected entry class is absent from declared entry package " + path);
        return resources;
    }

    /** Shares exact declared-package extraction with the independent closure resolver. */
    static Map<String, byte[]> compiledTruth(Path artifact, String packagePath) throws IOException {
        try (var zip = new ZipFile(artifact.toFile())) {
            validateNames(zip);
            return readPackage(zip, packagePath, Optional.empty());
        }
    }

    /** Copies a bounded nested archive to a seekable temporary file for ZIP directory validation. */
    private static Path nestedPackage(ZipFile outer, String path) throws IOException {
        var nested = outer.getEntry(path);
        if (nested == null || nested.isDirectory()) throw new IllegalArgumentException("Declared package JAR is absent: " + path);
        byte[] bytes;
        try (var input = outer.getInputStream(nested)) { bytes = readBounded(input, MAX_PACKAGE_BYTES); }
        Path file = Files.createTempFile("tpf-release-package-", ".jar");
        try {
            Files.write(file, bytes);
            return file;
        } catch (IOException | RuntimeException failure) {
            Files.deleteIfExists(file);
            throw failure;
        }
    }

    /** Lambda searches root classes before lib JARs, whose documented precedence is Unicode filename order. */
    private static void rejectShadowedEntry(ZipFile outer, String path, String entryClass) throws IOException {
        if (path.equals(".")) return;
        String selectedClass = entryClass.replace('.', '/') + ".class";
        var root = outer.getEntry(selectedClass);
        if (root != null && !root.isDirectory()) {
            throw new IllegalArgumentException("Selected entry class is shadowed by ZIP root: " + entryClass);
        }
        var preceding = outer.stream().filter(item -> !item.isDirectory()).map(java.util.zip.ZipEntry::getName)
            .filter(name -> name.startsWith("lib/") && name.indexOf('/', 4) < 0 && name.endsWith(".jar"))
            .filter(name -> name.compareTo(path) < 0).sorted().toList();
        for (String earlier : preceding) {
            Path file = nestedPackage(outer, earlier);
            try (var jar = new ZipFile(file.toFile())) {
                validateNames(jar);
                var candidate = jar.getEntry(selectedClass);
                if (candidate != null && !candidate.isDirectory()) {
                    throw new IllegalArgumentException("Selected entry class is shadowed by " + earlier + ": " + entryClass);
                }
            } finally {
                Files.deleteIfExists(file);
            }
        }
    }

    /** Bounds aggregate compiler metadata and resource count before retaining more entries. */
    private static void checkMetadataSize(long bytes, int entries) {
        if (bytes > MAX_METADATA_BYTES || entries >= 4096)
            throw new IllegalArgumentException("Packaged Compiled Truth exceeds supported resource bounds");
    }

    /** Rejects duplicate and unsafe central-directory names before reading package contents. */
    private static void validateNames(ZipFile zip) {
        Set<String> names = new HashSet<>();
        var entries = zip.entries();
        while (entries.hasMoreElements()) validateName(entries.nextElement().getName(), names);
    }

    /** Keeps archive members relative, canonical, unique and within the entry-count limit. */
    private static void validateName(String name, Set<String> names) {
        if (!names.add(name) || names.size() > MAX_ENTRIES || name.startsWith("/") || name.contains("\\")
            || java.util.Arrays.stream(name.split("/")).anyMatch(p -> p.equals("..") || p.equals(".")))
            throw new IllegalArgumentException("Unsafe or duplicate archive entry " + name);
    }

    /** Consumes the complete member or rejects it before exceeding the supported byte bound. */
    private static byte[] readBounded(InputStream input, int maximum) throws IOException {
        byte[] bytes = input.readNBytes(maximum + 1);
        if (bytes.length > maximum) throw new IllegalArgumentException("Package resource exceeds supported size limit");
        return bytes;
    }

    /** Requires the exact compiler resource set and byte-identical contents in the executing package. */
    private static void compare(Map<String,byte[]> expected, Map<String,byte[]> actual) {
        if (!expected.keySet().equals(actual.keySet())) throw new IllegalArgumentException("Executing package has a different Compiled Truth resource set");
        for (String name : expected.keySet()) {
            if (!MessageDigest.isEqual(expected.get(name), actual.get(name)))
                throw new IllegalArgumentException("Executing package Compiled Truth differs: " + name);
        }
    }
}
