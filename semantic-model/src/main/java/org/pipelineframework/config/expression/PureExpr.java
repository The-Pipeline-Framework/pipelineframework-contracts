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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Total, deterministic, side-effect-free expression AST shared by inline {@code .tpl}
 * {@code .project}, {@code .route}, {@code .guard}, and inline {@code await} completion projectors
 * (ADR-0097).
 */
public sealed interface PureExpr permits
    PureExpr.VarRef,
    PureExpr.FieldAccess,
    PureExpr.StringLit,
    PureExpr.IntLit,
    PureExpr.DecimalLit,
    PureExpr.BoolLit,
    PureExpr.NullLit,
    PureExpr.AbsentLit,
    PureExpr.PresenceCheck,
    PureExpr.Coalesce,
    PureExpr.UnaryOp,
    PureExpr.BinaryOp,
    PureExpr.DecimalDivide,
    PureExpr.RecordConstruct,
    PureExpr.UnionConstruct,
    PureExpr.WrapperConstruct,
    PureExpr.WhenExpr,
    PureExpr.BuiltinCall {

    /**
     * Reference to an in-scope immutable parameter (for example {@code it}, {@code pending}, or {@code answer}).
     *
     * @param name non-blank variable name
     */
    record VarRef(String name) implements PureExpr {
        public VarRef {
            name = requireNonBlank(name, "name");
        }
    }

    /**
     * Named field projection on a record or wrapper value.
     *
     * @param target receiver expression
     * @param field non-blank field name
     */
    record FieldAccess(PureExpr target, String field) implements PureExpr {
        public FieldAccess {
            Objects.requireNonNull(target, "target must not be null");
            field = requireNonBlank(field, "field");
        }
    }

    /**
     * UTF-8 string literal.
     *
     * @param value literal text
     */
    record StringLit(String value) implements PureExpr {
        public StringLit {
            Objects.requireNonNull(value, "value must not be null");
        }
    }

    /**
     * Exact signed 64-bit integer literal.
     *
     * @param value exact integer value
     */
    record IntLit(long value) implements PureExpr {
    }

    /**
     * Exact arbitrary-precision decimal literal.
     *
     * @param value exact decimal value
     */
    record DecimalLit(BigDecimal value) implements PureExpr {
        public DecimalLit {
            Objects.requireNonNull(value, "value must not be null");
        }
    }

    /**
     * Boolean literal.
     *
     * @param value boolean truth value
     */
    record BoolLit(boolean value) implements PureExpr {
    }

    /**
     * Explicit JSON/canonical {@code null} literal for nullable fields.
     */
    record NullLit() implements PureExpr {
    }

    /**
     * Explicit tri-state {@code absent} literal for optional-presence fields (ADR-0016).
     */
    record AbsentLit() implements PureExpr {
    }

    /**
     * Tri-state presence/nullability inspection predicate (ADR-0016).
     */
    enum CheckKind {
        /** True only when a concrete non-null value is present. */
        PRESENT,
        /** True only when an optional field is absent. */
        ABSENT,
        /** True only when a nullable field is explicitly present with {@code null}. */
        IS_NULL
    }

    /**
     * Tri-state check expression ({@code present(x)}, {@code absent(x)}, {@code isNull(x)}).
     *
     * @param target inspected expression
     * @param kind tri-state predicate kind
     */
    record PresenceCheck(PureExpr target, CheckKind kind) implements PureExpr {
        public PresenceCheck {
            Objects.requireNonNull(target, "target must not be null");
            Objects.requireNonNull(kind, "kind must not be null");
        }
    }

    /**
     * Null/absence coalescing operator ({@code primary ?? fallback}).
     *
     * @param primary optional or nullable expression
     * @param fallback fallback evaluated when {@code primary} is absent or null
     */
    record Coalesce(PureExpr primary, PureExpr fallback) implements PureExpr {
        public Coalesce {
            Objects.requireNonNull(primary, "primary must not be null");
            Objects.requireNonNull(fallback, "fallback must not be null");
        }
    }

    /** Unary operators permitted in pure inline expressions. */
    enum UnaryOperator {
        NOT,
        NEGATE
    }

    /**
     * Unary prefix operation ({@code !x} or {@code -x}).
     *
     * @param op unary operator
     * @param operand operand expression
     */
    record UnaryOp(UnaryOperator op, PureExpr operand) implements PureExpr {
        public UnaryOp {
            Objects.requireNonNull(op, "op must not be null");
            Objects.requireNonNull(operand, "operand must not be null");
        }
    }

    /** Binary operators permitted in pure inline expressions. */
    enum BinaryOperator {
        EQ,
        NEQ,
        LT,
        LTE,
        GT,
        GTE,
        AND,
        OR,
        ADD,
        SUB,
        MUL
    }

    /**
     * Binary infix operation.
     *
     * @param op binary operator
     * @param left left-hand operand
     * @param right right-hand operand
     */
    record BinaryOp(BinaryOperator op, PureExpr left, PureExpr right) implements PureExpr {
        public BinaryOp {
            Objects.requireNonNull(op, "op must not be null");
            Objects.requireNonNull(left, "left must not be null");
            Objects.requireNonNull(right, "right must not be null");
        }
    }

    /**
     * Explicit-scale, explicit-rounding decimal division ({@code round(a / b, scale, HALF_UP)}).
     *
     * @param numerator dividend expression
     * @param denominator divisor expression
     * @param scale non-negative target decimal scale
     * @param roundingMode explicit rounding mode
     */
    record DecimalDivide(
        PureExpr numerator,
        PureExpr denominator,
        int scale,
        RoundingMode roundingMode
    ) implements PureExpr {
        public DecimalDivide {
            Objects.requireNonNull(numerator, "numerator must not be null");
            Objects.requireNonNull(denominator, "denominator must not be null");
            if (scale < 0) {
                throw new IllegalArgumentException("scale must be non-negative");
            }
            Objects.requireNonNull(roundingMode, "roundingMode must not be null");
            if (roundingMode == RoundingMode.UNNECESSARY) {
                throw new IllegalArgumentException("roundingMode must specify an explicit rounding rule");
            }
        }
    }

    /**
     * Canonical record construction expression ({@code TypeName { field = expr, ... }}).
     *
     * @param typeName canonical record type name
     * @param fields ordered field expressions
     */
    record RecordConstruct(String typeName, Map<String, PureExpr> fields) implements PureExpr {
        public RecordConstruct {
            typeName = requireNonBlank(typeName, "typeName");
            Objects.requireNonNull(fields, "fields must not be null");
            Map<String, PureExpr> copy = new LinkedHashMap<>();
            fields.forEach((key, value) -> copy.put(
                requireNonBlank(key, "field name"),
                Objects.requireNonNull(value, "field expression must not be null")));
            fields = Collections.unmodifiableMap(copy);
        }
    }

    /**
     * Canonical union variant construction expression.
     *
     * @param unionTypeName canonical union type name
     * @param discriminator declared variant discriminator
     * @param value variant payload expression
     */
    record UnionConstruct(String unionTypeName, String discriminator, PureExpr value) implements PureExpr {
        public UnionConstruct {
            unionTypeName = requireNonBlank(unionTypeName, "unionTypeName");
            discriminator = requireNonBlank(discriminator, "discriminator");
            Objects.requireNonNull(value, "value must not be null");
        }
    }

    /**
     * Canonical nominal wrapper construction expression ({@code WrapperType(expr)}).
     *
     * @param wrapperTypeName canonical wrapper type name
     * @param value wrapped inner expression
     */
    record WrapperConstruct(String wrapperTypeName, PureExpr value) implements PureExpr {
        public WrapperConstruct {
            wrapperTypeName = requireNonBlank(wrapperTypeName, "wrapperTypeName");
            Objects.requireNonNull(value, "value must not be null");
        }
    }

    /**
     * Conditional arm inside a total {@link WhenExpr}.
     *
     * @param condition boolean predicate
     * @param result branch result expression
     */
    record WhenBranch(PureExpr condition, PureExpr result) {
        public WhenBranch {
            Objects.requireNonNull(condition, "condition must not be null");
            Objects.requireNonNull(result, "result must not be null");
        }
    }

    /**
     * Total multi-branch conditional with a mandatory {@code otherwise} expression.
     *
     * @param branches ordered conditional arms
     * @param otherwise mandatory fallback expression
     */
    record WhenExpr(List<WhenBranch> branches, PureExpr otherwise) implements PureExpr {
        public WhenExpr {
            Objects.requireNonNull(branches, "branches must not be null");
            if (branches.isEmpty()) {
                throw new IllegalArgumentException("when expression requires at least one branch");
            }
            branches = List.copyOf(branches);
            Objects.requireNonNull(otherwise, "otherwise must not be null");
        }
    }

    /** Closed set of deterministic pure built-in functions permitted in inline expressions. */
    enum Builtin {
        LEN("len"),
        IS_EMPTY("isEmpty"),
        CONCAT("concat"),
        CONTAINS("contains"),
        TRIM("trim"),
        LOWER("lower"),
        UPPER("upper"),
        ABS("abs"),
        MIN("min"),
        MAX("max"),
        TO_STRING("toString");

        private final String symbol;

        Builtin(String symbol) {
            this.symbol = symbol;
        }

        /**
         * Returns the source-level function name.
         *
         * @return function symbol
         */
        public String symbol() {
            return symbol;
        }

        /**
         * Resolves a pure built-in function by source name.
         *
         * @param name source function identifier
         * @return matching built-in if present
         */
        public static java.util.Optional<Builtin> fromSymbol(String name) {
            if (name == null) {
                return java.util.Optional.empty();
            }
            for (Builtin b : values()) {
                if (b.symbol.equals(name)) {
                    return java.util.Optional.of(b);
                }
            }
            return java.util.Optional.empty();
        }
    }

    /**
     * Deterministic built-in function call.
     *
     * @param builtin pure built-in function
     * @param args argument expressions
     */
    record BuiltinCall(Builtin builtin, List<PureExpr> args) implements PureExpr {
        public BuiltinCall {
            Objects.requireNonNull(builtin, "builtin must not be null");
            Objects.requireNonNull(args, "args must not be null");
            args = List.copyOf(args);
        }
    }

    private static String requireNonBlank(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
        return value.trim();
    }
}
