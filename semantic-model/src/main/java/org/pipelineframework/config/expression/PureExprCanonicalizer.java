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

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

import org.pipelineframework.config.expression.PureExpr.*;

/**
 * Zero-dependency deterministic map serialization, deserialization, and SHA-256 fingerprinting for
 * {@link PureExpr}, {@link InlineStepContract}, and {@link InlineAwaitProjectorContract}.
 */
public final class PureExprCanonicalizer {

    private PureExprCanonicalizer() {
    }

    /**
     * Converts a {@link PureExpr} to an immutable canonical map representation suitable for
     * lowered v3 documents and {@code pipeline-contract.json}.
     *
     * @param expr expression node
     * @return canonical immutable map
     */
    public static Map<String, Object> toMap(PureExpr expr) {
        Objects.requireNonNull(expr, "expr must not be null");
        Map<String, Object> out = new LinkedHashMap<>();
        switch (expr) {
            case VarRef v -> {
                out.put("node", "var");
                out.put("name", v.name());
            }
            case FieldAccess f -> {
                out.put("node", "field");
                out.put("target", toMap(f.target()));
                out.put("field", f.field());
            }
            case StringLit s -> {
                out.put("node", "string");
                out.put("value", s.value());
            }
            case IntLit i -> {
                out.put("node", "int");
                out.put("value", i.value());
            }
            case DecimalLit d -> {
                out.put("node", "decimal");
                out.put("value", d.value().toPlainString());
            }
            case BoolLit b -> {
                out.put("node", "bool");
                out.put("value", b.value());
            }
            case NullLit ignored -> out.put("node", "null");
            case AbsentLit ignored -> out.put("node", "absent");
            case PresenceCheck p -> {
                out.put("node", "presence");
                out.put("kind", p.kind().name());
                out.put("target", toMap(p.target()));
            }
            case Coalesce c -> {
                out.put("node", "coalesce");
                out.put("primary", toMap(c.primary()));
                out.put("fallback", toMap(c.fallback()));
            }
            case UnaryOp u -> {
                out.put("node", "unary");
                out.put("op", u.op().name());
                out.put("operand", toMap(u.operand()));
            }
            case BinaryOp b -> {
                out.put("node", "binary");
                out.put("op", b.op().name());
                out.put("left", toMap(b.left()));
                out.put("right", toMap(b.right()));
            }
            case DecimalDivide div -> {
                out.put("node", "decimalDivide");
                out.put("numerator", toMap(div.numerator()));
                out.put("denominator", toMap(div.denominator()));
                out.put("scale", div.scale());
                out.put("roundingMode", div.roundingMode().name());
            }
            case RecordConstruct r -> {
                out.put("node", "record");
                out.put("typeName", r.typeName());
                Map<String, Object> fields = new LinkedHashMap<>();
                r.fields().forEach((name, val) -> fields.put(name, toMap(val)));
                out.put("fields", Collections.unmodifiableMap(fields));
            }
            case UnionConstruct u -> {
                out.put("node", "union");
                out.put("unionTypeName", u.unionTypeName());
                out.put("discriminator", u.discriminator());
                out.put("value", toMap(u.value()));
            }
            case WrapperConstruct w -> {
                out.put("node", "wrapper");
                out.put("wrapperTypeName", w.wrapperTypeName());
                out.put("value", toMap(w.value()));
            }
            case WhenExpr w -> {
                out.put("node", "when");
                List<Map<String, Object>> branches = new ArrayList<>(w.branches().size());
                for (WhenBranch branch : w.branches()) {
                    Map<String, Object> bMap = new LinkedHashMap<>();
                    bMap.put("condition", toMap(branch.condition()));
                    bMap.put("result", toMap(branch.result()));
                    branches.add(Collections.unmodifiableMap(bMap));
                }
                out.put("branches", List.copyOf(branches));
                out.put("otherwise", toMap(w.otherwise()));
            }
            case BuiltinCall c -> {
                out.put("node", "builtin");
                out.put("builtin", c.builtin().name());
                List<Map<String, Object>> args = c.args().stream().map(PureExprCanonicalizer::toMap).toList();
                out.put("args", args);
            }
        }
        return Collections.unmodifiableMap(out);
    }

