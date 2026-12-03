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

package org.pipelineframework.config.source;

import java.util.Objects;

/**
 * Immutable 1-based source coordinates inside an authored pipeline file.
 *
 * @param resource display or relative resource path of the source file
 * @param startLine 1-based starting line number
 * @param startColumn 1-based starting column number
 * @param endLine 1-based ending line number
 * @param endColumn 1-based ending column number
 */
public record SourceSpan(
    String resource,
    int startLine,
    int startColumn,
    int endLine,
    int endColumn
) {
    /**
     * Validates source span coordinates.
     */
    public SourceSpan {
        Objects.requireNonNull(resource, "resource must not be null");
        if (resource.isBlank()) {
            throw new IllegalArgumentException("resource must not be blank");
        }
        if (startLine < 1 || startColumn < 1) {
            throw new IllegalArgumentException("startLine and startColumn must be >= 1");
        }
        if (endColumn < 1) {
            throw new IllegalArgumentException("endColumn must be >= 1");
        }
        if (endLine < startLine || (endLine == startLine && endColumn < startColumn)) {
            throw new IllegalArgumentException("end coordinates must not precede start coordinates");
        }
    }

    /**
     * Creates a single-point source span.
     *
     * @param resource resource identifier
     * @param line 1-based line number
     * @param column 1-based column number
     * @return point span at {@code (line, column)}
     */
    public static SourceSpan point(String resource, int line, int column) {
        return new SourceSpan(resource, line, column, line, column);
    }

    /**
     * Returns a span covering from this span's start through the given end span.
     *
     * @param end ending span in the same resource
     * @return merged span
     */
    public SourceSpan through(SourceSpan end) {
        Objects.requireNonNull(end, "end must not be null");
        if (!resource.equals(end.resource)) {
            return this;
        }
        if (end.endLine < startLine || (end.endLine == startLine && end.endColumn < startColumn)) {
            return this;
        }
        return new SourceSpan(resource, startLine, startColumn, end.endLine, end.endColumn);
    }

    /**
     * Formats this span as {@code resource:line:column} for compiler diagnostics.
     *
     * @return formatted diagnostic prefix
     */
    public String format() {
        return resource + ":" + startLine + ":" + startColumn;
    }
}
