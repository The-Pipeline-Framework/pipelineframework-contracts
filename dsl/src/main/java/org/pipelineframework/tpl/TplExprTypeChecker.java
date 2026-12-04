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

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.pipelineframework.config.expression.PureExpr;
import org.pipelineframework.config.expression.PureExpr.*;
import org.pipelineframework.config.source.SourceSpan;
import org.pipelineframework.tpl.TplAst.*;

/**
 * Static type checker, ADR-0016 tri-state presence verifier (OB-4), and precision/purity verifier
 * (OB-5) that validates {@link ExprAst} trees and lowers them to canonical {@link PureExpr}.
 */
final class TplExprTypeChecker {

    private static final String NULL_SENTINEL = "$null";
    private static final String ABSENT_SENTINEL = "$absent";
    private static final Set<String> INT_TYPES = Set.of("int32", "int64");
    private static final Set<String> FLOAT_TYPES = Set.of("float32", "float64");
    private static final Set<String> NUMERIC_TYPES = Set.of("int32", "int64", "decimal", "float32", "float64");

    record ResolvedType(String baseType, boolean repeated, boolean optionalPresence, boolean nullable) {
        static ResolvedType required(String baseType) {
            return new ResolvedType(baseType, false, false, false);
        }

        boolean isNullLiteral() {
            return NULL_SENTINEL.equals(baseType);
        }

        boolean isAbsentLiteral() {
            return ABSENT_SENTINEL.equals(baseType);
        }

        boolean mayBeAbsentOrNull() {
            return optionalPresence || nullable || isNullLiteral() || isAbsentLiteral();
        }
    }

    record TypedExpr(PureExpr expr, ResolvedType type) {
    }

    private final Map<String, TypeDecl> typesByName;

    TplExprTypeChecker(Map<String, TypeDecl> typesByName) {
        this.typesByName = Objects.requireNonNull(typesByName, "typesByName must not be null");
    }

    TypedExpr check(ExprAst ast, Map<String, String> env, Optional<String> expectedType) {
        Map<String, ResolvedType> resolvedEnv = new LinkedHashMap<>();
        env.forEach((k, v) -> resolvedEnv.put(k, ResolvedType.required(resolveAlias(v))));
        Optional<ResolvedType> expected = expectedType.map(t -> ResolvedType.required(resolveAlias(t)));
        return checkExpr(ast, resolvedEnv, Set.of(), expected);
    }

    PureExpr checkRoute(
        String targetTypeName,
        List<RouteBranch> branches,
        ExprAst otherwise,
        Map<String, String> env,
        SourceSpan span
    ) {
        String resolvedTarget = resolveAlias(targetTypeName);
        Map<String, ResolvedType> resolvedEnv = new LinkedHashMap<>();
        env.forEach((k, v) -> resolvedEnv.put(k, ResolvedType.required(resolveAlias(v))));
        WhenExprAst syntheticWhen = new WhenExprAst(branches, otherwise, span);
        TypedExpr result = checkWhen(syntheticWhen, resolvedEnv, Set.of(), Optional.of(ResolvedType.required(resolvedTarget)));
        requireConcrete(result.type(), span, "route result");
        if (result.type().repeated()) {
            throw new TplDiagnosticException(span,
                "route must produce a single non-repeated '" + resolvedTarget + "' value");
        }
        validateAssignableBase(result.type(), ResolvedType.required(resolvedTarget), span, "route result");
        return result.expr();
    }

    private TypedExpr checkExpr(
        ExprAst ast,
        Map<String, ResolvedType> env,
        Set<String> narrowedPaths,
        Optional<ResolvedType> expected
    ) {
        return switch (ast) {
            case VarExpr v -> checkVar(v, env, narrowedPaths);
            case FieldExpr f -> checkField(f, env, narrowedPaths);
            case StringExpr s -> new TypedExpr(new StringLit(s.value()), ResolvedType.required("string"));
            case IntExpr i -> {
                String scalar = expected.map(ResolvedType::baseType)
                    .filter(t -> "int32".equals(t) || "int64".equals(t))
                    .orElse("int64");
                if ("int32".equals(scalar) && (i.value() < Integer.MIN_VALUE || i.value() > Integer.MAX_VALUE)) {
                    throw new TplDiagnosticException(i.span(),
                        "Integer literal " + i.value() + " is out of signed 32-bit int32 range");
                }
                yield new TypedExpr(new IntLit(i.value()), ResolvedType.required(scalar));
            }
            case DecimalExpr d -> new TypedExpr(new DecimalLit(new BigDecimal(d.value())), ResolvedType.required("decimal"));
            case BoolExpr b -> new TypedExpr(new BoolLit(b.value()), ResolvedType.required("bool"));
            case NullExpr ignored -> new TypedExpr(new NullLit(), new ResolvedType(NULL_SENTINEL, false, false, true));
            case AbsentExpr ignored -> new TypedExpr(new AbsentLit(), new ResolvedType(ABSENT_SENTINEL, false, true, false));
            case CoalesceExpr c -> checkCoalesce(c, env, narrowedPaths, expected);
            case UnaryExpr u -> checkUnary(u, env, narrowedPaths);
            case BinaryExpr b -> checkBinary(b, env, narrowedPaths);
            case CallExpr c -> checkCall(c, env, narrowedPaths, expected);
            case RecordExpr r -> checkRecordExpr(r, env, narrowedPaths, expected);
            case VariantExpr v -> checkVariantExpr(v, env, narrowedPaths, expected);
            case WhenExprAst w -> checkWhen(w, env, narrowedPaths, expected);
        };
    }

