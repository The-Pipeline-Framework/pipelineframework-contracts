/*
 * Copyright (c) 2023-2025 Mariano Barcia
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

package org.pipelineframework.config.pipeline;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

import org.pipelineframework.tpl.TplCompilerFrontend;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

/**
 * Loads a {@code pipeline.yaml} document through the framework's shared secure YAML grammar.
 */
public final class PipelineYamlDocumentLoader {
    private static final int MAX_CODE_POINTS = 3_000_000;
    private static final Pattern V3_DOCUMENT = Pattern.compile(
        "(?m)^version\\s*:\\s*(?:3|\"3\"|'3')\\s*(?:#.*)?$");
    private static final Pattern V3_COMPACT_OPTIONAL_NAME = Pattern.compile(
        "(?m)(\\[\\s*)([A-Za-z_][A-Za-z0-9_]*\\?)(\\s*,)");
    private static final Pattern V3_COMPACT_NULLABLE_TYPE = Pattern.compile(
        "(?m)(,\\s*)([A-Za-z_][A-Za-z0-9_.:-]*\\?)(\\s*\\])");
    private static final Pattern YAML_TYPES_BLOCK = Pattern.compile("^types\\s*:\\s*(?:#.*)?$");
    private static final Pattern YAML_FIELDS_BLOCK = Pattern.compile("^fields\\s*:(.*)$");
    private static final Pattern YAML_COMPACT_FIELD_ITEM = Pattern.compile("^-\\s*\\[");

    /** Load a pipeline configuration document ({@code .yaml}, {@code .yml}, or {@code .tpl}) from a UTF-8 file. */
    public Object load(Path configPath) {
        if (TplCompilerFrontend.isTplPath(configPath)) {
            return TplCompilerFrontend.compile(configPath).document();
        }
        try (Reader reader = Files.newBufferedReader(configPath, StandardCharsets.UTF_8)) {
            return parse(readSource(reader));
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read pipeline config: " + configPath, e);
        }
    }

    private static final Pattern TPL_USE_BLOCK_HEADER = Pattern.compile(
        "^use\\s+block\\s+\\S+");
    private static final Pattern TPL_RUNTIME_HEADER = Pattern.compile("^runtime\\s*\\(");
    private static final Pattern TPL_RUNTIME_DECLARATION = Pattern.compile(
        "^runtime\\s*\\(\\s*layout\\s*=\\s*[^()]+\\)$");
    private static final Pattern TPL_OTHER_HEADER = Pattern.compile(
        "^(?:module|app|import|bind|connector|source|publish|payload|representation|plugin|java|record|wrap|alias|union)\\s+[^:]");

    /** Load a pipeline YAML or TPL document from a UTF-8 input stream, closing the stream after reading. */
    public Object load(InputStream inputStream) {
        try (Reader reader = new InputStreamReader(inputStream, StandardCharsets.UTF_8)) {
            String source = readSource(reader);
            if (looksLikeTpl(source)) {
                return TplCompilerFrontend.compileString("<stream>.tpl", source).document();
            }
            return parse(source);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read pipeline config from input stream", e);
        }
    }

    /**
     * Load a pipeline configuration document from a UTF-8 input stream, dispatching {@code .tpl}
     * resources through {@link TplCompilerFrontend} and YAML resources through SnakeYAML.
     *
     * @param inputStream UTF-8 input stream (closed after reading)
     * @param resourceName logical resource path or filename used to detect {@code .tpl}
     * @return normalised document object
     */
    public Object load(InputStream inputStream, String resourceName) {
        try (Reader reader = new InputStreamReader(inputStream, StandardCharsets.UTF_8)) {
            String source = readSource(reader);
            if (TplCompilerFrontend.isTplResourceName(resourceName)
                || (!isExplicitYamlResourceName(resourceName) && looksLikeTpl(source))) {
                String effectiveName = (resourceName == null || resourceName.isBlank()) ? "<stream>.tpl" : resourceName;
                return TplCompilerFrontend.compileString(effectiveName, source).document();
            }
            return parse(source);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read pipeline config from resource: " + resourceName, e);
        }
    }

    /** Load a pipeline YAML or TPL document from a reader without closing the caller-owned reader. */
    public Object load(Reader reader) {
        try {
            String source = readSource(reader);
            if (looksLikeTpl(source)) {
                return TplCompilerFrontend.compileString("<reader>.tpl", source).document();
            }
            return parse(source);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read pipeline config from reader", e);
        }
    }

