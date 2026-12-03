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

/**
 * Canonical step-name derivation rules for {@code .tpl}, aligned with TPF's existing
 * {@code Process} prefix and {@code Service}/{@code Reactive} suffix normalisation policies.
 */
public final class TplNaming {

    private TplNaming() {
    }

    /**
     * Derives a stable canonical display name from a service class, handler symbol, or operation
     * target when an authored step omits {@code as "..."}.
     *
     * <p>For example:
     * <ul>
     *   <li>{@code org.example.ProcessValidateOrderRequestService} -&gt; {@code "Validate Order Request"}</li>
     *   <li>{@code ProcessCreatePendingApprovalReactiveService} -&gt; {@code "Create Pending Approval"}</li>
     *   <li>{@code scorePayment} -&gt; {@code "Score Payment"}</li>
     *   <li>{@code execute-approved-actions} -&gt; {@code "Execute Approved Actions"}</li>
     * </ul>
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
            // Keep operation names like observe.ci intact when lowercase; strip Java packages when PascalCase
            String tail = simple.substring(dot + 1);
            if (!tail.isEmpty() && Character.isUpperCase(tail.charAt(0))) {
                simple = tail;
            }
        }
        simple = stripKnownAffixes(simple);
        return formatWords(splitWords(simple), trimmed);
    }

    /**
     * Derives a step name for a connector operation such as {@code github} + {@code observe.ci}.
     * Preserves the connector name even when an operation segment begins with an uppercase letter.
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
        if (token.endsWith("service") && token.length() > "service".length()) {
            token = token.substring(0, token.length() - "service".length());
        }
        if (token.endsWith("reactive") && token.length() > "reactive".length()) {
            token = token.substring(0, token.length() - "reactive".length());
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