    private TypedExpr checkVar(VarExpr v, Map<String, ResolvedType> env, Set<String> narrowedPaths) {
        ResolvedType type = env.get(v.name());
        if (type == null) {
            throw new TplDiagnosticException(v.span(),
                "Unknown variable '" + v.name() + "' in pure expression (in scope: " + String.join(", ", env.keySet()) + ")");
        }
        return new TypedExpr(new VarRef(v.name()), type);
    }

    private TypedExpr checkField(FieldExpr f, Map<String, ResolvedType> env, Set<String> narrowedPaths) {
        TypedExpr target = checkExpr(f.target(), env, narrowedPaths, Optional.empty());
        Optional<String> targetPath = extractPath(f.target());
        boolean targetNarrowed = targetPath.isPresent() && narrowedPaths.contains(targetPath.orElseThrow());
        if (target.type().mayBeAbsentOrNull() && !targetNarrowed) {
            throw new TplDiagnosticException(f.span(),
                "Cannot dereference field '." + f.field()
                    + "' on optional or nullable expression without narrowing via '??' or 'present(...)'");
        }
        if (target.type().repeated()) {
            throw new TplDiagnosticException(f.span(),
                "Cannot dereference field '." + f.field() + "' on repeated list value");
        }
        String targetTypeName = resolveAlias(target.type().baseType());
        TypeDecl decl = typesByName.get(targetTypeName);
        if (decl instanceof WrapDecl wrap && "value".equals(f.field())) {
            String wrappedBase = resolveAlias(renderTypeRefName(wrap.wrappedType()));
            return new TypedExpr(new FieldAccess(target.expr(), "value"), ResolvedType.required(wrappedBase));
        }
        if (!(decl instanceof RecordDecl record)) {
            throw new TplDiagnosticException(f.span(),
                "Cannot access field '." + f.field() + "' on non-record type '" + targetTypeName + "'");
        }
        FieldDecl found = null;
        for (FieldDecl field : record.fields()) {
            if (field.name().equals(f.field())) {
                found = field;
                break;
            }
        }
        if (found == null) {
            throw new TplDiagnosticException(f.span(),
                "Record '" + record.name() + "' has no field '" + f.field() + "'");
        }
        String fieldBase = resolveAlias(renderTypeRefName(found.type()));
        Optional<String> fullPath = extractPath(f);
        boolean fieldNarrowed = fullPath.isPresent() && narrowedPaths.contains(fullPath.orElseThrow());
        boolean opt = !fieldNarrowed && found.optionalPresence();
        boolean nul = !fieldNarrowed && found.type().nullable();
        return new TypedExpr(
            new FieldAccess(target.expr(), f.field()),
            new ResolvedType(fieldBase, found.type().repeated(), opt, nul));
    }

    private TypedExpr checkCoalesce(
        CoalesceExpr c,
        Map<String, ResolvedType> env,
        Set<String> narrowedPaths,
        Optional<ResolvedType> expected
    ) {
        TypedExpr primary = checkExpr(c.primary(), env, narrowedPaths, expected);
        Optional<ResolvedType> fallbackExpected = primary.type().isNullLiteral() || primary.type().isAbsentLiteral()
            ? expected
            : Optional.of(new ResolvedType(primary.type().baseType(), primary.type().repeated(), false, false));
        TypedExpr fallback = checkExpr(c.fallback(), env, narrowedPaths, fallbackExpected);

        if (primary.type().isNullLiteral() || primary.type().isAbsentLiteral()) {
            return new TypedExpr(new Coalesce(primary.expr(), fallback.expr()), fallback.type());
        }
        String unifiedBase = unifyCompatibleBase(primary.type(), fallback.type(), c.span(), "coalesce '??'");
        if (primary.type().repeated() != fallback.type().repeated()) {
            throw new TplDiagnosticException(c.span(), "Cannot coalesce repeated list with scalar/record value");
        }
        // When primary cannot be null or absent, fallback cannot run; preserve primary's required non-null presence.
        boolean resultOpt = primary.type().mayBeAbsentOrNull() && fallback.type().optionalPresence();
        boolean resultNull = primary.type().mayBeAbsentOrNull() && fallback.type().nullable();
        return new TypedExpr(
            new Coalesce(primary.expr(), fallback.expr()),
            new ResolvedType(unifiedBase, primary.type().repeated(), resultOpt, resultNull));
    }

    private TypedExpr checkUnary(UnaryExpr u, Map<String, ResolvedType> env, Set<String> narrowedPaths) {
        TypedExpr operand = checkExpr(u.operand(), env, narrowedPaths, Optional.empty());
        requireConcrete(operand.type(), u.span(), "unary '" + u.op() + "'");
        if (operand.type().repeated()) {
            throw new TplDiagnosticException(u.span(),
                "Unary '" + u.op() + "' cannot operate on a repeated list");
        }
        return switch (u.op()) {
            case "!" -> {
                if (!"bool".equals(operand.type().baseType())) {
                    throw new TplDiagnosticException(u.span(),
                        "Logical '!' requires a bool operand, got '" + operand.type().baseType() + "'");
                }
                yield new TypedExpr(new UnaryOp(UnaryOperator.NOT, operand.expr()), ResolvedType.required("bool"));
            }
            case "-" -> {
                if (!NUMERIC_TYPES.contains(operand.type().baseType())) {
                    throw new TplDiagnosticException(u.span(),
                        "Unary '-' requires a numeric operand, got '" + operand.type().baseType() + "'");
                }
                yield new TypedExpr(new UnaryOp(UnaryOperator.NEGATE, operand.expr()), operand.type());
            }
            default -> throw new TplDiagnosticException(u.span(), "Unsupported unary operator '" + u.op() + "'");
        };
    }