    private static boolean isExplicitYamlResourceName(String resourceName) {
        if (resourceName == null) {
            return false;
        }
        String lower = resourceName.trim().toLowerCase(java.util.Locale.ROOT);
        return lower.endsWith(".yaml") || lower.endsWith(".yml");
    }

    private static boolean looksLikeTpl(String source) {
        int i = skipWhitespaceAndTplComments(source, 0);
        int n = source.length();
        if (i >= n) {
            return false;
        }
        if (startsWithTplPipelineHeader(source, i)) {
            return true;
        }
        String firstLine = firstLogicalTplLine(source, i);
        if (isYamlMappingEntry(firstLine)) {
            return false;
        }
        return TPL_USE_BLOCK_HEADER.matcher(firstLine).find()
            || TPL_RUNTIME_HEADER.matcher(firstLine).find()
            || TPL_OTHER_HEADER.matcher(firstLine).find();
    }

    private static int findLineEnd(String source, int fromIndex) {
        int n = source.length();
        for (int idx = fromIndex; idx < n; idx++) {
            char c = source.charAt(idx);
            if (c == '\r' || c == '\n') {
                return idx;
            }
        }
        return -1;
    }

    /**
     * Matches a complete TPL pipeline declaration header:
     * {@code pipeline of <OutputType>[*]: <name>}.
     */
    private static boolean startsWithTplPipelineHeader(String source, int startIdx) {
        int n = source.length();
        int i = startIdx;
        if (!source.startsWith("pipeline", i)) {
            return false;
        }
        int afterKeyword = i + "pipeline".length();
        if (afterKeyword >= n || !Character.isWhitespace(source.charAt(afterKeyword))) {
            return false;
        }
        i = skipWhitespaceAndTplComments(source, afterKeyword);
        if (!source.startsWith("of", i)) {
            return false;
        }
        int afterOf = i + "of".length();
        if (afterOf >= n || !Character.isWhitespace(source.charAt(afterOf))) {
            return false;
        }
        i = consumeTplTypeRef(source, afterOf);
        if (i < 0) {
            return false;
        }
        i = skipWhitespaceAndTplComments(source, i);
        if (i < n && source.charAt(i) == '*') {
            i = skipWhitespaceAndTplComments(source, i + 1);
        }
        if (i >= n || source.charAt(i) != ':') {
            return false;
        }
        i = skipWhitespaceAndTplComments(source, i + 1);
        if (i >= n || !(Character.isLetter(source.charAt(i)) || source.charAt(i) == '_')) {
            return false;
        }
        return true;
    }

    private static int consumeTplTypeRef(String source, int startIdx) {
        int i = skipWhitespaceAndTplComments(source, startIdx);
        int n = source.length();
        if (i >= n) {
            return -1;
        }
        // Parse one TPL TypeRef (<ns.Type>, list<T>, or Ident with optional '?')
        if (source.charAt(i) == '<') {
            int close = source.indexOf('>', i + 1);
            if (close < 0) {
                return -1;
            }
            i = close + 1;
        } else {
            int identStart = i;
            if (!(Character.isLetter(source.charAt(i)) || source.charAt(i) == '_')) {
                return -1;
            }
            while (i < n && (Character.isLetterOrDigit(source.charAt(i)) || source.charAt(i) == '_')) {
                i++;
            }
            if ("list".equals(source.substring(identStart, i)) && i < n && source.charAt(i) == '<') {
                int close = source.indexOf('>', i + 1);
                if (close < 0) {
                    return -1;
                }
                i = close + 1;
                if (i < n && source.charAt(i) == '[') {
                    int closeBracket = source.indexOf(']', i + 1);
                    if (closeBracket < 0) {
                        return -1;
                    }
                    i = closeBracket + 1;
                }
            }
        }
        if (i < n && source.charAt(i) == '?') {
            i++;
        }
        return i;
    }

