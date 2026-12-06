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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import org.pipelineframework.config.source.SourceSpan;

/**
 * Zero-dependency JDK 21 indentation-significant lexer for The Pipeline Language ({@code .tpl}).
 *
 * <p>Blocks are delimited by spaces-only indentation ({@link TplToken.Kind#INDENT},
 * {@link TplToken.Kind#DEDENT}, and {@link TplToken.Kind#NEWLINE}). Newlines and indentation inside
 * {@code (...)} and {@code [...]} are suppressed so parameter groups, pure expressions, and lists
 * may wrap freely.
 */
public final class TplLexer {

    private static final int MAX_CODE_POINTS = 3_000_000;

    private final String resource;
    private final String source;
    private final int length;
    private int pos;
    private int line = 1;
    private int col = 1;

    private final Deque<Integer> indentStack = new ArrayDeque<>();
    private boolean atLineStart = true;
    private boolean hasContentOnLine;
    private int groupingDepth;

    private TplLexer(String resource, String source) {
        this.resource = Objects.requireNonNull(resource, "resource must not be null");
        this.source = Objects.requireNonNull(source, "source must not be null");
        if (source.codePointCount(0, source.length()) > MAX_CODE_POINTS) {
            throw new TplDiagnosticException(
                SourceSpan.point(resource, 1, 1),
                "Pipeline TPL source exceeds the " + MAX_CODE_POINTS + " character limit");
        }
        this.length = source.length();
        this.indentStack.push(0);
    }

    /**
     * Tokenizes a {@code .tpl} source string.
     *
     * @param resource display or relative resource identifier
     * @param source UTF-8 source text
     * @return immutable list of tokens ending with {@link TplToken.Kind#EOF}
     */
    public static List<TplToken> tokenize(String resource, String source) {
        return new TplLexer(resource, source).lex();
    }