    private TypedExpr checkBinary(BinaryExpr b, Map<String, ResolvedType> env, Set<String> narrowedPaths) {
        if ("/".equals(b.op())) {
            throw new TplDiagnosticException(b.span(),
                "Raw division '/' is prohibited in pure expressions to avoid silent precision loss; "
                    + "use round(a / b, <scale>, HALF_UP|HALF_EVEN|...)");
        }
        if ("&&".equals(b.op())) {
            TypedExpr left = checkExpr(b.left(), env, narrowedPaths, Optional.of(ResolvedType.required("bool")));
            requireBool(left.type(), b.left().span(), "'&&'");
            Set<String> rhsNarrowed = new LinkedHashSet<>(narrowedPaths);
            collectPositivePresenceNarrowings(b.left(), rhsNarrowed);
            TypedExpr right = checkExpr(b.right(), env, rhsNarrowed, Optional.of(ResolvedType.required("bool")));
            requireBool(right.type(), b.right().span(), "'&&'");
            return new TypedExpr(new BinaryOp(BinaryOperator.AND, left.expr(), right.expr()), ResolvedType.required("bool"));
        }
        if ("||".equals(b.op())) {
            TypedExpr left = checkExpr(b.left(), env, narrowedPaths, Optional.of(ResolvedType.required("bool")));
            requireBool(left.type(), b.left().span(), "'||'");
            TypedExpr right = checkExpr(b.right(), env, narrowedPaths, Optional.of(ResolvedType.required("bool")));
            requireBool(right.type(), b.right().span(), "'||'");
            return new TypedExpr(new BinaryOp(BinaryOperator.OR, left.expr(), right.expr()), ResolvedType.required("bool"));
        }

        TypedExpr left = checkExpr(b.left(), env, narrowedPaths, Optional.empty());
        TypedExpr right = checkExpr(b.right(), env, narrowedPaths, Optional.empty());
        requireConcrete(left.type(), b.left().span(), "operator '" + b.op() + "'");
        requireConcrete(right.type(), b.right().span(), "operator '" + b.op() + "'");

        return switch (b.op()) {
            case "==", "!=" -> {
                if (left.type().repeated() != right.type().repeated()) {
                    throw new TplDiagnosticException(b.span(),
                        "Cannot compare repeated list with scalar/record value using '" + b.op() + "'");
                }
                unifyCompatibleBase(left.type(), right.type(), b.span(), "'" + b.op() + "'");
                BinaryOperator op = "==".equals(b.op()) ? BinaryOperator.EQ : BinaryOperator.NEQ;
                yield new TypedExpr(new BinaryOp(op, left.expr(), right.expr()), ResolvedType.required("bool"));
            }
            case "<", "<=", ">", ">=" -> {
                if (left.type().repeated() || right.type().repeated()) {
                    throw new TplDiagnosticException(b.span(),
                        "Ordering operator '" + b.op() + "' requires scalar operands, not repeated lists");
                }
                String lt = left.type().baseType();
                if (!NUMERIC_TYPES.contains(lt) && !"string".equals(lt)) {
                    throw new TplDiagnosticException(b.span(),
                        "Ordering operator '" + b.op() + "' requires numeric or string operands, got '" + lt + "'");
                }
                unifyCompatibleBase(left.type(), right.type(), b.span(), "'" + b.op() + "'");
                BinaryOperator op = switch (b.op()) {
                    case "<" -> BinaryOperator.LT;
                    case "<=" -> BinaryOperator.LTE;
                    case ">" -> BinaryOperator.GT;
                    default -> BinaryOperator.GTE;
                };
                yield new TypedExpr(new BinaryOp(op, left.expr(), right.expr()), ResolvedType.required("bool"));
            }
            case "+", "-", "*" -> {
                String resultType = unifyNumericArithmetic(left.type(), right.type(), b.span(), "'" + b.op() + "'");
                BinaryOperator op = switch (b.op()) {
                    case "+" -> BinaryOperator.ADD;
                    case "-" -> BinaryOperator.SUB;
                    default -> BinaryOperator.MUL;
                };
                yield new TypedExpr(new BinaryOp(op, left.expr(), right.expr()), ResolvedType.required(resultType));
            }
            default -> throw new TplDiagnosticException(b.span(), "Unsupported binary operator '" + b.op() + "'");
        };
    }

