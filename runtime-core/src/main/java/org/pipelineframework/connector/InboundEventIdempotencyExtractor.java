package org.pipelineframework.connector;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Optional application-owned idempotency key extractor for inbound event triggers when a pinned
 * header, payload pointer, or CloudEvents {@code id} is absent or must be overridden explicitly.
 */
@FunctionalInterface
public interface InboundEventIdempotencyExtractor {
    Optional<String> extract(
        InboundEventRequest event,
        Map<String, List<String>> headers,
        byte[] body,
        Object canonicalPayload
    );
}