    private List<TplToken> lex() {
        List<TplToken> tokens = new ArrayList<>();
        while (pos < length) {
            if (atLineStart && groupingDepth == 0) {
                if (!handleLineStart(tokens)) {
                    break;
                }
                if (pos >= length) {
                    break;
                }
            } else {
                skipMidLineWhitespaceAndComments();
                if (pos >= length) {
                    break;
                }
                if (atLineStart && groupingDepth == 0) {
                    continue;
                }
            }

            int startLine = line;
            int startCol = col;
            char c = peek();

            if (c == '\r' || c == '\n') {
                consumeNewline(tokens);
                continue;
            }

            if (c == '"') {
                if (peekAt(1) == '"' && peekAt(2) == '"') {
                    tokens.add(lexTextBlock(startLine, startCol));
                } else {
                    tokens.add(lexString(startLine, startCol));
                }
                hasContentOnLine = true;
                continue;
            }
            if (isIdentStart(c)) {
                tokens.add(lexIdent(startLine, startCol));
                hasContentOnLine = true;
                continue;
            }
            if (isDigit(c)) {
                tokens.add(lexNumberOrDuration(startLine, startCol));
                hasContentOnLine = true;
                continue;
            }

            hasContentOnLine = true;
            switch (c) {
                case '{', '}' -> throw new TplDiagnosticException(
                    SourceSpan.point(resource, startLine, startCol),
                    "Braces '" + c + "' are not used in .tpl; use indentation for blocks and '(key = value)' for parameters");
                case ';' -> throw new TplDiagnosticException(
                    SourceSpan.point(resource, startLine, startCol),
                    "Semicolons are not used in .tpl; write one declaration or step per line");
                case '(' -> {
                    advance();
                    groupingDepth++;
                    tokens.add(tok(TplToken.Kind.LPAREN, "(", startLine, startCol));
                }
                case ')' -> {
                    advance();
                    if (groupingDepth > 0) {
                        groupingDepth--;
                    }
                    tokens.add(tok(TplToken.Kind.RPAREN, ")", startLine, startCol));
                }
                case '[' -> {
                    advance();
                    groupingDepth++;
                    tokens.add(tok(TplToken.Kind.LBRACKET, "[", startLine, startCol));
                }
                case ']' -> {
                    advance();
                    if (groupingDepth > 0) {
                        groupingDepth--;
                    }
                    tokens.add(tok(TplToken.Kind.RBRACKET, "]", startLine, startCol));
                }
                case '<' -> {
                    advance();
                    if (pos < length && peek() == '=') {
                        advance();
                        tokens.add(tok(TplToken.Kind.LT_EQ, "<=", startLine, startCol, line, col - 1));
                    } else {
                        tokens.add(tok(TplToken.Kind.LT, "<", startLine, startCol));
                    }
                }
                case '>' -> {
                    advance();
                    if (pos < length && peek() == '=') {
                        advance();
                        tokens.add(tok(TplToken.Kind.GT_EQ, ">=", startLine, startCol, line, col - 1));
                    } else {
                        tokens.add(tok(TplToken.Kind.GT, ">", startLine, startCol));
                    }
                }
                case ',' -> { advance(); tokens.add(tok(TplToken.Kind.COMMA, ",", startLine, startCol)); }
                case ':' -> { advance(); tokens.add(tok(TplToken.Kind.COLON, ":", startLine, startCol)); }
                case '?' -> {
                    advance();
                    if (pos < length && peek() == '?') {
                        advance();
                        tokens.add(tok(TplToken.Kind.QMARK_QMARK, "??", startLine, startCol, line, col - 1));
                    } else {
                        tokens.add(tok(TplToken.Kind.QUESTION, "?", startLine, startCol));
                    }
                }
                case '@' -> { advance(); tokens.add(tok(TplToken.Kind.AT, "@", startLine, startCol)); }
                case '/' -> { advance(); tokens.add(tok(TplToken.Kind.SLASH, "/", startLine, startCol)); }
                case '*' -> { advance(); tokens.add(tok(TplToken.Kind.STAR, "*", startLine, startCol)); }
                case '+' -> { advance(); tokens.add(tok(TplToken.Kind.PLUS, "+", startLine, startCol)); }
                case '!' -> {
                    advance();
                    if (pos < length && peek() == '=') {
                        advance();
                        tokens.add(tok(TplToken.Kind.BANG_EQ, "!=", startLine, startCol, line, col - 1));
                    } else {
                        tokens.add(tok(TplToken.Kind.BANG, "!", startLine, startCol));
                    }
                }
                case '&' -> {
                    advance();
                    if (pos < length && peek() == '&') {
                        advance();
                        tokens.add(tok(TplToken.Kind.AMP_AMP, "&&", startLine, startCol, line, col - 1));
                    } else {
                        throw new TplDiagnosticException(
                            SourceSpan.point(resource, startLine, startCol),
                            "Unexpected character '&' (did you mean '&&'?)");
                    }
                }
                case '.' -> {
                    advance();
                    if (pos < length && peek() == '.') {
                        advance();
                        tokens.add(tok(TplToken.Kind.DOTDOT, "..", startLine, startCol, line, col - 1));
                    } else {
                        tokens.add(tok(TplToken.Kind.DOT, ".", startLine, startCol));
                    }
                }
                case '=' -> {
                    advance();
                    if (pos < length && peek() == '>') {
                        throw new TplDiagnosticException(
                            new SourceSpan(resource, startLine, startCol, startLine, startCol + 1),
                            "'=>' is not used in .tpl; use ':' for match arms, parallel branches, and inline expressions");
                    }
                    if (pos < length && peek() == '=') {
                        advance();
                        tokens.add(tok(TplToken.Kind.EQ_EQ, "==", startLine, startCol, line, col - 1));
                    } else {
                        tokens.add(tok(TplToken.Kind.EQUALS, "=", startLine, startCol));
                    }
                }
                case '-' -> {
                    advance();
                    if (pos < length && peek() == '>') {
                        throw new TplDiagnosticException(
                            new SourceSpan(resource, startLine, startCol, startLine, startCol + 1),
                            "'->' is not used in .tpl; declare output with 'pipeline of <OutputType>: <name>'");
                    }
                    tokens.add(tok(TplToken.Kind.MINUS, "-", startLine, startCol));
                }
                case '|' -> {
                    advance();
                    if (pos < length && peek() == '|') {
                        advance();
                        tokens.add(tok(TplToken.Kind.PIPE_PIPE, "||", startLine, startCol, line, col - 1));
                    } else if (pos < length && peek() == '>') {
                        throw new TplDiagnosticException(
                            new SourceSpan(resource, startLine, startCol, startLine, startCol + 1),
                            "'|>' is not used in .tpl; use 'via <Projector>' or 'using <Expr>'");
                    } else {
                        throw new TplDiagnosticException(
                            SourceSpan.point(resource, startLine, startCol),
                            "'|' is not used in .tpl; declare union variants as indented 'name: Type' lines (or use '||' for logical OR)");
                    }
                }
                default -> throw new TplDiagnosticException(
                    SourceSpan.point(resource, startLine, startCol),
                    "Unexpected character '" + c + "'");
            }
        }

        if (hasContentOnLine && groupingDepth == 0) {
            tokens.add(new TplToken(TplToken.Kind.NEWLINE, "\n", SourceSpan.point(resource, line, col)));
        }
        while (indentStack.size() > 1) {
            indentStack.pop();
            tokens.add(new TplToken(TplToken.Kind.DEDENT, "", SourceSpan.point(resource, line, col)));
        }
        tokens.add(new TplToken(TplToken.Kind.EOF, "", SourceSpan.point(resource, line, col)));
        return List.copyOf(tokens);
    }