    private TypedExpr checkCall(
        CallExpr c,
        Map<String, ResolvedType> env,
        Set<String> narrowedPaths,
        Optional<ResolvedType> expected
    ) {
        String fn = c.callee();
        if ("present".equals(fn) || "absent".equals(fn) || "isNull".equals(fn)) {
            if (c.args().size() != 1) {
                throw new TplDiagnosticException(c.span(), fn + "(...) requires exactly 1 argument");
            }
            TypedExpr arg = checkExpr(c.args().get(0), env, narrowedPaths, Optional.empty());
            CheckKind kind = switch (fn) {
                case "present" -> CheckKind.PRESENT;
                case "absent" -> CheckKind.ABSENT;
                default -> CheckKind.IS_NULL;
            };
            return new TypedExpr(new PresenceCheck(arg.expr(), kind), ResolvedType.required("bool"));
        }
        if ("round".equals(fn)) {
            return checkDecimalDivide(c, env, narrowedPaths);
        }
        Optional<Builtin> builtinOpt = Builtin.fromSymbol(fn);
        if (builtinOpt.isPresent()) {
            return checkBuiltinCall(builtinOpt.orElseThrow(), c, env, narrowedPaths);
        }
        TypeDecl maybeWrap = typesByName.get(resolveAlias(fn));
        if (maybeWrap instanceof WrapDecl wrap) {
            if (c.args().size() != 1) {
                throw new TplDiagnosticException(c.span(),
                    "Wrapper constructor '" + wrap.name() + "(...)' requires exactly 1 argument");
            }
            String innerType = resolveAlias(renderTypeRefName(wrap.wrappedType()));
            TypedExpr arg = checkExpr(c.args().get(0), env, narrowedPaths, Optional.of(ResolvedType.required(innerType)));
            requireConcrete(arg.type(), c.args().get(0).span(), wrap.name() + "(...)");
            if (arg.type().repeated()) {
                throw new TplDiagnosticException(c.args().get(0).span(),
                    "Wrapper constructor '" + wrap.name() + "(...)' requires a scalar value, not a repeated list");
            }
            validateAssignableBase(arg.type(), ResolvedType.required(innerType), c.span(), wrap.name() + "(...)");
            return new TypedExpr(new WrapperConstruct(wrap.name(), arg.expr()), ResolvedType.required(wrap.name()));
        }
        if (expected.isPresent() && typesByName.get(expected.orElseThrow().baseType()) instanceof UnionDecl union) {
            UnionVariantDecl variant = findVariant(union, fn);
            if (variant != null) {
                if (c.args().size() != 1) {
                    throw new TplDiagnosticException(c.span(),
                        "Union variant '" + fn + "(...)' requires exactly 1 payload argument");
                }
                return checkVariantExpr(new VariantExpr(fn, c.args().get(0), c.span()), env, narrowedPaths, expected);
            }
        }
        throw new TplDiagnosticException(c.span(),
            "Unsupported or impure function call '" + fn + "(...)' in pure inline expression "
                + "(permitted built-ins: present, absent, isNull, round, len, isEmpty, concat, contains, trim, lower, upper, abs, min, max, toString)");
    }

    private TypedExpr checkDecimalDivide(CallExpr c, Map<String, ResolvedType> env, Set<String> narrowedPaths) {
        if (c.args().size() != 3) {
            throw new TplDiagnosticException(c.span(),
                "round(a / b, scale, roundingMode) requires exactly 3 arguments");
        }
        if (!(c.args().get(0) instanceof BinaryExpr div) || !"/".equals(div.op())) {
            throw new TplDiagnosticException(c.args().get(0).span(),
                "First argument to round(...) must be a division expression 'numerator / denominator'");
        }
        TypedExpr num = checkExpr(div.left(), env, narrowedPaths, Optional.of(ResolvedType.required("decimal")));
        TypedExpr den = checkExpr(div.right(), env, narrowedPaths, Optional.of(ResolvedType.required("decimal")));
        requireConcrete(num.type(), div.left().span(), "round numerator");
        requireConcrete(den.type(), div.right().span(), "round denominator");
        if (num.type().repeated() || den.type().repeated()) {
            throw new TplDiagnosticException(c.span(),
                "round(a / b, ...) requires scalar numeric operands, not repeated lists");
        }
        if (FLOAT_TYPES.contains(num.type().baseType()) || FLOAT_TYPES.contains(den.type().baseType())) {
            throw new TplDiagnosticException(c.span(),
                "round(a / b, ...) requires exact decimal or integer operands, not floating-point types");
        }
        if (!("decimal".equals(num.type().baseType()) || INT_TYPES.contains(num.type().baseType()))
            || !("decimal".equals(den.type().baseType()) || INT_TYPES.contains(den.type().baseType()))) {
            throw new TplDiagnosticException(c.span(),
                "round(a / b, ...) requires decimal or integer operands, got '"
                    + num.type().baseType() + "' and '" + den.type().baseType() + "'");
        }
        if (isLiteralZero(div.right())) {
            throw new TplDiagnosticException(div.right().span(),
                "Division by literal zero is not permitted in round(a / b, ...)");
        }
        if (!(c.args().get(1) instanceof IntExpr scaleLit) || scaleLit.value() < 0 || scaleLit.value() > 38) {
            throw new TplDiagnosticException(c.args().get(1).span(),
                "round(...) scale must be a non-negative integer literal between 0 and 38");
        }
        if (!(c.args().get(2) instanceof VarExpr modeIdent)) {
            throw new TplDiagnosticException(c.args().get(2).span(),
                "round(...) roundingMode must be an explicit RoundingMode identifier (for example HALF_UP or HALF_EVEN)");
        }
        RoundingMode mode;
        try {
            mode = RoundingMode.valueOf(modeIdent.name());
        } catch (IllegalArgumentException invalid) {
            throw new TplDiagnosticException(modeIdent.span(),
                "Unknown RoundingMode '" + modeIdent.name() + "' (expected HALF_UP, HALF_EVEN, HALF_DOWN, UP, DOWN, CEILING, or FLOOR)");
        }
        if (mode == RoundingMode.UNNECESSARY) {
            throw new TplDiagnosticException(modeIdent.span(),
                "RoundingMode.UNNECESSARY is not permitted in total pure expressions; choose an explicit rounding mode");
        }
        return new TypedExpr(
            new DecimalDivide(num.expr(), den.expr(), (int) scaleLit.value(), mode),
            ResolvedType.required("decimal"));
    }

