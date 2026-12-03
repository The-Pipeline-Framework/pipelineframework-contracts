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

package org.pipelineframework.config.expression;

import java.util.Objects;
import java.util.Optional;

/**
 * Canonical contract for an inline pure expression step ({@code .project}, {@code .route}, or {@code .guard}).
 *
 * @param kind inline step category
 * @param inputParam variable name bound to the step input value (defaults to {@code it})
 * @param inputTypeName canonical input type name
 * @param outputTypeName canonical output type name
 * @param body pure expression body (record/union expression for project/route; boolean predicate for guard)
 * @param rejectSpec mandatory rejection descriptor for {@link InlineStepKind#GUARD}
 * @param canonicalFingerprint deterministic SHA-256 fingerprint of this contract
 */
public record InlineStepContract(
    InlineStepKind kind,
    String inputParam,
    String inputTypeName,
    String outputTypeName,
    PureExpr body,
    Optional<InlineRejectSpec> rejectSpec,
    String canonicalFingerprint
) {
    public InlineStepContract {
        Objects.requireNonNull(kind, "kind must not be null");
        inputParam = requireNonBlank(inputParam, "inputParam");
        inputTypeName = requireNonBlank(inputTypeName, "inputTypeName");
        outputTypeName = requireNonBlank(outputTypeName, "outputTypeName");
        Objects.requireNonNull(body, "body must not be null");
        rejectSpec = Objects.requireNonNull(rejectSpec, "rejectSpec must not be null");
        if (kind == InlineStepKind.GUARD && rejectSpec.isEmpty()) {
            throw new IllegalArgumentException("GUARD inline step requires rejectSpec");
        }
        if (kind != InlineStepKind.GUARD && rejectSpec.isPresent()) {
            throw new IllegalArgumentException("rejectSpec is supported only for GUARD inline steps");
        }
        if (kind == InlineStepKind.GUARD && !inputTypeName.equals(outputTypeName)) {
            throw new IllegalArgumentException("GUARD inline step must preserve input type as output type");
        }
        canonicalFingerprint = requireNonBlank(canonicalFingerprint, "canonicalFingerprint");
    }

    /**
     * Constructs an {@link InlineStepContract} and computes its canonical SHA-256 fingerprint.
     *
     * @param kind inline step category
     * @param inputParam bound input parameter name
     * @param inputTypeName canonical input type name
     * @param outputTypeName canonical output type name
     * @param body pure expression body
     * @param rejectSpec optional rejection spec (required for GUARD)
     * @return fingerprinted contract
     */
    public static InlineStepContract of(
        InlineStepKind kind,
        String inputParam,
        String inputTypeName,
        String outputTypeName,
        PureExpr body,
        Optional<InlineRejectSpec> rejectSpec
    ) {
        String fingerprint = PureExprCanonicalizer.fingerprintStep(
            kind, inputParam, inputTypeName, outputTypeName, body, rejectSpec);
        return new InlineStepContract(kind, inputParam, inputTypeName, outputTypeName, body, rejectSpec, fingerprint);
    }

    private static String requireNonBlank(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
        return value.trim();
    }
}