    private boolean handleLineStart(List<TplToken> tokens) {
        while (pos < length) {
            int indent = 0;
            while (pos < length) {
                char c = peek();
                if (c == ' ') {
                    indent++;
                    advance();
                } else if (c == '\t') {
                    throw new TplDiagnosticException(
                        SourceSpan.point(resource, line, col),
                        "Tabs are not allowed for indentation in .tpl; use spaces");
                } else {
                    break;
                }
            }
            if (pos >= length) {
                return false;
            }
            char c = peek();
            if (c == '\r' || c == '\n') {
                consumeBlankNewline();
                continue;
            }
            if (c == '/' && peekAt(1) == '/') {
                skipLineComment();
                if (pos < length && (peek() == '\r' || peek() == '\n')) {
                    consumeBlankNewline();
                }
                continue;
            }
            if (c == '/' && peekAt(1) == '*') {
                boolean crossedLine = false;
                while (pos < length && peek() == '/' && peekAt(1) == '*') {
                    int beforeLine = line;
                    skipBlockComment();
                    if (line != beforeLine) {
                        crossedLine = true;
                    }
                    while (pos < length && peek() == ' ') {
                        advance();
                    }
                }
                if (pos >= length) {
                    return false;
                }
                if (peek() == '\r' || peek() == '\n') {
                    consumeBlankNewline();
                    continue;
                }
                if (peek() == '/' && peekAt(1) == '/') {
                    skipLineComment();
                    if (pos < length && (peek() == '\r' || peek() == '\n')) {
                        consumeBlankNewline();
                    }
                    continue;
                }
                if (crossedLine) {
                    indent = col - 1;
                }
            }

            int currentIndent = indentStack.peek();
            SourceSpan span = SourceSpan.point(resource, line, col);
            if (indent > currentIndent) {
                indentStack.push(indent);
                tokens.add(new TplToken(TplToken.Kind.INDENT, "", span));
            } else if (indent < currentIndent) {
                while (indentStack.size() > 1 && indentStack.peek() > indent) {
                    indentStack.pop();
                    tokens.add(new TplToken(TplToken.Kind.DEDENT, "", span));
                }
                if (indentStack.peek() != indent) {
                    throw new TplDiagnosticException(
                        span,
                        "Inconsistent indentation: found " + indent + " spaces, expected " + indentStack.peek());
                }
            }
            atLineStart = false;
            hasContentOnLine = false;
            return true;
        }
        return false;
    }