    private static boolean isLiteralZero(ExprAst ast) {
        if (ast instanceof IntExpr i) {
            return i.value() == 0L;
        }
        if (ast instanceof DecimalExpr d) {
            try {
                return new BigDecimal(d.value()).compareTo(BigDecimal.ZERO) == 0;
            } catch (NumberFormatException ignored) {
                return false;
            }
        }
        if (ast instanceof UnaryExpr u && "-".equals(u.op())) {
            return isLiteralZero(u.operand());
        }
        return false;
    }

    private TypedExpr checkBuiltinCall(
        Builtin builtin,
        CallExpr c,
        Map<String, ResolvedType> env,
        Set<String> narrowedPaths
    ) {
        List<TypedExpr> typedArgs = new ArrayList<>(c.args().size());
        for (ExprAst arg : c.args()) {
            TypedExpr checked = checkExpr(arg, env, narrowedPaths, Optional.empty());
            requireConcrete(checked.type(), arg.span(), builtin.symbol() + "(...)");
            typedArgs.add(checked);
        }
        List<PureExpr> exprArgs = typedArgs.stream().map(TypedExpr::expr).toList();
        return switch (builtin) {
            case LEN -> {
                requireArity(builtin, typedArgs, 1, c.span());
                ResolvedType t = typedArgs.get(0).type();
                if (!t.repeated() && !"string".equals(t.baseType())) {
                    throw new TplDiagnosticException(c.span(),
                        "len(...) requires a string or list operand, got '" + t.baseType() + "'");
                }
                yield new TypedExpr(new BuiltinCall(builtin, exprArgs), ResolvedType.required("int32"));
            }
            case IS_EMPTY -> {
                requireArity(builtin, typedArgs, 1, c.span());
                ResolvedType t = typedArgs.get(0).type();
                if (!t.repeated() && !"string".equals(t.baseType())) {
                    throw new TplDiagnosticException(c.span(),
                        "isEmpty(...) requires a string or list operand, got '" + t.baseType() + "'");
                }
                yield new TypedExpr(new BuiltinCall(builtin, exprArgs), ResolvedType.required("bool"));
            }
            case CONCAT -> {
                if (typedArgs.size() < 2) {
                    throw new TplDiagnosticException(c.span(), "concat(...) requires at least 2 string arguments");
                }
                for (int i = 0; i < typedArgs.size(); i++) {
                    requireScalar(typedArgs.get(i).type(), "string", c.args().get(i).span(), "concat(...)");
                }
                yield new TypedExpr(new BuiltinCall(builtin, exprArgs), ResolvedType.required("string"));
            }
            case CONTAINS -> {
                requireArity(builtin, typedArgs, 2, c.span());
                ResolvedType haystack = typedArgs.get(0).type();
                ResolvedType needle = typedArgs.get(1).type();
                if (haystack.repeated()) {
                    if (needle.repeated()) {
                        throw new TplDiagnosticException(c.args().get(1).span(),
                            "contains(...) needle must be a single element, not a repeated list");
                    }
                    unifyCompatibleBase(
                        new ResolvedType(haystack.baseType(), false, false, false),
                        needle, c.span(), "contains(...)");
                } else {
                    requireScalar(haystack, "string", c.args().get(0).span(), "contains(...)");
                    requireScalar(needle, "string", c.args().get(1).span(), "contains(...)");
                }
                yield new TypedExpr(new BuiltinCall(builtin, exprArgs), ResolvedType.required("bool"));
            }
            case TRIM, LOWER, UPPER -> {
                requireArity(builtin, typedArgs, 1, c.span());
                requireScalar(typedArgs.get(0).type(), "string", c.args().get(0).span(), builtin.symbol() + "(...)");
                yield new TypedExpr(new BuiltinCall(builtin, exprArgs), ResolvedType.required("string"));
            }
            case ABS -> {
                requireArity(builtin, typedArgs, 1, c.span());
                ResolvedType t = typedArgs.get(0).type();
                if (t.repeated() || !NUMERIC_TYPES.contains(t.baseType())) {
                    throw new TplDiagnosticException(c.span(),
                        "abs(...) requires a numeric argument, got '" + t.baseType() + "'");
                }
                yield new TypedExpr(new BuiltinCall(builtin, exprArgs), t);
            }
            case MIN, MAX -> {
                requireArity(builtin, typedArgs, 2, c.span());
                String res = unifyNumericArithmetic(
                    typedArgs.get(0).type(), typedArgs.get(1).type(), c.span(), builtin.symbol() + "(...)");
                yield new TypedExpr(new BuiltinCall(builtin, exprArgs), ResolvedType.required(res));
            }
            case TO_STRING -> {
                requireArity(builtin, typedArgs, 1, c.span());
                yield new TypedExpr(new BuiltinCall(builtin, exprArgs), ResolvedType.required("string"));
            }
        };
    }

