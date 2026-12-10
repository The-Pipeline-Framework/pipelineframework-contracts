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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.UnaryOperator;

/**
 * Canonical step-name and conventional Java service-class derivation rules for {@code .tpl},
 * aligned with TPF's historical {@code Process<Verb><Type>Service} naming conventions.
 */
public final class TplNaming {

    private TplNaming() {
    }

    /**
     * Derives a stable canonical display name from a service class, handler symbol, or operation
     * target when an authored step omits {@code as "..."}.
     *
     * @param rawTarget service FQCN, simple class name, polyglot handler symbol, or operation name
     * @return canonical human-readable step name
     */
    public static String deriveStepName(String rawTarget) {
        Objects.requireNonNull(rawTarget, "rawTarget must not be null");
        String trimmed = rawTarget.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("Step target must not be blank");
        }
        String simple = trimmed;
        int slash = simple.lastIndexOf('/');
        if (slash >= 0 && slash < simple.length() - 1) {
            simple = simple.substring(slash + 1);
        }
        int dot = simple.lastIndexOf('.');
        if (dot >= 0 && dot < simple.length() - 1) {
            String tail = simple.substring(dot + 1);
            if (!tail.isEmpty() && Character.isUpperCase(tail.charAt(0))) {
                simple = tail;
            }
        }
        simple = stripKnownAffixes(simple);
        return formatWords(splitWords(simple), trimmed);
    }

    /**
     * Derives a canonical human-readable step name from a {@code <verb> <Type>} step when neither
     * {@code as "..."} nor an explicit {@code using <ServiceClass>} target is provided.
     *
     * <p>Examples:
     * <ul>
     *   <li>{@code validate} + {@code Order} -&gt; {@code "Validate Order"}</li>
     *   <li>{@code process} + {@code ApprovedPaymentStatus} -&gt; {@code "Approved Payment Status"}</li>
     *   <li>{@code finalize} + {@code RestaurantDecision} -&gt; {@code "Finalize Restaurant Decision"}</li>
     * </ul>
     *
     * @param verb authored step verb
     * @param inputTypeName simple or protocol canonical input type name
     * @return canonical human-readable step name
     */
    public static String deriveVerbTypeStepName(String verb, String inputTypeName) {
        Objects.requireNonNull(verb, "verb must not be null");
        Objects.requireNonNull(inputTypeName, "inputTypeName must not be null");
        String simpleType = extractSimpleTypeName(inputTypeName);
        if ("process".equalsIgnoreCase(verb.trim())) {
            return deriveStepName(simpleType);
        }
        String verbWords = deriveStepName(verb);
        String typeWords = deriveStepName(simpleType);
        if (verbWords.toLowerCase(Locale.ROOT).endsWith(typeWords.toLowerCase(Locale.ROOT))) {
            return verbWords;
        }
        return verbWords + " " + typeWords;
    }

    /**
     * Derives the conventional Java simple service class name for a {@code <verb> <Type>} step
     * following TPF's historical {@code Process<Verb><Type>Service} convention.
     *
     * <p>Examples:
     * <ul>
     *   <li>{@code validate} + {@code Order} -&gt; {@code ProcessValidateOrderService}</li>
     *   <li>{@code process} + {@code ApprovedPaymentStatus} -&gt; {@code ProcessApprovedPaymentStatusService}</li>
     *   <li>{@code finalize} + {@code RestaurantDecision} -&gt; {@code ProcessFinalizeRestaurantDecisionService}</li>
     * </ul>
     *
     * @param verb authored step verb
     * @param inputTypeName canonical input type name
     * @return conventional simple Java class name
     */
    public static String conventionalServiceClassName(String verb, String inputTypeName) {
        Objects.requireNonNull(verb, "verb must not be null");
        Objects.requireNonNull(inputTypeName, "inputTypeName must not be null");
        String simpleType = toPascalCase(extractSimpleTypeName(inputTypeName));
        return conventionalServiceClassName(toPascalCase(verb), simpleType, "process".equalsIgnoreCase(verb.trim()));
    }

    private static String conventionalServiceClassName(String pascalVerb, String simpleType, boolean isProcess) {
        if (isProcess) {
            return "Process" + simpleType + "Service";
        }
        if (pascalVerb.endsWith(simpleType)) {
            return "Process" + pascalVerb + "Service";
        }
        return "Process" + pascalVerb + simpleType + "Service";
    }

    /**
     * Derives the verb-only conventional Java simple service class name
     * ({@code Process<Verb>Service}), used when matching explicit Java imports.
     *
     * @param verb authored step verb
     * @return verb-only conventional simple Java class name
     */
    public static String verbOnlyServiceClassName(String verb) {
        Objects.requireNonNull(verb, "verb must not be null");
        return "Process" + toPascalCase(verb) + "Service";
    }

    /**
     * Returns candidate Java simple service class names for an authored {@code <verb> <InputType>}
     * step (with inferred {@code outputType}), ordered from most specific to most general.
     *
     * <p>Covers both historical TPF {@code Process<Verb><Type>Service} names and modern austere
     * names without {@code Process} prefix or {@code Service} suffix (e.g.
     * {@code NormalizeGraphQlResponseService}, {@code CreateRecordUnapprovedPaymentOutput},
     * {@code CreateRecord}).
     *
     * @param verb authored step verb
     * @param inputTypeName canonical input type name
     * @param outputTypeName canonical output type name
     * @return ordered deduplicated candidate simple class names
     */
    public static List<String> candidateServiceClassNames(String verb, String inputTypeName, String outputTypeName) {
        Objects.requireNonNull(verb, "verb must not be null");
        Objects.requireNonNull(inputTypeName, "inputTypeName must not be null");
        Objects.requireNonNull(outputTypeName, "outputTypeName must not be null");
        List<String> preferred = serviceCandidates(verb, inputTypeName, outputTypeName, TplNaming::toPascalCase);
        List<String> legacy = serviceCandidates(verb, inputTypeName, outputTypeName, TplNaming::legacyPascalCase);
        java.util.LinkedHashSet<String> candidates = new java.util.LinkedHashSet<>();
        for (int i = 0; i < preferred.size(); i++) {
            candidates.add(preferred.get(i));
            // Preserve binding specificity when the historical spelling differs at this rank.
            candidates.add(legacy.get(i));
        }
        return List.copyOf(candidates);
    }

    private static List<String> serviceCandidates(String verb, String inputTypeName, String outputTypeName,
                                                  UnaryOperator<String> pascalCase) {
        List<String> candidates = new ArrayList<>();
        String pascalVerb = pascalCase.apply(verb);
        String inSimple = pascalCase.apply(extractSimpleTypeName(inputTypeName));
        String outSimple = pascalCase.apply(extractSimpleTypeName(outputTypeName));
        boolean isProcess = "process".equalsIgnoreCase(verb.trim());
        candidates.add(conventionalServiceClassName(pascalVerb, inSimple, isProcess));
        if (!isProcess) {
            candidates.add(pascalVerb.endsWith(inSimple) ? pascalVerb + "Service" : pascalVerb + inSimple + "Service");
            candidates.add(pascalVerb.endsWith(inSimple) ? pascalVerb + "Step" : pascalVerb + inSimple + "Step");
            candidates.add(pascalVerb.endsWith(inSimple) ? pascalVerb : pascalVerb + inSimple);
        }
        candidates.add(conventionalServiceClassName(pascalVerb, outSimple, isProcess));
        if (!isProcess) {
            candidates.add(pascalVerb.endsWith(outSimple) ? pascalVerb + "Service" : pascalVerb + outSimple + "Service");
            candidates.add(pascalVerb.endsWith(outSimple) ? pascalVerb + "Step" : pascalVerb + outSimple + "Step");
            candidates.add(pascalVerb.endsWith(outSimple) ? pascalVerb : pascalVerb + outSimple);
        }
        candidates.add("Process" + pascalVerb + "Service");
        if (!isProcess) {
            candidates.add(pascalVerb + "Service");
            candidates.add(pascalVerb + "Step");
            candidates.add(pascalVerb);
        }
        return candidates;
    }

    /**
     * Derives a step name for a connector operation such as {@code github} + {@code observe.ci}.
     *
     * @param connectorName connector binding name
     * @param operationName connector operation name
     * @return canonical derived step name
     */
    public static String deriveOperationStepName(String connectorName, String operationName) {
        Objects.requireNonNull(connectorName, "connectorName must not be null");
        Objects.requireNonNull(operationName, "operationName must not be null");
        String combined = connectorName.trim() + " " + operationName.trim();
        if (combined.isBlank()) {
            throw new IllegalArgumentException("Connector and operation names must not be blank");
        }
        return formatWords(splitWords(combined), combined);
    }

    /**
     * Converts a camelCase, PascalCase, snake_case, or kebab-case identifier to PascalCase.
     *
     * @param raw identifier
     * @return PascalCase string
     */
    public static String toPascalCase(String raw) {
        return legacyPascalCase(raw.replaceAll("(?<=\\p{Nd})(?=\\p{Lu})", " "));
    }

    static String syntheticJoinRecordName(String stepName) {
        return legacyPascalCase(stepName) + "Record";
    }

    private static String legacyPascalCase(String raw) {
        List<String> words = splitWords(raw);
        if (words.isEmpty()) {
            return raw;
        }
        StringBuilder sb = new StringBuilder();
        for (String w : words) {
            sb.append(Character.toUpperCase(w.charAt(0)));
            if (w.length() > 1) {
                sb.append(w.substring(1));
            }
        }
        return sb.toString();
    }

    private static String extractSimpleTypeName(String rawType) {
        String s = rawType.trim();
        if (s.startsWith("<") && s.endsWith(">") && s.length() > 2) {
            s = s.substring(1, s.length() - 1);
        }
        int dot = s.lastIndexOf('.');
        return dot >= 0 && dot < s.length() - 1 ? s.substring(dot + 1) : s;
    }

    private static String formatWords(List<String> words, String fallback) {
        if (words.isEmpty()) {
            return fallback;
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < words.size(); i++) {
            if (i > 0) {
                out.append(' ');
            }
            String word = words.get(i);
            out.append(Character.toUpperCase(word.charAt(0)));
            if (word.length() > 1) {
                out.append(word.substring(1));
            }
        }
        return out.toString();
    }

    /**
     * Normalises a step name to a case-insensitive alphanumeric comparison token matching TPF's
     * aspect and branch-planner token normalisation.
     *
     * @param stepName canonical step name
     * @return normalised token
     */
    public static String normalizeStepToken(String stepName) {
        Objects.requireNonNull(stepName, "stepName must not be null");
        String trimmed = stepName.trim();
        if (trimmed.length() > "process".length()
            && trimmed.regionMatches(true, 0, "process", 0, "process".length())) {
            char next = trimmed.charAt("process".length());
            if (!Character.isLetterOrDigit(next) || Character.isUpperCase(next)) {
                trimmed = trimmed.substring("process".length());
            }
        }
        StringBuilder sb = new StringBuilder(trimmed.length());
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                sb.append(Character.toLowerCase(c));
            }
        }
        String token = sb.toString();
        boolean changed = true;
        while (changed) {
            changed = false;
            if (token.endsWith("service") && token.length() > "service".length()) {
                token = token.substring(0, token.length() - "service".length());
                changed = true;
            } else if (token.endsWith("reactive") && token.length() > "reactive".length()) {
                token = token.substring(0, token.length() - "reactive".length());
                changed = true;
            }
        }
        return token;
    }

    private static String stripKnownAffixes(String value) {
        String result = value;
        if (result.startsWith("Process") && result.length() > "Process".length()
            && Character.isUpperCase(result.charAt("Process".length()))) {
            result = result.substring("Process".length());
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            if (result.endsWith("Service") && result.length() > "Service".length()) {
                result = result.substring(0, result.length() - "Service".length());
                changed = true;
            } else if (result.endsWith("Step") && result.length() > "Step".length()) {
                result = result.substring(0, result.length() - "Step".length());
                changed = true;
            } else if (result.endsWith("Reactive") && result.length() > "Reactive".length()) {
                result = result.substring(0, result.length() - "Reactive".length());
                changed = true;
            }
        }
        return result;
    }

    private static List<String> splitWords(String input) {
        List<String> words = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (!Character.isLetterOrDigit(c)) {
                if (!current.isEmpty()) {
                    words.add(current.toString());
                    current.setLength(0);
                }
                continue;
            }
            if (!current.isEmpty()) {
                char prev = current.charAt(current.length() - 1);
                boolean lowerToUpper = Character.isLowerCase(prev) && Character.isUpperCase(c);
                boolean acronymBoundary = Character.isUpperCase(prev) && Character.isUpperCase(c)
                    && i + 1 < input.length() && Character.isLowerCase(input.charAt(i + 1));
                if (lowerToUpper || acronymBoundary) {
                    words.add(current.toString());
                    current.setLength(0);
                }
            }
            current.append(c);
        }
        if (!current.isEmpty()) {
            words.add(current.toString());
        }
        List<String> normalized = new ArrayList<>(words.size());
        for (String w : words) {
            boolean allUpper = w.length() > 1 && w.equals(w.toUpperCase(Locale.ROOT));
            normalized.add(allUpper ? w : w.toLowerCase(Locale.ROOT));
        }
        return normalized;
    }
}