    private void skipMidLineWhitespaceAndComments() {
        while (pos < length) {
            char c = peek();
            if (c == ' ') {
                advance();
                continue;
            }
            if (c == '\t') {
                if (col == 1) {
                    throw new TplDiagnosticException(
                        SourceSpan.point(resource, line, col),
                        "Tabs are not allowed for indentation in .tpl; use spaces");
                }
                advance();
                continue;
            }
            if (groupingDepth > 0 && (c == '\r' || c == '\n')) {
                consumeBlankNewline();
                while (pos < length && peek() == ' ') {
                    advance();
                }
                if (pos < length && peek() == '\t') {
                    throw new TplDiagnosticException(
                        SourceSpan.point(resource, line, col),
                        "Tabs are not allowed for indentation in .tpl; use spaces");
                }
                continue;
            }
            if (c == '/' && peekAt(1) == '/') {
                skipLineComment();
                continue;
            }
            if (c == '/' && peekAt(1) == '*') {
                skipBlockComment();
                continue;
            }
            break;
        }
    }

    private void consumeNewline(List<TplToken> tokens) {
        int nlLine = line;
        int nlCol = col;
        consumeBlankNewline();
        if (groupingDepth == 0) {
            if (hasContentOnLine) {
                tokens.add(new TplToken(TplToken.Kind.NEWLINE, "\n", SourceSpan.point(resource, nlLine, nlCol)));
            }
            atLineStart = true;
            hasContentOnLine = false;
        }
    }

    private void consumeBlankNewline() {
        if (pos < length && peek() == '\r') {
            advance();
        }
        if (pos < length && peek() == '\n') {
            advance();
        }
    }

    private void skipLineComment() {
        advance();
        advance();
        while (pos < length && peek() != '\n' && peek() != '\r') {
            advance();
        }
    }

    private void skipBlockComment() {
        int commentLine = line;
        int commentCol = col;
        advance();
        advance();
        int depth = 1;
        while (pos < length && depth > 0) {
            if (peek() == '/' && peekAt(1) == '*') {
                advance();
                advance();
                depth++;
            } else if (peek() == '*' && peekAt(1) == '/') {
                advance();
                advance();
                depth--;
            } else {
                advance();
            }
        }
        if (depth > 0) {
            throw new TplDiagnosticException(
                SourceSpan.point(resource, commentLine, commentCol),
                "Unterminated block comment");
        }
    }

    private TplToken lexIdent(int startLine, int startCol) {
        int start = pos;
        advance();
        while (pos < length && isIdentPart(peek())) {
            advance();
        }
        String text = source.substring(start, pos);
        return tok(TplToken.Kind.IDENT, text, startLine, startCol, line, col - 1);
    }

    private TplToken lexNumberOrDuration(int startLine, int startCol) {
        int start = pos;
        while (pos < length && isDigit(peek())) {
            advance();
        }
        if (pos < length && isDurationUnitStart(peek())) {
            return lexDurationRest(start, startLine, startCol);
        }
        if (pos < length && peek() == '.' && isDigit(peekAt(1))) {
            advance();
            while (pos < length && isDigit(peek())) {
                advance();
            }
            return tok(TplToken.Kind.DECIMAL, source.substring(start, pos), startLine, startCol, line, col - 1);
        }
        return tok(TplToken.Kind.INT, source.substring(start, pos), startLine, startCol, line, col - 1);
    }

    private TplToken lexDurationRest(int start, int startLine, int startCol) {
        while (pos < length && (isDigit(peek()) || isAsciiLetter(peek()))) {
            advance();
        }
        String raw = source.substring(start, pos);
        String iso = parseDurationToIso(raw, new SourceSpan(resource, startLine, startCol, line, col - 1));
        return tok(TplToken.Kind.DURATION, iso, startLine, startCol, line, col - 1);
    }