    private TypedExpr checkRecordExpr(
        RecordExpr r,
        Map<String, ResolvedType> env,
        Set<String> narrowedPaths,
        Optional<ResolvedType> expected
    ) {
        // Check if RecordExpr's typeName is actually a union variant name inside a union context: manualReview (id = ...)
        if (r.typeName().isPresent()
            && expected.isPresent()
            && typesByName.get(resolveAlias(expected.orElseThrow().baseType())) instanceof UnionDecl union) {
            UnionVariantDecl variant = findVariant(union, r.typeName().orElseThrow());
            if (variant != null) {
                String payloadName = resolveAlias(renderTypeRefName(variant.payloadType()));
                TypedExpr payloadRec = checkRecordConstruction(payloadName, r.fields(), env, narrowedPaths, r.span());
                return new TypedExpr(
                    new UnionConstruct(union.name(), variant.discriminator(), payloadRec.expr()),
                    ResolvedType.required(union.name()));
            }
        }
        String targetName = r.typeName()
            .or(() -> expected.map(ResolvedType::baseType))
            .orElseThrow(() -> new TplDiagnosticException(r.span(),
                "Cannot infer target record type for '(...)'; specify an explicit record type name"));
        return checkRecordConstruction(resolveAlias(targetName), r.fields(), env, narrowedPaths, r.span());
    }

    private TypedExpr checkRecordConstruction(
        String recordTypeName,
        Map<String, ExprAst> authoredFields,
        Map<String, ResolvedType> env,
        Set<String> narrowedPaths,
        SourceSpan span
    ) {
        TypeDecl decl = typesByName.get(recordTypeName);
        if (!(decl instanceof RecordDecl record)) {
            throw new TplDiagnosticException(span,
                "Target type '" + recordTypeName + "' is not a declared canonical record");
        }
        Map<String, FieldDecl> declaredByName = new LinkedHashMap<>();
        for (FieldDecl f : record.fields()) {
            declaredByName.put(f.name(), f);
        }
        for (var entry : authoredFields.entrySet()) {
            if (!declaredByName.containsKey(entry.getKey())) {
                throw new TplDiagnosticException(entry.getValue().span(),
                    "Record '" + record.name() + "' has no declared field '" + entry.getKey() + "'");
            }
        }
        Map<String, PureExpr> loweredFields = new LinkedHashMap<>();
        for (FieldDecl field : record.fields()) {
            ExprAst exprAst = authoredFields.get(field.name());
            if (exprAst == null) {
                if (field.optionalPresence()) {
                    loweredFields.put(field.name(), new AbsentLit());
                    continue;
                }
                if (field.type().repeated() && effectiveMinItems(field) == 0) {
                    continue;
                }
                throw new TplDiagnosticException(span,
                    "Missing required field '" + field.name() + "' when constructing record '" + record.name() + "'");
            }
            String fieldBase = resolveAlias(renderTypeRefName(field.type()));
            ResolvedType fieldExpected = new ResolvedType(
                fieldBase, field.type().repeated(), field.optionalPresence(), field.type().nullable());
            TypedExpr checked = checkExpr(exprAst, env, narrowedPaths, Optional.of(fieldExpected));
            validateFieldAssignment(record.name(), field, fieldExpected, checked.type(), exprAst.span());
            loweredFields.put(field.name(), checked.expr());
        }
        return new TypedExpr(new RecordConstruct(record.name(), loweredFields), ResolvedType.required(record.name()));
    }

    static int effectiveMinItems(FieldDecl field) {
        ValueExpr constraint = field.constraints().get("minItems");
        if (constraint instanceof IntVal iv && iv.value() > 0L) {
            return (int) Math.min(Integer.MAX_VALUE, iv.value());
        }
        return field.type().minItems().orElse(0);
    }

    private void validateFieldAssignment(
        String recordName,
        FieldDecl targetField,
        ResolvedType expected,
        ResolvedType actual,
        SourceSpan span
    ) {
        if (actual.isAbsentLiteral()) {
            if (!targetField.optionalPresence()) {
                throw new TplDiagnosticException(span,
                    "Cannot assign 'absent' to required field '" + recordName + "." + targetField.name() + "'");
            }
            return;
        }
        if (actual.isNullLiteral()) {
            if (!targetField.type().nullable()) {
                throw new TplDiagnosticException(span,
                    "Cannot assign 'null' to non-null field '" + recordName + "." + targetField.name() + "'");
            }
            return;
        }
        if (actual.optionalPresence() && !targetField.optionalPresence()) {
            throw new TplDiagnosticException(span,
                "Optional-presence expression cannot be assigned to required field '"
                    + recordName + "." + targetField.name() + "'; narrow via '??' or 'present(...)'");
        }
        if (actual.nullable() && !targetField.type().nullable()) {
            throw new TplDiagnosticException(span,
                "Nullable expression cannot be assigned to non-null field '"
                    + recordName + "." + targetField.name() + "'; narrow via '??' or 'present(...)'");
        }
        if (actual.repeated() != expected.repeated()) {
            throw new TplDiagnosticException(span,
                "Field '" + recordName + "." + targetField.name() + "' repeated-list mismatch");
        }
        validateAssignableBase(actual, expected, span, "field '" + recordName + "." + targetField.name() + "'");
    }