    /**
     * Reconstructs a {@link PureExpr} from its canonical map representation.
     *
     * @param map canonical map produced by {@link #toMap(PureExpr)}
     * @return decoded expression AST
     */
    public static PureExpr fromMap(Map<?, ?> map) {
        Objects.requireNonNull(map, "expression map must not be null");
        String node = requireString(map, "node");
        return switch (node) {
            case "var" -> new VarRef(requireString(map, "name"));
            case "field" -> new FieldAccess(fromMap(requireMap(map, "target")), requireString(map, "field"));
            case "string" -> new StringLit(requireStringAllowEmpty(map, "value"));
            case "int" -> new IntLit(requireLong(map, "value"));
            case "decimal" -> new DecimalLit(new BigDecimal(requireString(map, "value")));
            case "bool" -> new BoolLit(requireBoolean(map, "value"));
            case "null" -> new NullLit();
            case "absent" -> new AbsentLit();
            case "presence" -> new PresenceCheck(
                fromMap(requireMap(map, "target")),
                CheckKind.valueOf(requireString(map, "kind")));
            case "coalesce" -> new Coalesce(
                fromMap(requireMap(map, "primary")),
                fromMap(requireMap(map, "fallback")));
            case "unary" -> new UnaryOp(
                UnaryOperator.valueOf(requireString(map, "op")),
                fromMap(requireMap(map, "operand")));
            case "binary" -> new BinaryOp(
                BinaryOperator.valueOf(requireString(map, "op")),
                fromMap(requireMap(map, "left")),
                fromMap(requireMap(map, "right")));
            case "decimalDivide" -> {
                long rawScale = requireLong(map, "scale");
                int scale;
                try {
                    scale = Math.toIntExact(rawScale);
                } catch (ArithmeticException overflow) {
                    throw new IllegalArgumentException("decimalDivide scale out of 32-bit int range: " + rawScale, overflow);
                }
                yield new DecimalDivide(
                    fromMap(requireMap(map, "numerator")),
                    fromMap(requireMap(map, "denominator")),
                    scale,
                    RoundingMode.valueOf(requireString(map, "roundingMode")));
            }
            case "record" -> {
                Map<?, ?> rawFields = requireMap(map, "fields");
                Map<String, PureExpr> fields = new LinkedHashMap<>();
                for (Map.Entry<?, ?> entry : rawFields.entrySet()) {
                    String k = String.valueOf(entry.getKey());
                    if (!(entry.getValue() instanceof Map<?, ?> fieldExpr)) {
                        throw new IllegalArgumentException("Record field '" + k + "' expression must be a map");
                    }
                    fields.put(k, fromMap(fieldExpr));
                }
                yield new RecordConstruct(requireString(map, "typeName"), fields);
            }
            case "union" -> new UnionConstruct(
                requireString(map, "unionTypeName"),
                requireString(map, "discriminator"),
                fromMap(requireMap(map, "value")));
            case "wrapper" -> new WrapperConstruct(
                requireString(map, "wrapperTypeName"),
                fromMap(requireMap(map, "value")));
            case "when" -> {
                Object rawBranches = map.get("branches");
                if (!(rawBranches instanceof List<?> list) || list.isEmpty()) {
                    throw new IllegalArgumentException("when expression requires a non-empty branches list");
                }
                List<WhenBranch> branches = new ArrayList<>(list.size());
                for (Object item : list) {
                    if (!(item instanceof Map<?, ?> bMap)) {
                        throw new IllegalArgumentException("when branch must be a map");
                    }
                    branches.add(new WhenBranch(
                        fromMap(requireMap(bMap, "condition")),
                        fromMap(requireMap(bMap, "result"))));
                }
                yield new WhenExpr(branches, fromMap(requireMap(map, "otherwise")));
            }
            case "builtin" -> {
                Builtin builtin = Builtin.valueOf(requireString(map, "builtin"));
                Object rawArgs = map.get("args");
                if (!(rawArgs instanceof List<?> list)) {
                    throw new IllegalArgumentException("builtin args must be a list");
                }
                List<PureExpr> args = new ArrayList<>(list.size());
                for (Object item : list) {
                    if (!(item instanceof Map<?, ?> aMap)) {
                        throw new IllegalArgumentException("builtin argument must be a map");
                    }
                    args.add(fromMap(aMap));
                }
                yield new BuiltinCall(builtin, args);
            }
            default -> throw new IllegalArgumentException("Unsupported PureExpr node '" + node + "'");
        };
    }