    static String parseDurationToIso(String raw, SourceSpan span) {
        long days = 0;
        long hours = 0;
        long minutes = 0;
        long seconds = 0;
        long millis = 0;
        int i = 0;
        int n = raw.length();
        boolean matchedAny = false;
        while (i < n) {
            int numStart = i;
            while (i < n && isDigit(raw.charAt(i))) {
                i++;
            }
            if (numStart == i || i >= n) {
                throw new TplDiagnosticException(span, "Invalid duration literal '" + raw + "'");
            }
            long value;
            try {
                value = Long.parseLong(raw.substring(numStart, i));
            } catch (NumberFormatException e) {
                throw new TplDiagnosticException(
                    span, "Duration component out of 64-bit integer range in '" + raw + "'", e);
            }
            int unitStart = i;
            while (i < n && isAsciiLetter(raw.charAt(i))) {
                i++;
            }
            String unit = raw.substring(unitStart, i);
            matchedAny = true;
            try {
                switch (unit) {
                    case "d" -> days = Math.addExact(days, value);
                    case "h" -> hours = Math.addExact(hours, value);
                    case "m" -> minutes = Math.addExact(minutes, value);
                    case "s" -> seconds = Math.addExact(seconds, value);
                    case "ms" -> {
                        seconds = Math.addExact(seconds, value / 1000L);
                        millis += value % 1000L;
                        if (millis >= 1000L) {
                            seconds = Math.addExact(seconds, millis / 1000L);
                            millis %= 1000L;
                        }
                    }
                    default -> throw new TplDiagnosticException(
                        span,
                        "Unsupported duration unit '" + unit + "' in '" + raw + "' (expected d, h, m, s, or ms)");
                }
            } catch (ArithmeticException e) {
                throw new TplDiagnosticException(
                    span, "Duration literal overflows 64-bit integer range in '" + raw + "'", e);
            }
        }
        if (!matchedAny) {
            throw new TplDiagnosticException(span, "Invalid duration literal '" + raw + "'");
        }
        StringBuilder iso = new StringBuilder("P");
        if (days > 0) {
            iso.append(days).append('D');
        }
        if (hours > 0 || minutes > 0 || seconds > 0 || millis > 0 || days == 0) {
            iso.append('T');
            if (hours > 0) {
                iso.append(hours).append('H');
            }
            if (minutes > 0) {
                iso.append(minutes).append('M');
            }
            if (millis > 0) {
                long wholeSec;
                try {
                    wholeSec = Math.addExact(seconds, millis / 1000L);
                } catch (ArithmeticException e) {
                    throw new TplDiagnosticException(
                        span, "Duration literal overflows 64-bit seconds range in '" + raw + "'", e);
                }
                long remMs = millis % 1000L;
                iso.append(wholeSec);
                if (remMs > 0) {
                    String frac = String.format(Locale.ROOT, "%03d", remMs).replaceAll("0+$", "");
                    iso.append('.').append(frac);
                }
                iso.append('S');
            } else if (seconds > 0 || (days == 0 && hours == 0 && minutes == 0)) {
                iso.append(seconds).append('S');
            }
        }
        String result = iso.toString();
        try {
            java.time.Duration.parse(result);
        } catch (java.time.format.DateTimeParseException e) {
            throw new TplDiagnosticException(
                span, "Duration literal '" + raw + "' exceeds java.time.Duration range", e);
        }
        return result;
    }

