package org.pipelineframework.orchestrator;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * Authoritative per-step usage and telemetry fact measured strictly at the Coordinator boundary.
 * The exact same immutable record powers both real-time per-tenant execution budget enforcement and
 * external metering sinks without duplicating telemetry paths.
 */
public record StepUsageRecord(
    String idempotencyKey,
    String tenantId,
    Optional<String> scopeId,
    String pipelineId,
    String contractVersion,
    String releaseVersion,
    String executionId,
    int stepIndex,
    Optional<String> stepId,
    int attempt,
    String transitionKey,
    int transitions,
    long workerWallMs,
    OptionalInt workerMemoryMb,
    long workerMbMs,
    long requestPayloadBytes,
    long responsePayloadBytes,
    StepUsageStatus status,
    long finishedItemDelta,
    String usageWindowKey,
    long timestampEpochMs
) {
    /** Binary GiB-second unit in megabyte-milliseconds ({@code 1024 MiB * 1000 ms}). */
    public static final long MB_MS_PER_GB_SECOND = 1_024_000L;

    private static final DateTimeFormatter UTC_YEAR_MONTH =
        DateTimeFormatter.ofPattern("yyyy-MM").withZone(ZoneOffset.UTC);

    public StepUsageRecord {
        idempotencyKey = requireNonBlank(idempotencyKey, "idempotencyKey");
        tenantId = requireNonBlank(tenantId, "tenantId");
        scopeId = normalizeOptional(scopeId);
        pipelineId = requireNonBlank(pipelineId, "pipelineId");
        contractVersion = requireNonBlank(contractVersion, "contractVersion");
        releaseVersion = requireNonBlank(releaseVersion, "releaseVersion");
        executionId = requireNonBlank(executionId, "executionId");
        if (stepIndex < 0) {
            throw new IllegalArgumentException("stepIndex must be non-negative");
        }
        stepId = normalizeOptional(stepId);
        if (attempt < 0) {
            throw new IllegalArgumentException("attempt must be non-negative");
        }
        transitionKey = requireNonBlank(transitionKey, "transitionKey");
        if (transitions < 1) {
            throw new IllegalArgumentException("transitions must be >= 1");
        }
        if (workerWallMs < 0L) {
            throw new IllegalArgumentException("workerWallMs must be non-negative");
        }
        workerMemoryMb = Objects.requireNonNull(workerMemoryMb, "workerMemoryMb must not be null");
        if (workerMemoryMb.isPresent() && workerMemoryMb.getAsInt() <= 0) {
            throw new IllegalArgumentException("workerMemoryMb must be positive when present");
        }
        if (workerMbMs < 0L) {
            throw new IllegalArgumentException("workerMbMs must be non-negative");
        }
        if (requestPayloadBytes < 0L) {
            throw new IllegalArgumentException("requestPayloadBytes must be non-negative");
        }
        if (responsePayloadBytes < 0L) {
            throw new IllegalArgumentException("responsePayloadBytes must be non-negative");
        }
        status = Objects.requireNonNull(status, "status must not be null");
        if (finishedItemDelta < 0L) {
            throw new IllegalArgumentException("finishedItemDelta must be non-negative");
        }
        usageWindowKey = requireNonBlank(usageWindowKey, "usageWindowKey");
        if (timestampEpochMs < 0L) {
            throw new IllegalArgumentException("timestampEpochMs must be non-negative");
        }
    }

    /**
     * Convenience derived GB-seconds view of exact integer {@link #workerMbMs()}.
     *
     * @return worker compute consumption in GB-seconds
     */
    public double workerGbSeconds() {
        return (double) workerMbMs / (double) MB_MS_PER_GB_SECOND;
    }

    /**
     * Total payload bytes crossing the transition boundary (request + response).
     *
     * @return combined payload bytes
     */
    public long totalPayloadBytes() {
        return saturateAdd(requestPayloadBytes, responsePayloadBytes);
    }

    /**
     * Computes exact integer megabyte-milliseconds without floating-point rounding drift.
     *
     * @param workerWallMs Coordinator-measured wall time in milliseconds
     * @param memoryMb deployment-owned worker memory in MB (0 yields 0)
     * @return exact MB-ms, saturating at {@link Long#MAX_VALUE} on overflow
     */
    public static long computeWorkerMbMs(long workerWallMs, int memoryMb) {
        if (workerWallMs <= 0L || memoryMb <= 0) {
            return 0L;
        }
        long mem = memoryMb;
        if (workerWallMs > Long.MAX_VALUE / mem) {
            return Long.MAX_VALUE;
        }
        return workerWallMs * mem;
    }

    /**
     * Formats the canonical {@code CALENDAR_MONTH_UTC} usage window key ({@code yyyy-MM}) for an epoch instant.
     *
     * @param epochMs UTC epoch milliseconds
     * @return UTC year-month window key
     */
    public static String calendarMonthUtcWindow(long epochMs) {
        return UTC_YEAR_MONTH.format(Instant.ofEpochMilli(epochMs));
    }

    /**
     * Produces a deterministic, replay-safe SHA-256 idempotency key for a single step transition attempt.
     *
     * @param tenantId tenant identifier
     * @param executionId execution identifier
     * @param transitionKey transition identifier
     * @param attempt transition attempt number
     * @param phase distinct execution phase label (e.g. {@code "step-return"} or {@code "async-timeout"})
     * @return stable hex idempotency key
     */
    public static String deterministicIdempotencyKey(
        String tenantId,
        String executionId,
        String transitionKey,
        int attempt,
        String phase
    ) {
        String validTenantId = requireNonBlank(tenantId, "tenantId");
        String validExecutionId = requireNonBlank(executionId, "executionId");
        String validTransitionKey = requireNonBlank(transitionKey, "transitionKey");
        String validPhase = requireNonBlank(phase, "phase");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            updateLengthPrefixed(digest, validTenantId);
            updateLengthPrefixed(digest, validExecutionId);
            updateLengthPrefixed(digest, validTransitionKey);
            updateInt(digest, attempt);
            updateLengthPrefixed(digest, validPhase);
            return "step-usage:v1:" + HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private static void updateLengthPrefixed(MessageDigest digest, String value) {
        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        updateInt(digest, utf8.length);
        digest.update(utf8);
    }

    private static void updateInt(MessageDigest digest, int value) {
        digest.update((byte) (value >>> 24));
        digest.update((byte) (value >>> 16));
        digest.update((byte) (value >>> 8));
        digest.update((byte) value);
    }

    private static long saturateAdd(long a, long b) {
        long r = a + b;
        return r < 0L ? Long.MAX_VALUE : r;
    }

    private static Optional<String> normalizeOptional(Optional<String> value) {
        Objects.requireNonNull(value, "optional field must not be null");
        return value.map(String::trim).filter(s -> !s.isEmpty());
    }

    private static String requireNonBlank(String value, String name) {
        if (Objects.requireNonNull(value, name + " must not be null").isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
