package org.pipelineframework.config.template;

import java.util.*;

import org.pipelineframework.protocol.ProtocolTypeDescriptor;
import org.pipelineframework.protocol.ProtocolTypeIdentity;
import org.pipelineframework.protocol.ProtocolTypeRegistry;

/** Resolves contributed references once, before ordinary v3 validation and generation. */
final class ProtocolTypeResolver {
    private final ProtocolTypeRegistry registry;
    private final Map<String, PipelineTemplateTypeDefinition> definitions;
    private final Map<String, ProtocolTypeIdentity> identities = new LinkedHashMap<>();
    private final Set<ProtocolTypeIdentity> importing = new LinkedHashSet<>();

    ProtocolTypeResolver(ProtocolTypeRegistry registry, Map<String, PipelineTemplateTypeDefinition> authoredDefinitions) {
        this.registry = Objects.requireNonNull(registry, "protocol type registry must not be null");
        this.definitions = new LinkedHashMap<>(Objects.requireNonNull(authoredDefinitions, "authored types must not be null"));
    }

    Resolved resolve(
        Map<String, Map<String, RepresentationMapping>> representationMappings,
        Map<String, Map<String, Object>> representationProviderConfigurations,
        Map<String, String> javaTypeBindings,
        String inputContract,
        String outputContract,
        List<PipelineTemplateStep> steps,
        Map<String, PipelineTemplateDefinition> pipelines
    ) {
        List<String> authoredNames = List.copyOf(definitions.keySet());
        for (String name : authoredNames) {
            definitions.put(name, normalizeDefinition(definitions.get(name)));
        }
        String resolvedInput = normalizeNullableContract(inputContract);
        String resolvedOutput = normalizeNullableContract(outputContract);
        List<PipelineTemplateStep> resolvedSteps = steps.stream().map(this::normalizeStep).toList();
        Map<String, PipelineTemplateDefinition> resolvedPipelines = new LinkedHashMap<>();
        pipelines.forEach((id, pipeline) -> resolvedPipelines.put(id, new PipelineTemplateDefinition(
            normalizeNullableContract(pipeline.inputContract()),
            normalizeNullableContract(pipeline.outputContract()),
            pipeline.steps().stream().map(this::normalizeStep).toList())));
        PipelineTemplateTypeModel model = new PipelineTemplateTypeModel(
            definitions, representationMappings, representationProviderConfigurations, identities, javaTypeBindings);
        return new Resolved(model, resolvedInput, resolvedOutput, resolvedSteps, Map.copyOf(resolvedPipelines));
    }

    private PipelineTemplateStep normalizeStep(PipelineTemplateStep step) {
        return new PipelineTemplateStep(
            step.name(), step.cardinality(), normalizeNullableContract(step.inputTypeName()), step.inputFields(),
            step.inboundMapper(), normalizeNullableContract(step.outputTypeName()), step.outputFields(), step.outboundMapper(),
            step.execution(), step.accepts().stream().map(this::normalizeNullableContract).toList(), step.terminal(),
            step.pipelineReference(), step.callables().entrySet().stream().collect(java.util.stream.Collectors.toMap(
                Map.Entry::getKey,
                entry -> new org.pipelineframework.config.pipeline.PipelineYamlCallable(
                    entry.getValue().alias(), entry.getValue().using(), entry.getValue().operation(),
                    entry.getValue().kind(), entry.getValue().operationVersion(),
                    normalizeNullableContract(entry.getValue().input()), entry.getValue().trustedArguments(),
                    entry.getValue().commandIdGenerator(), entry.getValue().duplicatePolicy(),
                    entry.getValue().config(), entry.getValue().policy()),
                (left, right) -> { throw new IllegalStateException("duplicate callable alias: " + left.alias()); },
                LinkedHashMap::new)), step.modelInputExcludes(), step.callContext(),
            step.deferredOperationOutputTypeName().map(this::normalizeNullableContract), step.paging(),
            step.inlineExpression().map(this::normalizeInlineStep),
            step.parallel().map(this::normalizeParallel));
    }

    private org.pipelineframework.config.expression.InlineStepContract normalizeInlineStep(
        org.pipelineframework.config.expression.InlineStepContract contract
    ) {
        String resolvedIn = normalizeContract(contract.inputTypeName());
        String resolvedOut = normalizeContract(contract.outputTypeName());
        org.pipelineframework.config.expression.PureExpr resolvedBody = normalizePureExpr(contract.body());
        Optional<org.pipelineframework.config.expression.InlineRejectSpec> resolvedReject = contract.rejectSpec()
            .map(r -> new org.pipelineframework.config.expression.InlineRejectSpec(r.code(), normalizePureExpr(r.reason())));
        if (resolvedIn.equals(contract.inputTypeName())
            && resolvedOut.equals(contract.outputTypeName())
            && resolvedBody.equals(contract.body())
            && resolvedReject.equals(contract.rejectSpec())) {
            return contract;
        }
        return org.pipelineframework.config.expression.InlineStepContract.of(
            contract.kind(), contract.inputParam(), resolvedIn, resolvedOut, resolvedBody, resolvedReject);
    }

