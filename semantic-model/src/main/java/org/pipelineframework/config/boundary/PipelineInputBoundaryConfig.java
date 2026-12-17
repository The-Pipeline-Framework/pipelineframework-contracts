package org.pipelineframework.config.boundary;

/**
 * Input boundary configuration for a pipeline.
 *
 * @param subscription reliable checkpoint subscription settings
 * @param object object source admission settings
 * @param event inbound event trigger settings (AsyncAPI receive / OpenAPI 3.1 webhook)
 */
public record PipelineInputBoundaryConfig(
    PipelineSubscriptionConfig subscription,
    PipelineObjectInputConfig object,
    PipelineEventInputConfig event
) {
    public PipelineInputBoundaryConfig(PipelineSubscriptionConfig subscription) {
        this(subscription, null, null);
    }

    public PipelineInputBoundaryConfig(PipelineSubscriptionConfig subscription, PipelineObjectInputConfig object) {
        this(subscription, object, null);
    }

    public static PipelineInputBoundaryConfig ofEvent(PipelineEventInputConfig event) {
        return new PipelineInputBoundaryConfig(null, null, event);
    }

    public PipelineInputBoundaryConfig {
        int present = (subscription != null ? 1 : 0) + (object != null ? 1 : 0) + (event != null ? 1 : 0);
        if (present > 1) {
            throw new IllegalArgumentException(
                "pipeline input boundary cannot declare more than one of subscription, object, or event");
        }
        if (present == 0) {
            throw new IllegalArgumentException(
                "pipeline input boundary must declare exactly one of subscription, object, or event");
        }
    }
}