    private TypedExpr checkVariantExpr(
        VariantExpr v,
        Map<String, ResolvedType> env,
        Set<String> narrowedPaths,
        Optional<ResolvedType> expected
    ) {
        String unionName = expected.map(ResolvedType::baseType)
            .orElseThrow(() -> new TplDiagnosticException(v.span(),
                "Union variant '" + v.discriminator() + "' requires an explicit target union type"));
        TypeDecl decl = typesByName.get(resolveAlias(unionName));
        if (!(decl instanceof UnionDecl union)) {
            throw new TplDiagnosticException(v.span(),
                "Cannot construct union variant '" + v.discriminator() + "' for non-union target type '" + unionName + "'");
        }
        UnionVariantDecl variant = findVariant(union, v.discriminator());
        if (variant == null) {
            throw new TplDiagnosticException(v.span(),
                "Union '" + union.name() + "' has no variant '" + v.discriminator() + "'");
        }
        String payloadType = resolveAlias(renderTypeRefName(variant.payloadType()));
        TypedExpr payload = checkExpr(v.payload(), env, narrowedPaths, Optional.of(ResolvedType.required(payloadType)));
        requireConcrete(payload.type(), v.payload().span(), "union variant '" + v.discriminator() + "'");
        if (payload.type().repeated()) {
            throw new TplDiagnosticException(v.payload().span(),
                "Union variant '" + union.name() + "." + v.discriminator() + "' payload cannot be a repeated list");
        }
        validateAssignableBase(payload.type(), ResolvedType.required(payloadType), v.span(),
            "union variant '" + union.name() + "." + v.discriminator() + "'");
        return new TypedExpr(
            new UnionConstruct(union.name(), variant.discriminator(), payload.expr()),
            ResolvedType.required(union.name()));
    }

    private TypedExpr checkWhen(
        WhenExprAst w,
        Map<String, ResolvedType> env,
        Set<String> narrowedPaths,
        Optional<ResolvedType> expected
    ) {
        List<WhenBranch> checkedBranches = new ArrayList<>(w.branches().size());
        ResolvedType unifiedType = expected.orElse(null);

        for (RouteBranch branch : w.branches()) {
            TypedExpr cond = checkExpr(branch.condition(), env, narrowedPaths, Optional.of(ResolvedType.required("bool")));
            requireBool(cond.type(), branch.condition().span(), "when condition");
            Set<String> branchNarrowed = new LinkedHashSet<>(narrowedPaths);
            collectPositivePresenceNarrowings(branch.condition(), branchNarrowed);
            TypedExpr res = checkExpr(branch.result(), env, branchNarrowed, Optional.ofNullable(unifiedType));
            if (unifiedType == null) {
                unifiedType = res.type();
            } else {
                unifiedType = mergeBranchTypes(unifiedType, res.type(), branch.result().span());
            }
            checkedBranches.add(new WhenBranch(cond.expr(), res.expr()));
        }

        TypedExpr otherwise = checkExpr(w.otherwise(), env, narrowedPaths, Optional.ofNullable(unifiedType));
        if (unifiedType == null) {
            unifiedType = otherwise.type();
        } else {
            unifiedType = mergeBranchTypes(unifiedType, otherwise.type(), w.otherwise().span());
        }
        return new TypedExpr(new WhenExpr(checkedBranches, otherwise.expr()), unifiedType);
    }

    private ResolvedType mergeBranchTypes(ResolvedType a, ResolvedType b, SourceSpan span) {
        if (a.isAbsentLiteral() && !b.isAbsentLiteral()) {
            return new ResolvedType(b.baseType(), b.repeated(), true, b.nullable());
        }
        if (b.isAbsentLiteral() && !a.isAbsentLiteral()) {
            return new ResolvedType(a.baseType(), a.repeated(), true, a.nullable());
        }
        if (a.isNullLiteral() && !b.isNullLiteral()) {
            return new ResolvedType(b.baseType(), b.repeated(), b.optionalPresence(), true);
        }
        if (b.isNullLiteral() && !a.isNullLiteral()) {
            return new ResolvedType(a.baseType(), a.repeated(), a.optionalPresence(), true);
        }
        if (a.repeated() != b.repeated()) {
            throw new TplDiagnosticException(span,
                "Conditional branches cannot mix repeated list and scalar/record types");
        }
        String base = unifyCompatibleBase(a, b, span, "conditional branch");
        return new ResolvedType(base, a.repeated(), a.optionalPresence() || b.optionalPresence(), a.nullable() || b.nullable());
    }

    private void collectPositivePresenceNarrowings(ExprAst condition, Set<String> narrowed) {
        if (condition instanceof BinaryExpr b && "&&".equals(b.op())) {
            collectPositivePresenceNarrowings(b.left(), narrowed);
            collectPositivePresenceNarrowings(b.right(), narrowed);
            return;
        }
        if (condition instanceof CallExpr c && "present".equals(c.callee()) && c.args().size() == 1) {
            extractPath(c.args().get(0)).ifPresent(narrowed::add);
        }
    }

