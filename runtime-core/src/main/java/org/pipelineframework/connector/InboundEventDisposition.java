package org.pipelineframework.connector;

/** Transport-neutral admission outcome for one inbound event trigger delivery. */
public enum InboundEventDisposition {
    /** Event was authenticated, validated, mapped, and admitted as a new pipeline execution. */
    ACCEPTED,
    /** Event matched an already-admitted idempotency key; safe to acknowledge idempotently. */
    DUPLICATE,
    /** Event failed authentication or signature verification; reject (HTTP 401 / DLQ). */
    REJECTED_UNAUTHENTICATED,
    /** Event failed transport bounds, pinned schema validation, or mandatory idempotency extraction (HTTP 400 / DLQ). */
    REJECTED_INVALID,
    /** Transient store, admission, or authenticator failure; retryable (HTTP 503 / broker retry). */
    TEMPORARILY_UNAVAILABLE
}
