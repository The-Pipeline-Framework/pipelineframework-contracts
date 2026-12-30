package org.pipelineframework.orchestrator;

import java.util.Map;

/**
 * Shared ordered generated-pipeline step metadata.
 *
 * @param index zero-based pipeline order index
 * @param authoredName step name from pipeline.yaml or generated model
 * @param kind authored step kind
 * @param cardinality authored cardinality
 * @param inputTypeId input domain type id
 * @param outputTypeId output domain type id
 * @param runtimeClass runtime service or completion-decorating client class, when resolvable
 * @param clientClass generated client step class, when resolvable
 * @param deferredCompletion immutable deferred-completion metadata, or an empty map
 */
public record PipelineBundleStepDescriptor(
    int index,
    String authoredName,
    String kind,
    String cardinality,
    String inputTypeId,
    String outputTypeId,
    String runtimeClass,
    String clientClass,
    Map<String, Object> deferredCompletion,
    Map<String, Object> paging,
    Map<String, Object> inlineExpression,
    Map<String, Object> parallel,
    Map<String, Object> connector
) {
    public PipelineBundleStepDescriptor(
        int index,
        String authoredName,
        String kind,
        String cardinality,
        String inputTypeId,
        String outputTypeId,
        String runtimeClass,
        String clientClass,
        Map<String, Object> deferredCompletion,
        Map<String, Object> paging,
        Map<String, Object> inlineExpression,
        Map<String, Object> parallel
    ) {
        this(index, authoredName, kind, cardinality, inputTypeId, outputTypeId,
            runtimeClass, clientClass, deferredCompletion, paging, inlineExpression, parallel, Map.of());
    }
    public PipelineBundleStepDescriptor(
        int index,
        String authoredName,
        String kind,
        String cardinality,
        String inputTypeId,
        String outputTypeId,
        String runtimeClass,
        String clientClass,
        Map<String, Object> deferredCompletion,
        Map<String, Object> paging
    ) {
        this(index, authoredName, kind, cardinality, inputTypeId, outputTypeId,
            runtimeClass, clientClass, deferredCompletion, paging, Map.of(), Map.of());
    }

    public PipelineBundleStepDescriptor(
        int index,
        String authoredName,
        String kind,
        String cardinality,
        String inputTypeId,
        String outputTypeId,
        String runtimeClass,
        String clientClass,
        Map<String, Object> deferredCompletion
    ) {
        this(index, authoredName, kind, cardinality, inputTypeId, outputTypeId,
            runtimeClass, clientClass, deferredCompletion, Map.of(), Map.of(), Map.of());
    }

    public PipelineBundleStepDescriptor {
        deferredCompletion = deferredCompletion == null ? Map.of() : deepSnapshotMap(deferredCompletion);
        paging = paging == null ? Map.of() : deepSnapshotMap(paging);
        inlineExpression = inlineExpression == null ? Map.of() : deepSnapshotMap(inlineExpression);
        parallel = parallel == null ? Map.of() : deepSnapshotMap(parallel);
        connector = connector == null ? Map.of() : deepSnapshotMap(connector);
    }

    private static Map<String, Object> deepSnapshotMap(Map<String, Object> source) {
        if (source.isEmpty()) {
            return Map.of();
        }
        java.util.LinkedHashMap<String, Object> copy = new java.util.LinkedHashMap<>(source.size());
        source.forEach((key, value) -> copy.put(key, deepSnapshotValue(value)));
        return java.util.Collections.unmodifiableMap(copy);
    }

    @SuppressWarnings("unchecked")
    private static Object deepSnapshotValue(Object value) {
        if (value instanceof Map<?, ?> nestedMap) {
            java.util.LinkedHashMap<Object, Object> copy = new java.util.LinkedHashMap<>(nestedMap.size());
            nestedMap.forEach((k, v) -> copy.put(k, deepSnapshotValue(v)));
            return java.util.Collections.unmodifiableMap(copy);
        }
        if (value instanceof java.util.List<?> nestedList) {
            java.util.ArrayList<Object> copy = new java.util.ArrayList<>(nestedList.size());
            for (Object item : nestedList) {
                copy.add(deepSnapshotValue(item));
            }
            return java.util.Collections.unmodifiableList(copy);
        }
        return value;
    }
}