    private Optional<String> extractPath(ExprAst ast) {
        if (ast instanceof VarExpr v) {
            return Optional.of(v.name());
        }
        if (ast instanceof FieldExpr f) {
            return extractPath(f.target()).map(prefix -> prefix + "." + f.field());
        }
        return Optional.empty();
    }

    private String unifyNumericArithmetic(ResolvedType a, ResolvedType b, SourceSpan span, String context) {
        if (a.repeated() || b.repeated()) {
            throw new TplDiagnosticException(span, "Arithmetic " + context + " cannot operate on repeated lists");
        }
        String ta = a.baseType();
        String tb = b.baseType();
        if (!NUMERIC_TYPES.contains(ta) || !NUMERIC_TYPES.contains(tb)) {
            throw new TplDiagnosticException(span,
                "Arithmetic " + context + " requires numeric operands, got '" + ta + "' and '" + tb + "'");
        }
        if (("decimal".equals(ta) && FLOAT_TYPES.contains(tb)) || ("decimal".equals(tb) && FLOAT_TYPES.contains(ta))) {
            throw new TplDiagnosticException(span,
                "Cannot mix exact 'decimal' with binary floating-point '" + ("decimal".equals(ta) ? tb : ta)
                    + "' in " + context + " (silent precision loss is prohibited)");
        }
        if ("decimal".equals(ta) || "decimal".equals(tb)) {
            return "decimal";
        }
        if ("int64".equals(ta) || "int64".equals(tb)) {
            if (FLOAT_TYPES.contains(ta) || FLOAT_TYPES.contains(tb)) {
                throw new TplDiagnosticException(span,
                    "Cannot mix exact 'int64' with binary floating-point in " + context);
            }
            return "int64";
        }
        if ("int32".equals(ta) && "int32".equals(tb)) {
            return "int32";
        }
        if ("float64".equals(ta) || "float64".equals(tb)) {
            return "float64";
        }
        return "float32";
    }

    /** Directional assignment check: allows exact widening (int32 -> int64, int -> decimal) and rejects narrowing. */
    private void validateAssignableBase(ResolvedType actual, ResolvedType expected, SourceSpan span, String context) {
        String a = resolveAlias(actual.baseType());
        String e = resolveAlias(expected.baseType());
        if (a.equals(e)) {
            return;
        }
        if ("int32".equals(a) && "int64".equals(e)) {
            return;
        }
        if (INT_TYPES.contains(a) && "decimal".equals(e)) {
            return;
        }
        throw new TplDiagnosticException(span,
            "Type mismatch in " + context + ": cannot assign '" + a + "' to '" + e + "'");
    }

    private String unifyCompatibleBase(ResolvedType actual, ResolvedType expected, SourceSpan span, String context) {
        String a = resolveAlias(actual.baseType());
        String e = resolveAlias(expected.baseType());
        if (a.equals(e)) {
            return e;
        }
        if ("int32".equals(a) && "int64".equals(e)) {
            return "int64";
        }
        if ("int64".equals(a) && "int32".equals(e)) {
            return "int64";
        }
        if (INT_TYPES.contains(a) && "decimal".equals(e)) {
            return "decimal";
        }
        if ("decimal".equals(a) && INT_TYPES.contains(e)) {
            return "decimal";
        }
        throw new TplDiagnosticException(span,
            "Type mismatch in " + context + ": expected '" + e + "' but found '" + a + "'");
    }

    private void requireConcrete(ResolvedType type, SourceSpan span, String context) {
        if (type.mayBeAbsentOrNull()) {
            throw new TplDiagnosticException(span,
                "Optional or nullable expression cannot be used directly in " + context
                    + "; narrow first with '??' or 'present(...)'");
        }
    }

    private void requireBool(ResolvedType type, SourceSpan span, String context) {
        requireConcrete(type, span, context);
        if (type.repeated() || !"bool".equals(type.baseType())) {
            throw new TplDiagnosticException(span,
                "Expected bool expression in " + context + ", got '" + type.baseType() + "'");
        }
    }

    private void requireScalar(ResolvedType type, String scalar, SourceSpan span, String context) {
        requireConcrete(type, span, context);
        if (type.repeated() || !scalar.equals(type.baseType())) {
            throw new TplDiagnosticException(span,
                "Expected '" + scalar + "' in " + context + ", got '" + type.baseType() + "'");
        }
    }

    private void requireArity(Builtin builtin, List<TypedExpr> args, int expected, SourceSpan span) {
        if (args.size() != expected) {
            throw new TplDiagnosticException(span,
                builtin.symbol() + "(...) expects " + expected + " argument(s), got " + args.size());
        }
    }

    private UnionVariantDecl findVariant(UnionDecl union, String discriminator) {
        for (UnionVariantDecl v : union.variants()) {
            if (v.discriminator().equals(discriminator)) {
                return v;
            }
        }
        return null;
    }

    private String resolveAlias(String typeName) {
        String current = typeName;
        Set<String> seen = new LinkedHashSet<>();
        while (seen.add(current)) {
            TypeDecl decl = typesByName.get(current);
            if (decl instanceof AliasDecl alias) {
                current = renderTypeRefName(alias.targetType());
            } else {
                break;
            }
        }
        return current;
    }

    private String renderTypeRefName(TypeRef ref) {
        return ref.protocolContribution() ? "<" + ref.name() + ">" : ref.name();
    }
}
