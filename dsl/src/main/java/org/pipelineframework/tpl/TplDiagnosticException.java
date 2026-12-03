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
import java.util.Optional;

import org.pipelineframework.config.source.SourceSpan;

/**
 * Exception thrown when lexing, parsing, resolving, type-checking, or lowering a {@code .tpl}
 * pipeline definition fails.
 */
public final class TplDiagnosticException extends IllegalStateException {

    private final SourceSpan span;

    /**
     * Creates a diagnostic exception with an exact source span.
     *
     * @param span source span where the error occurred
     * @param message human-readable diagnostic message
     */
    public TplDiagnosticException(SourceSpan span, String message) {
        super(formatMessage(span, message));
        this.span = Objects.requireNonNull(span, "span must not be null");
    }

    /**
     * Creates a diagnostic exception with an exact source span and underlying cause.
     *
     * @param span source span where the error occurred
     * @param message human-readable diagnostic message
     * @param cause underlying cause
     */
    public TplDiagnosticException(SourceSpan span, String message, Throwable cause) {
        super(formatMessage(span, message), cause);
        this.span = Objects.requireNonNull(span, "span must not be null");
    }

    /**
     * Returns the source span associated with this diagnostic.
     *
     * @return source span
     */
    public SourceSpan span() {
        return span;
    }

    /**
     * Returns the source span wrapped in an {@link Optional}.
     *
     * @return optional source span
     */
    public Optional<SourceSpan> optionalSpan() {
        return Optional.of(span);
    }

    private static String formatMessage(SourceSpan span, String message) {
        Objects.requireNonNull(span, "span must not be null");
        Objects.requireNonNull(message, "message must not be null");
        return span.format() + ": " + message;
    }
}
