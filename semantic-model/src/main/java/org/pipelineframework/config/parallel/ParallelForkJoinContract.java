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

package org.pipelineframework.config.parallel;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Canonical contract for a structured single-engine {@code .par} fork-join step (ADR-0098).
 *
 * @param stepName step display name
 * @param inputTypeName canonical unary input type entering every arm
 * @param joinTypeName canonical join record type emitted after all arms complete
 * @param syntheticJoin {@code true} when the join record was compiler-synthesized for local consumption
 * @param arms ordered list of at least two uniquely named unary arms
 * @param canonicalFingerprint deterministic SHA-256 fingerprint of this fork-join contract
 */
public record ParallelForkJoinContract(
    String stepName,
    String inputTypeName,
    String joinTypeName,
    boolean syntheticJoin,
    List<ParallelArmContract> arms,
    String canonicalFingerprint
) {
    public ParallelForkJoinContract {
        stepName = requireNonBlank(stepName, "stepName");
        inputTypeName = requireNonBlank(inputTypeName, "inputTypeName");
        joinTypeName = requireNonBlank(joinTypeName, "joinTypeName");
        Objects.requireNonNull(arms, "arms must not be null");
        if (arms.size() < 2) {
            throw new IllegalArgumentException("Parallel fork-join '" + stepName + "' requires at least 2 arms");
        }
        Set<String> seen = new LinkedHashSet<>();
        for (ParallelArmContract arm : arms) {
            Objects.requireNonNull(arm, "arm must not be null");
            if (!seen.add(arm.armName())) {
                throw new IllegalArgumentException(
                    "Duplicate parallel arm name '" + arm.armName() + "' in step '" + stepName + "'");
            }
        }
        arms = List.copyOf(arms);
        canonicalFingerprint = requireNonBlank(canonicalFingerprint, "canonicalFingerprint");
    }

    /**
     * Constructs a {@link ParallelForkJoinContract} and computes its canonical SHA-256 fingerprint.
     *
     * @param stepName step display name
     * @param inputTypeName canonical input type name
     * @param joinTypeName canonical join record type name
     * @param syntheticJoin whether the join record was compiler-synthesized
     * @param arms ordered parallel arms
     * @return fingerprinted fork-join contract
     */
    public static ParallelForkJoinContract of(
        String stepName,
        String inputTypeName,
        String joinTypeName,
        boolean syntheticJoin,
        List<ParallelArmContract> arms
    ) {
        String normalizedStep = requireNonBlank(stepName, "stepName");
        String normalizedInput = requireNonBlank(inputTypeName, "inputTypeName");
        String normalizedJoin = requireNonBlank(joinTypeName, "joinTypeName");
        String fp = ParallelContractCodec.fingerprint(
            normalizedStep, normalizedInput, normalizedJoin, syntheticJoin, arms);
        return new ParallelForkJoinContract(
            normalizedStep, normalizedInput, normalizedJoin, syntheticJoin, arms, fp);
    }

    private static String requireNonBlank(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
        return value.trim();
    }
}
