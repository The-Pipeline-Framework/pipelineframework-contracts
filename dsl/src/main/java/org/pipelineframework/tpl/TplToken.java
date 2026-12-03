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

import java.util.Objects;

import org.pipelineframework.config.source.SourceSpan;

/**
 * Lexical token produced by {@link TplLexer}.
 *
 * @param kind token category
 * @param text lexeme or decoded literal text
 * @param span source span covering this token
 */
public record TplToken(Kind kind, String text, SourceSpan span) {

    /**
     * Token categories for The Pipeline Language.
     */
    public enum Kind {
        IDENT,
        STRING,
        INT,
        DECIMAL,
        DURATION,
        LBRACE,
        RBRACE,
        LPAREN,
        RPAREN,
        LBRACKET,
        RBRACKET,
        LT,
        GT,
        DOT,
        DOTDOT,
        COMMA,
        COLON,
        SEMICOLON,
        EQUALS,
        ARROW,
        FAT_ARROW,
        PIPE,
        PIPE_GT,
        QUESTION,
        AT,
        SLASH,
        STAR,
        MINUS,
        PLUS,
        EQEQ,
        BANGEQ,
        LTE,
        GTE,
        ANDAND,
        OROR,
        BANG,
        QMARK_QMARK,
        EOF
    }

    public TplToken {
        Objects.requireNonNull(kind, "kind must not be null");
        Objects.requireNonNull(text, "text must not be null");
        Objects.requireNonNull(span, "span must not be null");
    }

    /**
     * Returns whether this token is an identifier matching the supplied contextual keyword.
     *
     * @param keyword contextual keyword text
     * @return {@code true} when kind is {@link Kind#IDENT} and text equals {@code keyword}
     */
    public boolean isWord(String keyword) {
        return kind == Kind.IDENT && text.equals(keyword);
    }

    /**
     * Returns whether this token immediately follows {@code previous} on the same line with no
     * intervening whitespace or comments.
     *
     * @param previous preceding token
     * @return {@code true} when directly adjacent
     */
    public boolean immediatelyFollows(TplToken previous) {
        return span.resource().equals(previous.span().resource())
            && span.startLine() == previous.span().endLine()
            && span.startColumn() == previous.span().endColumn() + 1;
    }
}
