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

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.pipelineframework.config.ImmutableConfigValues;
import org.pipelineframework.config.expression.PureExprCanonicalizer;

/**
 * Deterministic map codec and SHA-256 fingerprinting for {@link ParallelForkJoinContract}.
 */
public final class ParallelContractCodec {

    private ParallelContractCodec() {
    }

    /**
     * Converts a {@link ParallelForkJoinContract} to an immutable canonical map.
     *
     * @param contract parallel fork-join contract
     * @return canonical map including {@code canonicalFingerprint}
     */
    public static Map<String, Object> toMap(ParallelForkJoinContract contract) {
        Objects.requireNonNull(contract, "contract must not be null");
        Map<String, Object> out = new LinkedHashMap<>(bodyMap(
            contract.stepName(),
            contract.inputTypeName(),
            contract.joinTypeName(),
            contract.syntheticJoin(),
            contract.arms()));
        out.put("canonicalFingerprint", contract.canonicalFingerprint());
        return Collections.unmodifiableMap(out);
    }

    /**
     * Decodes a {@link ParallelForkJoinContract} from a canonical map.
     *
     * @param map canonical map produced by {@link #toMap(ParallelForkJoinContract)}
     * @return decoded contract
     */
    public static ParallelForkJoinContract fromMap(Map<?, ?> map) {
        Objects.requireNonNull(map, "parallel map must not be null");
        String stepName = requireString(map, "stepName");
        String inputTypeName = requireString(map, "inputTypeName");
        String joinTypeName = requireString(map, "joinTypeName");
        boolean syntheticJoin = false;
        if (map.containsKey("syntheticJoin") && map.get("syntheticJoin") != null) {
            Object rawSynthetic = map.get("syntheticJoin");
            if (!(rawSynthetic instanceof Boolean b)) {
                throw new IllegalArgumentException(
                    "Parallel fork-join 'syntheticJoin' must be a boolean, got: " + rawSynthetic);
            }
            syntheticJoin = b;
        }
        Object rawArms = map.get("arms");
        if (!(rawArms instanceof List<?> armList) || armList.size() < 2) {
            throw new IllegalArgumentException("Parallel fork-join '" + stepName + "' requires at least 2 arms");
        }
        List<ParallelArmContract> arms = new ArrayList<>(armList.size());
        for (Object item : armList) {
            if (!(item instanceof Map<?, ?> armMap)) {
                throw new IllegalArgumentException("Parallel arm entry must be a map");
            }
            Object rawSteps = armMap.get("steps");
            if (!(rawSteps instanceof List<?> stepList) || stepList.isEmpty()) {
                throw new IllegalArgumentException("Parallel arm requires a non-empty steps list");
            }
            List<Map<String, Object>> steps = new ArrayList<>(stepList.size());
            for (Object stepObj : stepList) {
                if (!(stepObj instanceof Map<?, ?> sMap)) {
                    throw new IllegalArgumentException("Parallel arm step entry must be a map");
                }
                Map<String, Object> copied = new LinkedHashMap<>();
                sMap.forEach((k, v) -> copied.put(String.valueOf(k), v));
                steps.add(ImmutableConfigValues.copy(copied));
            }
            arms.add(new ParallelArmContract(
                requireString(armMap, "armName"),
                requireString(armMap, "armStepId"),
                requireString(armMap, "inputTypeName"),
                requireString(armMap, "outputTypeName"),
                steps));
        }
        String computed = fingerprint(stepName, inputTypeName, joinTypeName, syntheticJoin, arms);
        if (map.containsKey("canonicalFingerprint") && map.get("canonicalFingerprint") != null) {
            Object supplied = map.get("canonicalFingerprint");
            if (!(supplied instanceof String s) || s.isBlank()) {
                throw new IllegalArgumentException(
                    "Parallel fork-join 'canonicalFingerprint' must be a non-blank string");
            }
            if (!s.equals(computed)) {
                throw new IllegalArgumentException(
                    "Parallel fork-join fingerprint mismatch: expected " + computed + " but found " + s);
            }
        }
        return new ParallelForkJoinContract(stepName, inputTypeName, joinTypeName, syntheticJoin, arms, computed);
    }

    static String fingerprint(
        String stepName,
        String inputTypeName,
        String joinTypeName,
        boolean syntheticJoin,
        List<ParallelArmContract> arms
    ) {
        return PureExprCanonicalizer.fingerprintValue(
            bodyMap(stepName, inputTypeName, joinTypeName, syntheticJoin, arms));
    }

    private static Map<String, Object> bodyMap(
        String stepName,
        String inputTypeName,
        String joinTypeName,
        boolean syntheticJoin,
        List<ParallelArmContract> arms
    ) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("stepName", stepName);
        map.put("inputTypeName", inputTypeName);
        map.put("joinTypeName", joinTypeName);
        map.put("syntheticJoin", syntheticJoin);
        List<Map<String, Object>> armMaps = new ArrayList<>(arms.size());
        for (ParallelArmContract arm : arms) {
            Map<String, Object> armMap = new LinkedHashMap<>();
            armMap.put("armName", arm.armName());
            armMap.put("armStepId", arm.armStepId());
            armMap.put("inputTypeName", arm.inputTypeName());
            armMap.put("outputTypeName", arm.outputTypeName());
            armMap.put("steps", arm.steps());
            armMaps.add(Collections.unmodifiableMap(armMap));
        }
        map.put("arms", List.copyOf(armMaps));
        return Collections.unmodifiableMap(map);
    }

    private static String requireString(Map<?, ?> map, String key) {
        Object val = map.get(key);
        if (!(val instanceof String s) || s.isBlank()) {
            throw new IllegalArgumentException("Missing or blank string property '" + key + "'");
        }
        return s.trim();
    }
}