    private static int skipWhitespaceAndTplComments(String source, int i) {
        int n = source.length();
        while (i < n) {
            char c = source.charAt(i);
            if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                i++;
                continue;
            }
            if (c == '/' && i + 1 < n && source.charAt(i + 1) == '/') {
                int lineEnd = findLineEnd(source, i + 2);
                if (lineEnd < 0) {
                    return n;
                }
                if (source.charAt(lineEnd) == '\r' && lineEnd + 1 < n && source.charAt(lineEnd + 1) == '\n') {
                    i = lineEnd + 2;
                } else {
                    i = lineEnd + 1;
                }
                continue;
            }
            if (c == '/' && i + 1 < n && source.charAt(i + 1) == '*') {
                int j = i + 2;
                int depth = 1;
                while (j < n && depth > 0) {
                    char ch = source.charAt(j);
                    if (ch == '/' && j + 1 < n && source.charAt(j + 1) == '*') {
                        depth++;
                        j += 2;
                    } else if (ch == '*' && j + 1 < n && source.charAt(j + 1) == '/') {
                        depth--;
                        j += 2;
                    } else {
                        j++;
                    }
                }
                if (depth > 0) {
                    return n;
                }
                i = j;
                continue;
            }
            break;
        }
        return i;
    }

    private static String firstLogicalTplLine(String source, int startIdx) {
        StringBuilder out = new StringBuilder();
        boolean inDouble = false;
        boolean inSingle = false;
        int n = source.length();
        int idx = startIdx;
        while (idx < n) {
            char c = source.charAt(idx);
            if (!inDouble && !inSingle) {
                if (c == '\r' || c == '\n') {
                    break;
                }
                if (c == '/' && idx + 1 < n && source.charAt(idx + 1) == '/'
                    && (idx == startIdx || Character.isWhitespace(source.charAt(idx - 1))
                        || TPL_RUNTIME_DECLARATION.matcher(out).matches())) {
                    break;
                }
                if (c == '/' && idx + 1 < n && source.charAt(idx + 1) == '*') {
                    int j = idx + 2;
                    int depth = 1;
                    while (j < n && depth > 0) {
                        char ch = source.charAt(j);
                        if (ch == '/' && j + 1 < n && source.charAt(j + 1) == '*') {
                            depth++;
                            j += 2;
                        } else if (ch == '*' && j + 1 < n && source.charAt(j + 1) == '/') {
                            depth--;
                            j += 2;
                        } else {
                            j++;
                        }
                    }
                    if (depth > 0) {
                        break;
                    }
                    out.append(' ');
                    idx = j;
                    continue;
                }
                boolean canStartQuote = idx == startIdx
                    || Character.isWhitespace(source.charAt(idx - 1))
                    || source.charAt(idx - 1) == '{'
                    || source.charAt(idx - 1) == '['
                    || source.charAt(idx - 1) == ',';
                if (c == '"' && canStartQuote) {
                    inDouble = true;
                } else if (c == '\'' && canStartQuote) {
                    inSingle = true;
                }
                out.append(c);
                idx++;
            } else if (inDouble) {
                out.append(c);
                if (c == '\\' && idx + 1 < n) {
                    out.append(source.charAt(idx + 1));
                    idx += 2;
                } else {
                    if (c == '"') {
                        inDouble = false;
                    }
                    idx++;
                }
            } else {
                out.append(c);
                if (c == '\'') {
                    if (idx + 1 < n && source.charAt(idx + 1) == '\'') {
                        out.append('\'');
                        idx += 2;
                    } else {
                        inSingle = false;
                        idx++;
                    }
                } else {
                    idx++;
                }
            }
        }
        return out.toString().trim();
    }

    private static boolean isYamlMappingEntry(String line) {
        boolean inDouble = false;
        boolean inSingle = false;
        int depth = 0;
        int len = line.length();
        for (int idx = 0; idx < len; idx++) {
            char c = line.charAt(idx);
            if (inDouble) {
                if (c == '\\' && idx + 1 < len) {
                    idx++;
                } else if (c == '"') {
                    inDouble = false;
                }
                continue;
            }
            if (inSingle) {
                if (c == '\'') {
                    if (idx + 1 < len && line.charAt(idx + 1) == '\'') {
                        idx++;
                    } else {
                        inSingle = false;
                    }
                }
                continue;
            }
            if (c == '/' && idx + 1 < len && line.charAt(idx + 1) == '/'
                && (idx == 0 || Character.isWhitespace(line.charAt(idx - 1)))) {
                break;
            }
            boolean canStartQuote = idx == 0
                || Character.isWhitespace(line.charAt(idx - 1))
                || line.charAt(idx - 1) == '{'
                || line.charAt(idx - 1) == '['
                || line.charAt(idx - 1) == ',';
            if (c == '"' && canStartQuote) {
                inDouble = true;
            } else if (c == '\'' && canStartQuote) {
                inSingle = true;
            } else if (c == '{' || c == '(' || c == '[') {
                depth++;
            } else if (c == '}' || c == ')' || c == ']') {
                depth = Math.max(0, depth - 1);
            } else if (c == ':' && depth == 0) {
                if (idx + 1 == len || Character.isWhitespace(line.charAt(idx + 1))) {
                    return true;
                }
            }
        }
        return false;
    }

    private Object parse(String source) {
        LoaderOptions loaderOptions = new LoaderOptions();
        loaderOptions.setCodePointLimit(MAX_CODE_POINTS);
        loaderOptions.setMaxAliasesForCollections(50);
        loaderOptions.setAllowDuplicateKeys(false);
        return new Yaml(new SafeConstructor(loaderOptions)).load(normalizeV3QuestionMarkers(source));
    }

    private String readSource(Reader reader) throws IOException {
        StringBuilder source = new StringBuilder();
        char[] buffer = new char[8_192];
        int codePoints = 0;
        int read;
        while ((read = reader.read(buffer)) >= 0) {
            int addedCodePoints = Character.codePointCount(buffer, 0, read);
            if (!source.isEmpty()
                && read > 0
                && Character.isHighSurrogate(source.charAt(source.length() - 1))
                && Character.isLowSurrogate(buffer[0])) {
                addedCodePoints--;
            }
            if (codePoints + addedCodePoints > MAX_CODE_POINTS) {
                throw new YAMLException("Pipeline YAML exceeds the " + MAX_CODE_POINTS + " character limit");
            }
            source.append(buffer, 0, read);
            codePoints += addedCodePoints;
        }
        return source.toString();
    }

    private String normalizeV3QuestionMarkers(String source) {
        if (!V3_DOCUMENT.matcher(source).find()) {
            return source;
        }
        StringBuilder normalized = new StringBuilder(source.length());
        int typesIndent = -1;
        int typeIndent = -1;
        int memberIndent = -1;
        int fieldsIndent = -1;
        for (String line : source.split("(?<=\\n)", -1)) {
            String content = line.stripLeading();
            String structural = content.stripTrailing();
            if (structural.isBlank() || structural.startsWith("#")) {
                normalized.append(line);
                continue;
            }
            int indent = line.length() - content.length();
            if (typesIndent < 0) {
                if (indent == 0 && YAML_TYPES_BLOCK.matcher(structural).matches()) {
                    typesIndent = indent;
                }
                normalized.append(line);
                continue;
            }
            if (indent <= typesIndent) {
                typesIndent = -1;
                typeIndent = -1;
                memberIndent = -1;
                fieldsIndent = -1;
                normalized.append(line);
                continue;
            }
            if (typeIndent < 0 || indent <= typeIndent) {
                typeIndent = indent;
                memberIndent = -1;
                fieldsIndent = -1;
                normalized.append(line);
                continue;
            }
            if (fieldsIndent >= 0 && indent > fieldsIndent) {
                normalized.append(YAML_COMPACT_FIELD_ITEM.matcher(structural).find()
                    ? normalizeV3FieldTuple(line)
                    : line);
                continue;
            }
            fieldsIndent = -1;
            if (memberIndent < 0 || indent < memberIndent) {
                memberIndent = indent;
            }
            java.util.regex.Matcher fields = YAML_FIELDS_BLOCK.matcher(structural);
            if (indent == memberIndent && fields.matches()) {
                fieldsIndent = indent;
                normalized.append(fields.group(1).stripLeading().startsWith("[")
                    ? normalizeV3FieldTuple(line)
                    : line);
            } else {
                normalized.append(line);
            }
        }
        return normalized.toString();
    }

    private String normalizeV3FieldTuple(String source) {
        String namesQuoted = V3_COMPACT_OPTIONAL_NAME.matcher(source).replaceAll("$1\"$2\"$3");
        return V3_COMPACT_NULLABLE_TYPE.matcher(namesQuoted).replaceAll("$1\"$2\"$3");
    }
}