    private org.pipelineframework.config.expression.PureExpr normalizePureExpr(
        org.pipelineframework.config.expression.PureExpr expr
    ) {
        return switch (expr) {
            case org.pipelineframework.config.expression.PureExpr.RecordConstruct r -> {
                Map<String, org.pipelineframework.config.expression.PureExpr> fields = new LinkedHashMap<>();
                r.fields().forEach((k, v) -> fields.put(k, normalizePureExpr(v)));
                yield new org.pipelineframework.config.expression.PureExpr.RecordConstruct(normalizeContract(r.typeName()), fields);
            }
            case org.pipelineframework.config.expression.PureExpr.UnionConstruct u ->
                new org.pipelineframework.config.expression.PureExpr.UnionConstruct(
                    normalizeContract(u.unionTypeName()), u.discriminator(), normalizePureExpr(u.value()));
            case org.pipelineframework.config.expression.PureExpr.WrapperConstruct w ->
                new org.pipelineframework.config.expression.PureExpr.WrapperConstruct(
                    normalizeContract(w.wrapperTypeName()), normalizePureExpr(w.value()));
            case org.pipelineframework.config.expression.PureExpr.FieldAccess f ->
                new org.pipelineframework.config.expression.PureExpr.FieldAccess(normalizePureExpr(f.target()), f.field());
            case org.pipelineframework.config.expression.PureExpr.PresenceCheck p ->
                new org.pipelineframework.config.expression.PureExpr.PresenceCheck(normalizePureExpr(p.target()), p.kind());
            case org.pipelineframework.config.expression.PureExpr.Coalesce c ->
                new org.pipelineframework.config.expression.PureExpr.Coalesce(normalizePureExpr(c.primary()), normalizePureExpr(c.fallback()));
            case org.pipelineframework.config.expression.PureExpr.UnaryOp u ->
                new org.pipelineframework.config.expression.PureExpr.UnaryOp(u.op(), normalizePureExpr(u.operand()));
            case org.pipelineframework.config.expression.PureExpr.BinaryOp b ->
                new org.pipelineframework.config.expression.PureExpr.BinaryOp(b.op(), normalizePureExpr(b.left()), normalizePureExpr(b.right()));
            case org.pipelineframework.config.expression.PureExpr.DecimalDivide d ->
                new org.pipelineframework.config.expression.PureExpr.DecimalDivide(
                    normalizePureExpr(d.numerator()), normalizePureExpr(d.denominator()), d.scale(), d.roundingMode());
            case org.pipelineframework.config.expression.PureExpr.WhenExpr w ->
                new org.pipelineframework.config.expression.PureExpr.WhenExpr(
                    w.branches().stream()
                        .map(b -> new org.pipelineframework.config.expression.PureExpr.WhenBranch(
                            normalizePureExpr(b.condition()), normalizePureExpr(b.result())))
                        .toList(),
                    normalizePureExpr(w.otherwise()));
            case org.pipelineframework.config.expression.PureExpr.BuiltinCall b ->
                new org.pipelineframework.config.expression.PureExpr.BuiltinCall(
                    b.builtin(), b.args().stream().map(this::normalizePureExpr).toList());
            default -> expr;
        };
    }

    private org.pipelineframework.config.parallel.ParallelForkJoinContract normalizeParallel(
        org.pipelineframework.config.parallel.ParallelForkJoinContract contract
    ) {
        String resolvedIn = normalizeContract(contract.inputTypeName());
        String resolvedJoin = normalizeContract(contract.joinTypeName());
        boolean changed = !resolvedIn.equals(contract.inputTypeName()) || !resolvedJoin.equals(contract.joinTypeName());
        List<org.pipelineframework.config.parallel.ParallelArmContract> resolvedArms = new ArrayList<>(contract.arms().size());
        for (org.pipelineframework.config.parallel.ParallelArmContract arm : contract.arms()) {
            String armIn = normalizeContract(arm.inputTypeName());
            String armOut = normalizeContract(arm.outputTypeName());
            List<Map<String, Object>> resolvedArmSteps = new ArrayList<>(arm.steps().size());
            boolean armChanged = !armIn.equals(arm.inputTypeName()) || !armOut.equals(arm.outputTypeName());
            for (Map<String, Object> rawStep : arm.steps()) {
                Map<String, Object> normalizedStep = normalizeArmStepMap(rawStep);
                if (!normalizedStep.equals(rawStep)) {
                    armChanged = true;
                }
                resolvedArmSteps.add(normalizedStep);
            }
            if (armChanged) {
                changed = true;
                resolvedArms.add(new org.pipelineframework.config.parallel.ParallelArmContract(
                    arm.armName(), arm.armStepId(), armIn, armOut, resolvedArmSteps));
            } else {
                resolvedArms.add(arm);
            }
        }
        if (!changed) {
            return contract;
        }
        return org.pipelineframework.config.parallel.ParallelForkJoinContract.of(
            contract.stepName(), resolvedIn, resolvedJoin, contract.syntheticJoin(), resolvedArms);
    }