    private TplToken lexString(int startLine, int startCol) {
        advance();
        StringBuilder sb = new StringBuilder();
        while (pos < length) {
            char c = peek();
            if (c == '"') {
                advance();
                return tok(TplToken.Kind.STRING, sb.toString(), startLine, startCol, line, col - 1);
            }
            if (c == '\n' || c == '\r') {
                throw new TplDiagnosticException(
                    SourceSpan.point(resource, startLine, startCol),
                    "Unterminated string literal (use \"\"\"...\"\"\" for multiline strings)");
            }
            if (c == '\\') {
                int escLine = line;
                int escCol = col;
                advance();
                if (pos >= length) {
                    throw new TplDiagnosticException(
                        SourceSpan.point(resource, startLine, startCol),
                        "Unterminated escape sequence in string literal");
                }
                char esc = advance();
                switch (esc) {
                    case '"' -> sb.append('"');
                    case '\\' -> sb.append('\\');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'u' -> {
                        if (pos + 4 > length) {
                            throw new TplDiagnosticException(
                                SourceSpan.point(resource, escLine, escCol),
                                "Invalid unicode escape in string literal");
                        }
                        String hex = source.substring(pos, pos + 4);
                        for (int k = 0; k < 4; k++) {
                            char hc = hex.charAt(k);
                            if (!isAsciiHexDigit(hc)) {
                                throw new TplDiagnosticException(
                                    SourceSpan.point(resource, escLine, escCol),
                                    "Invalid unicode escape '\\u" + hex + "' (expected four ASCII hex digits)");
                            }
                            advance();
                        }
                        sb.append((char) Integer.parseInt(hex, 16));
                    }
                    default -> throw new TplDiagnosticException(
                        SourceSpan.point(resource, escLine, escCol),
                        "Unsupported escape sequence '\\" + esc + "'");
                }
            } else {
                sb.append(advance());
            }
        }
        throw new TplDiagnosticException(
            SourceSpan.point(resource, startLine, startCol),
            "Unterminated string literal");
    }

    private TplToken lexTextBlock(int startLine, int startCol) {
        advance();
        advance();
        advance();
        while (pos < length && (peek() == ' ' || peek() == '\t')) {
            advance();
        }
        if (pos < length && peek() == '\r') {
            advance();
        }
        if (pos < length && peek() == '\n') {
            advance();
        }
        StringBuilder raw = new StringBuilder();
        while (pos < length) {
            if (peek() == '"' && peekAt(1) == '"' && peekAt(2) == '"') {
                advance();
                advance();
                advance();
                String normalized = raw.toString().replace("\r\n", "\n").stripIndent();
                return tok(TplToken.Kind.STRING, normalized, startLine, startCol, line, col - 1);
            }
            raw.append(advance());
        }
        throw new TplDiagnosticException(
            SourceSpan.point(resource, startLine, startCol),
            "Unterminated multiline text block");
    }

    private TplToken tok(TplToken.Kind kind, String text, int startLine, int startCol) {
        return new TplToken(kind, text, new SourceSpan(resource, startLine, startCol, startLine, startCol));
    }

    private TplToken tok(TplToken.Kind kind, String text, int startLine, int startCol, int endLine, int endCol) {
        int safeEndCol = Math.max(endCol, startLine == endLine ? startCol : 1);
        return new TplToken(kind, text, new SourceSpan(resource, startLine, startCol, endLine, safeEndCol));
    }

    private char peek() {
        return source.charAt(pos);
    }

    private char peekAt(int offset) {
        int idx = pos + offset;
        return idx < length ? source.charAt(idx) : '\0';
    }

    private char advance() {
        char c = source.charAt(pos++);
        if (c == '\n') {
            line++;
            col = 1;
        } else if (c == '\r') {
            if (pos >= length || source.charAt(pos) != '\n') {
                line++;
                col = 1;
            } else {
                col++;
            }
        } else {
            col++;
        }
        return c;
    }

    private static boolean isIdentStart(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || c == '_';
    }

    private static boolean isIdentPart(char c) {
        return isIdentStart(c) || isDigit(c);
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isAsciiHexDigit(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
    }

    private static boolean isDurationUnitStart(char c) {
        return c == 'd' || c == 'h' || c == 'm' || c == 's';
    }
}
