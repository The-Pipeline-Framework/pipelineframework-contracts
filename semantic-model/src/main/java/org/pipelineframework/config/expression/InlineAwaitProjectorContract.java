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

/**
 * Canonical contract for a pure inline {@code await} completion projector (ADR-0097).
 *
 * @param pendingParam parameter name bound to the immediate/pending operation output
 * @param answerParam parameter name bound to the untrusted completion payload
 * @param pendingTypeName canonical type name of the pending operation output
 * @param answerTypeName canonical type name of the completion payload
 * @param outputTypeName canonical type name of the projected step output
 * @param body pure expression producing {@code outputTypeName}
 * @param canonicalFingerprint deterministic SHA-256 fingerprint of this projector
 */
public record InlineAwaitProjectorContract(
    String pendingParam,
    String answerParam,
    String pendingTypeName,
    String answerTypeName,
    String outputTypeName,
    PureExpr body,
    String canonicalFingerprint
) {
    public InlineAwaitProjectorContract {
        pendingParam = requireNonBlank(pendingParam, "pendingParam");
        answerParam = requireNonBlank(answerParam, "answerParam");
        if (pendingParam.equals(answerParam)) {
            throw new IllegalArgumentException("pendingParam and answerParam must be distinct");
        }
        pendingTypeName = requireNonBlank(pendingTypeName, "pendingTypeName");
        answerTypeName = requireNonBlank(answerTypeName, "answerTypeName");
        outputTypeName = requireNonBlank(outputTypeName, "outputTypeName");
        Objects.requireNonNull(body, "body must not be null");
        canonicalFingerprint = requireNonBlank(canonicalFingerprint, "canonicalFingerprint");
    }

    /**
     * Constructs an {@link InlineAwaitProjectorContract} and computes its canonical SHA-256 fingerprint.
     *
     * @param pendingParam pending parameter name
     * @param answerParam completion payload parameter name
     * @param pendingTypeName pending canonical type name
     * @param answerTypeName completion payload canonical type name
     * @param outputTypeName projected output canonical type name
     * @param body pure expression body
     * @return fingerprinted contract
     */
    public static InlineAwaitProjectorContract of(
        String pendingParam,
        String answerParam,
        String pendingTypeName,
        String answerTypeName,
        String outputTypeName,
        PureExpr body
    ) {
        String fingerprint = PureExprCanonicalizer.fingerprintProjector(
            pendingParam, answerParam, pendingTypeName, answerTypeName, outputTypeName, body);
        return new InlineAwaitProjectorContract(
            pendingParam, answerParam, pendingTypeName, answerTypeName, outputTypeName, body, fingerprint);
    }

    private static String requireNonBlank(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
        return value.trim();
    }
}
