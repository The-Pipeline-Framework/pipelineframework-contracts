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

import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import org.pipelineframework.config.source.SourceManifest;
import org.pipelineframework.config.source.SourceSpanIndex;
import org.pipelineframework.tpl.TplAst.TplFile;
import org.pipelineframework.tpl.TplModuleResolver.ResolvedProgram;
import org.pipelineframework.tpl.TplV3Lowerer.LoweredResult;

/**
 * Public facade for compiling The Pipeline Language ({@code .tpl}) files into TPF's canonical v3
 * document model alongside deterministic {@link SourceManifest} and {@link SourceSpanIndex}
 * metadata.
 */
public final class TplCompilerFrontend {

    /**
     * Complete compilation result of a {@code .tpl} frontend invocation.
     *
     * @param document canonical v3 document map consumable by all TPF DSL loaders
     * @param sourceManifest deterministic manifest of root, imported {@code .tpl}, and included assets
     * @param sourceSpans index mapping lowered semantic names back to {@code .tpl} source coordinates
     * @param rootAst parsed root AST
     */
    public record TplCompilationResult(
        Map<String, Object> document,
        SourceManifest sourceManifest,
        SourceSpanIndex sourceSpans,
        TplFile rootAst
    ) {
        public TplCompilationResult {
            Objects.requireNonNull(document, "document must not be null");
            Objects.requireNonNull(sourceManifest, "sourceManifest must not be null");
            Objects.requireNonNull(sourceSpans, "sourceSpans must not be null");
            Objects.requireNonNull(rootAst, "rootAst must not be null");
        }
    }

    private TplCompilerFrontend() {
    }

    /**
     * Returns whether the supplied path has a {@code .tpl} extension.
     *
     * @param path file path
     * @return {@code true} when the file name ends with {@code .tpl}
     */
    public static boolean isTplPath(Path path) {
        if (path == null || path.getFileName() == null) {
            return false;
        }
        return isTplResourceName(path.getFileName().toString());
    }

    /**
     * Returns whether the supplied resource name ends with {@code .tpl}.
     *
     * @param resourceName file or classpath resource name
     * @return {@code true} when ending with {@code .tpl} (case-insensitive)
     */
    public static boolean isTplResourceName(String resourceName) {
        return resourceName != null && resourceName.toLowerCase(Locale.ROOT).endsWith(".tpl");
    }

    /**
     * Compiles a root {@code .tpl} file using its parent directory as the import/include
     * containment root.
     *
     * @param rootTplPath path to the root {@code .tpl} file
     * @return compilation result
     */
    public static TplCompilationResult compile(Path rootTplPath) {
        Objects.requireNonNull(rootTplPath, "rootTplPath must not be null");
        Path normalized = rootTplPath.toAbsolutePath().normalize();
        Path parent = normalized.getParent();
        if (parent == null) {
            throw new IllegalArgumentException("TPL file path has no parent directory: " + rootTplPath);
        }
        return compile(normalized, parent);
    }

    /**
     * Compiles a root {@code .tpl} file with an explicit containment root directory.
     *
     * @param rootTplPath path to the root {@code .tpl} file
     * @param containmentRoot directory root that relative {@code import} and {@code include} paths may not escape
     * @return compilation result
     */
    public static TplCompilationResult compile(Path rootTplPath, Path containmentRoot) {
        ResolvedProgram program = TplModuleResolver.resolveFile(rootTplPath, containmentRoot);
        LoweredResult lowered = TplV3Lowerer.lower(program);
        return new TplCompilationResult(
            lowered.document(), program.sourceManifest(), lowered.sourceSpans(), program.rootFile());
    }

    /**
     * Compiles an in-memory {@code .tpl} string (for unit tests and classpath stream fragments).
     *
     * @param resource logical resource name
     * @param source UTF-8 TPL source
     * @return compilation result
     */
    public static TplCompilationResult compileString(String resource, String source) {
        ResolvedProgram program = TplModuleResolver.resolveInMemory(resource, source);
        LoweredResult lowered = TplV3Lowerer.lower(program);
        return new TplCompilationResult(
            lowered.document(), program.sourceManifest(), lowered.sourceSpans(), program.rootFile());
    }
}