    /**
     * Converts an {@link InlineStepContract} to an immutable canonical map.
     *
     * @param contract inline step contract
     * @return canonical map including {@code canonicalFingerprint}
     */
    public static Map<String, Object> toMap(InlineStepContract contract) {
        Objects.requireNonNull(contract, "contract must not be null");
        Map<String, Object> out = new LinkedHashMap<>(stepBodyMap(
            contract.kind(),
            contract.inputParam(),
            contract.inputTypeName(),
            contract.outputTypeName(),
            contract.body(),
            contract.rejectSpec()));
        out.put("canonicalFingerprint", contract.canonicalFingerprint());
        return Collections.unmodifiableMap(out);
    }

    /**
     * Reconstructs an {@link InlineStepContract} from its canonical map representation.
     *
     * @param map canonical step expression map
     * @return decoded contract
     */
    public static InlineStepContract fromStepMap(Map<?, ?> map) {
        Objects.requireNonNull(map, "inline step map must not be null");
        InlineStepKind kind = InlineStepKind.valueOf(requireString(map, "kind"));
        String inputParam = requireString(map, "inputParam");
        String inputTypeName = requireString(map, "inputTypeName");
        String outputTypeName = requireString(map, "outputTypeName");
        PureExpr body = fromMap(requireMap(map, "body"));
        Optional<InlineRejectSpec> rejectSpec = Optional.empty();
        if (map.containsKey("reject") && map.get("reject") != null) {
            Object rawReject = map.get("reject");
            if (!(rawReject instanceof Map<?, ?> rejectMap)) {
                throw new IllegalArgumentException("Inline expression 'reject' must be a map");
            }
            rejectSpec = Optional.of(new InlineRejectSpec(
                requireString(rejectMap, "code"),
                fromMap(requireMap(rejectMap, "reason"))));
        }
        String computed = fingerprintStep(kind, inputParam, inputTypeName, outputTypeName, body, rejectSpec);
        if (map.containsKey("canonicalFingerprint") && map.get("canonicalFingerprint") != null) {
            Object supplied = map.get("canonicalFingerprint");
            if (!(supplied instanceof String s) || s.isBlank()) {
                throw new IllegalArgumentException("Inline expression 'canonicalFingerprint' must be a non-blank string");
            }
            if (!s.equals(computed)) {
                throw new IllegalArgumentException(
                    "Inline expression fingerprint mismatch: expected " + computed + " but found " + s);
            }
        }
        return new InlineStepContract(kind, inputParam, inputTypeName, outputTypeName, body, rejectSpec, computed);
    }

    /**
     * Converts an {@link InlineAwaitProjectorContract} to an immutable canonical map.
     *
     * @param contract inline await projector contract
     * @return canonical map including {@code canonicalFingerprint}
     */
    public static Map<String, Object> toMap(InlineAwaitProjectorContract contract) {
        Objects.requireNonNull(contract, "contract must not be null");
        Map<String, Object> out = new LinkedHashMap<>(projectorBodyMap(
            contract.pendingParam(),
            contract.answerParam(),
            contract.pendingTypeName(),
            contract.answerTypeName(),
            contract.outputTypeName(),
            contract.body()));
        out.put("canonicalFingerprint", contract.canonicalFingerprint());
        return Collections.unmodifiableMap(out);
    }

    /**
     * Reconstructs an {@link InlineAwaitProjectorContract} from its canonical map representation.
     *
     * @param map canonical projector map
     * @return decoded contract
     */
    public static InlineAwaitProjectorContract fromProjectorMap(Map<?, ?> map) {
        Objects.requireNonNull(map, "inline projector map must not be null");
        String pendingParam = requireString(map, "pendingParam");
        String answerParam = requireString(map, "answerParam");
        String pendingTypeName = requireString(map, "pendingTypeName");
        String answerTypeName = requireString(map, "answerTypeName");
        String outputTypeName = requireString(map, "outputTypeName");
        PureExpr body = fromMap(requireMap(map, "body"));
        String computed = fingerprintProjector(
            pendingParam, answerParam, pendingTypeName, answerTypeName, outputTypeName, body);
        if (map.containsKey("canonicalFingerprint") && map.get("canonicalFingerprint") != null) {
            Object supplied = map.get("canonicalFingerprint");
            if (!(supplied instanceof String s) || s.isBlank()) {
                throw new IllegalArgumentException("Inline await projector 'canonicalFingerprint' must be a non-blank string");
            }
            if (!s.equals(computed)) {
                throw new IllegalArgumentException(
                    "Inline await projector fingerprint mismatch: expected " + computed + " but found " + s);
            }
        }
        return new InlineAwaitProjectorContract(
            pendingParam, answerParam, pendingTypeName, answerTypeName, outputTypeName, body, computed);
    }

