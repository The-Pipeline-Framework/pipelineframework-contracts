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
    Map<String, Object> parallel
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
        deferredCompletion = deferredCompletion == null ? Map.of() : Map.copyOf(deferredCompletion);
        paging = paging == null ? Map.of() : Map.copyOf(paging);
        inlineExpression = inlineExpression == null ? Map.of() : Map.copyOf(inlineExpression);
        parallel = parallel == null ? Map.of() : Map.copyOf(parallel);
    }
}