    private Map<String, Object> normalizeArmStepMap(Map<String, Object> rawStep) {
        Map<String, Object> out = new LinkedHashMap<>(rawStep);
        if (out.get("input") instanceof String in) {
            out.put("input", normalizeContract(in));
        }
        if (out.get("output") instanceof String output) {
            out.put("output", normalizeContract(output));
        }
        if (out.get("accepts") instanceof List<?> acceptsList) {
            List<Object> resolvedAccepts = new ArrayList<>(acceptsList.size());
            for (Object item : acceptsList) {
                resolvedAccepts.add(item instanceof String s ? normalizeContract(s) : item);
            }
            out.put("accepts", List.copyOf(resolvedAccepts));
        }
        if (out.get("inlineExpression") instanceof Map<?, ?> exprMap) {
            var decoded = org.pipelineframework.config.expression.PureExprCanonicalizer.fromStepMap(exprMap);
            var normalized = normalizeInlineStep(decoded);
            out.put("inlineExpression", org.pipelineframework.config.expression.PureExprCanonicalizer.toMap(normalized));
        }
        return Collections.unmodifiableMap(out);
    }

    private String normalizeNullableContract(String contract) {
        if (contract == null) {
            return null;
        }
        return normalizeContract(contract);
    }

    private String normalizeContract(String contract) {
        String token = contract.trim();
        final Optional<String> contributed;
        try {
            contributed = ProtocolTypeReferences.parseContributed(token);
        } catch (IllegalArgumentException failure) {
            throw new IllegalStateException("Unsupported contributed protocol type reference '" + contract + "'", failure);
        }
        if (contributed.isEmpty()) {
            return token;
        }
        return importType(registry.resolve(contributed.orElseThrow())).identity().typeName();
    }

    private PipelineTemplateTypeDefinition normalizeDefinition(PipelineTemplateTypeDefinition definition) {
        if (definition instanceof PipelineTemplateTypeDefinition.RecordType record) {
            return new PipelineTemplateTypeDefinition.RecordType(record.name(), record.fields().stream()
                .map(field -> new PipelineTemplateTypeDefinition.Field(
                    field.name(), normalizeReference(field.type()), field.repeated(),
                    field.presence(), field.nullability(), field.constraints()))
                .toList());
        }
        if (definition instanceof PipelineTemplateTypeDefinition.AliasType alias) {
            return new PipelineTemplateTypeDefinition.AliasType(alias.name(), normalizeReference(alias.target()));
        }
        if (definition instanceof PipelineTemplateTypeDefinition.UnionType union) {
            Map<String, PipelineTemplateTypeDefinition.Variant> variants = new LinkedHashMap<>();
            union.variants().forEach((key, variant) -> variants.put(key,
                new PipelineTemplateTypeDefinition.Variant(variant.discriminator(), normalizeReference(variant.payload()))));
            return new PipelineTemplateTypeDefinition.UnionType(union.name(), variants);
        }
        return definition;
    }

    private PipelineTemplateTypeReference normalizeReference(PipelineTemplateTypeReference reference) {
        if (reference instanceof PipelineTemplateTypeReference.Contributed contributed) {
            ProtocolTypeDescriptor descriptor = importType(registry.resolve(contributed.name()));
            return new PipelineTemplateTypeReference.Named(descriptor.identity().typeName());
        }
        if (reference instanceof PipelineTemplateTypeReference.MapType map) {
            return new PipelineTemplateTypeReference.MapType(map.keyType(), normalizeReference(map.valueType()));
        }
        return reference;
    }

    private ProtocolTypeDescriptor importType(ProtocolTypeDescriptor descriptor) {
        ProtocolTypeIdentity identity = descriptor.identity();
        ProtocolTypeIdentity existingIdentity = identities.get(identity.typeName());
        if (identity.equals(existingIdentity)) {
            return descriptor;
        }
        if (definitions.containsKey(identity.typeName())) {
            String owner = existingIdentity == null ? "application-authored type" : "contributed type '" + existingIdentity + "'";
            throw new IllegalStateException("Contributed protocol type '" + identity + "' conflicts with " + owner
                + " named '" + identity.typeName() + "'");
        }
        if (!importing.add(identity)) {
            List<String> cycle = new ArrayList<>(importing.stream().map(ProtocolTypeIdentity::qualifiedName).toList());
            cycle.add(identity.qualifiedName());
            throw new IllegalStateException("Recursive contributed protocol type reference is not supported: "
                + String.join(" -> ", cycle));
        }
        PipelineTemplateTypeDefinition normalized = normalizeDefinition(descriptor.definition());
        importing.remove(identity);
        definitions.put(identity.typeName(), normalized);
        identities.put(identity.typeName(), identity);
        return descriptor;
    }

    record Resolved(
        PipelineTemplateTypeModel typeModel,
        String inputContract,
        String outputContract,
        List<PipelineTemplateStep> steps,
        Map<String, PipelineTemplateDefinition> pipelines
    ) {
    }
}