    static String fingerprintStep(
        InlineStepKind kind,
        String inputParam,
        String inputTypeName,
        String outputTypeName,
        PureExpr body,
        Optional<InlineRejectSpec> rejectSpec
    ) {
        return sha256Prefixed(canonicalJson(stepBodyMap(kind, inputParam, inputTypeName, outputTypeName, body, rejectSpec)));
    }

    static String fingerprintProjector(
        String pendingParam,
        String answerParam,
        String pendingTypeName,
        String answerTypeName,
        String outputTypeName,
        PureExpr body
    ) {
        return sha256Prefixed(canonicalJson(projectorBodyMap(
            pendingParam, answerParam, pendingTypeName, answerTypeName, outputTypeName, body)));
    }

    /**
     * Computes a deterministic {@code sha256:<hex>} fingerprint of an arbitrary canonical config value.
     *
     * @param value canonical value (map, list, string, number, boolean, or null)
     * @return prefixed SHA-256 hex digest
     */
    public static String fingerprintValue(Object value) {
        return sha256Prefixed(canonicalJson(value));
    }

    /**
     * Renders a canonical JSON string with sorted map keys and no unnecessary whitespace.
     *
     * @param value value to serialize
     * @return deterministic JSON text
     */
    public static String canonicalJson(Object value) {
        StringBuilder sb = new StringBuilder();
        appendJson(sb, value);
        return sb.toString();
    }

    private static Map<String, Object> stepBodyMap(
        InlineStepKind kind,
        String inputParam,
        String inputTypeName,
        String outputTypeName,
        PureExpr body,
        Optional<InlineRejectSpec> rejectSpec
    ) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("kind", kind.name());
        map.put("inputParam", inputParam);
        map.put("inputTypeName", inputTypeName);
        map.put("outputTypeName", outputTypeName);
        map.put("body", toMap(body));
        rejectSpec.ifPresent(spec -> {
            Map<String, Object> reject = new LinkedHashMap<>();
            reject.put("code", spec.code());
            reject.put("reason", toMap(spec.reason()));
            map.put("reject", Collections.unmodifiableMap(reject));
        });
        return Collections.unmodifiableMap(map);
    }

    private static Map<String, Object> projectorBodyMap(
        String pendingParam,
        String answerParam,
        String pendingTypeName,
        String answerTypeName,
        String outputTypeName,
        PureExpr body
    ) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("pendingParam", pendingParam);
        map.put("answerParam", answerParam);
        map.put("pendingTypeName", pendingTypeName);
        map.put("answerTypeName", answerTypeName);
        map.put("outputTypeName", outputTypeName);
        map.put("body", toMap(body));
        return Collections.unmodifiableMap(map);
    }

    private static void appendJson(StringBuilder sb, Object value) {
        if (value == null) {
            sb.append("null");
            return;
        }
        if (value instanceof String s) {
            appendJsonString(sb, s);
            return;
        }
        if (value instanceof Boolean b) {
            sb.append(b ? "true" : "false");
            return;
        }
        if (value instanceof BigDecimal bd) {
            sb.append(bd.toPlainString());
            return;
        }
        if (value instanceof Double d) {
            if (!Double.isFinite(d)) {
                throw new IllegalArgumentException("Non-finite floating-point value is not valid in canonical JSON: " + d);
            }
            sb.append(d);
            return;
        }
        if (value instanceof Float f) {
            if (!Float.isFinite(f)) {
                throw new IllegalArgumentException("Non-finite floating-point value is not valid in canonical JSON: " + f);
            }
            sb.append(f);
            return;
        }
        if (value instanceof Number n) {
            sb.append(n);
            return;
        }
        if (value instanceof Map<?, ?> map) {
            TreeMap<String, Object> sorted = new TreeMap<>();
            map.forEach((k, v) -> sorted.put(String.valueOf(k), v));
            sb.append('{');
            boolean first = true;
            for (Map.Entry<String, Object> entry : sorted.entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                appendJsonString(sb, entry.getKey());
                sb.append(':');
                appendJson(sb, entry.getValue());
            }
            sb.append('}');
            return;
        }
        if (value instanceof Iterable<?> iterable) {
            sb.append('[');
            boolean first = true;
            for (Object item : iterable) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                appendJson(sb, item);
            }
            sb.append(']');
            return;
        }
        appendJsonString(sb, String.valueOf(value));
    }

    private static void appendJsonString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (Character.isHighSurrogate(c)) {
                        if (i + 1 >= s.length() || !Character.isLowSurrogate(s.charAt(i + 1))) {
                            throw new IllegalArgumentException(
                                "Unpaired high surrogate U+" + Integer.toHexString(c).toUpperCase(java.util.Locale.ROOT)
                                    + " is not valid in canonical UTF-8 JSON");
                        }
                        sb.append(c).append(s.charAt(++i));
                    } else if (Character.isLowSurrogate(c)) {
                        throw new IllegalArgumentException(
                            "Unpaired low surrogate U+" + Integer.toHexString(c).toUpperCase(java.util.Locale.ROOT)
                                + " is not valid in canonical UTF-8 JSON");
                    } else if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    private static String sha256Prefixed(String content) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(content.getBytes(StandardCharsets.UTF_8));
            return "sha256:" + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 algorithm is unavailable", failure);
        }
    }

    private static String requireString(Map<?, ?> map, String key) {
        Object val = map.get(key);
        if (!(val instanceof String s) || s.isBlank()) {
            throw new IllegalArgumentException("Missing or blank string property '" + key + "'");
        }
        return s.trim();
    }

    private static String requireStringAllowEmpty(Map<?, ?> map, String key) {
        Object val = map.get(key);
        if (!(val instanceof String s)) {
            throw new IllegalArgumentException("Missing string property '" + key + "'");
        }
        return s;
    }

    private static Map<?, ?> requireMap(Map<?, ?> map, String key) {
        Object val = map.get(key);
        if (!(val instanceof Map<?, ?> m)) {
            throw new IllegalArgumentException("Missing or non-map property '" + key + "'");
        }
        return m;
    }

    private static long requireLong(Map<?, ?> map, String key) {
        Object val = map.get(key);
        if (val instanceof Byte || val instanceof Short || val instanceof Integer || val instanceof Long) {
            return ((Number) val).longValue();
        }
        if (val instanceof java.math.BigInteger bi) {
            try {
                return bi.longValueExact();
            } catch (ArithmeticException overflow) {
                throw new IllegalArgumentException("Integer property '" + key + "' out of 64-bit signed range: " + bi, overflow);
            }
        }
        if (val instanceof BigDecimal bd) {
            try {
                return bd.longValueExact();
            } catch (ArithmeticException err) {
                throw new IllegalArgumentException(
                    "Property '" + key + "' must be an exact 64-bit integer, got: " + bd.toPlainString(), err);
            }
        }
        if (val instanceof Double d) {
            if (!Double.isFinite(d)) {
                throw new IllegalArgumentException("Property '" + key + "' must be a finite integer, got: " + d);
            }
            try {
                return BigDecimal.valueOf(d).longValueExact();
            } catch (ArithmeticException err) {
                throw new IllegalArgumentException("Property '" + key + "' must be an exact 64-bit integer, got: " + d, err);
            }
        }
        if (val instanceof Float f) {
            if (!Float.isFinite(f)) {
                throw new IllegalArgumentException("Property '" + key + "' must be a finite integer, got: " + f);
            }
            try {
                return BigDecimal.valueOf(f.doubleValue()).longValueExact();
            } catch (ArithmeticException err) {
                throw new IllegalArgumentException("Property '" + key + "' must be an exact 64-bit integer, got: " + f, err);
            }
        }
        if (val instanceof String s) {
            return Long.parseLong(s.trim());
        }
        throw new IllegalArgumentException("Missing or non-integer property '" + key + "'");
    }

    private static boolean requireBoolean(Map<?, ?> map, String key) {
        Object val = map.get(key);
        if (val instanceof Boolean b) {
            return b;
        }
        throw new IllegalArgumentException("Missing or non-boolean property '" + key + "'");
    }
}
