package org.pipelineframework.orchestrator;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;

/**
 * Deterministic multi-tenant execution budget and safety policy enforced
 * at the Coordinator perimeter outside untrusted step code.
 * Empty optional bounds denote no tenant-specific limit (regional defaults/ceilings still apply).
 */
public record TenantBudgetPolicy(
    String tenantId,
    Optional<String> scopeId,
    TenantAdmissionState admissionState,
    OptionalLong maxWindowWorkerWallMs,
    OptionalLong maxWindowWorkerMbMs,
    OptionalLong maxWindowFinishedItems,
    OptionalLong maxWindowTransitions,
    OptionalInt maxStepsPerExecution,
    OptionalInt maxRetriesPerStep,
    OptionalInt maxConsecutiveFailures,
    Optional<Duration> consecutiveFailurePauseDuration,
    OptionalInt maxInFlightTransitions,
    Optional<Duration> maxStepTimeout,
    OptionalInt maxTransitionPayloadBytes,
    OptionalInt defaultWorkerMemoryMb
) {
    public TenantBudgetPolicy {
        tenantId = requireNonBlank(tenantId, "tenantId");
        scopeId = Objects.requireNonNull(scopeId, "scopeId must not be null")
            .map(String::trim)
            .filter(s -> !s.isEmpty());
        admissionState = Objects.requireNonNull(admissionState, "admissionState must not be null");
        maxWindowWorkerWallMs = requirePositiveLong(maxWindowWorkerWallMs, "maxWindowWorkerWallMs");
        maxWindowWorkerMbMs = requirePositiveLong(maxWindowWorkerMbMs, "maxWindowWorkerMbMs");
        maxWindowFinishedItems = requirePositiveLong(maxWindowFinishedItems, "maxWindowFinishedItems");
        maxWindowTransitions = requirePositiveLong(maxWindowTransitions, "maxWindowTransitions");
        maxStepsPerExecution = requirePositiveInt(maxStepsPerExecution, "maxStepsPerExecution");
        maxRetriesPerStep = requireNonNegativeInt(maxRetriesPerStep, "maxRetriesPerStep");
        maxConsecutiveFailures = requirePositiveInt(maxConsecutiveFailures, "maxConsecutiveFailures");
        consecutiveFailurePauseDuration = requirePositiveDuration(
            consecutiveFailurePauseDuration, "consecutiveFailurePauseDuration");
        maxInFlightTransitions = requirePositiveInt(maxInFlightTransitions, "maxInFlightTransitions");
        maxStepTimeout = requirePositiveDuration(maxStepTimeout, "maxStepTimeout");
        maxTransitionPayloadBytes = requirePositiveInt(maxTransitionPayloadBytes, "maxTransitionPayloadBytes");
        defaultWorkerMemoryMb = requirePositiveInt(defaultWorkerMemoryMb, "defaultWorkerMemoryMb");
    }

    /**
     * Returns an active, unbounded policy for a tenant.
     *
     * @param tenantId tenant identifier
     * @return unbounded active policy
     */
    public static TenantBudgetPolicy unbounded(String tenantId) {
        return builder(tenantId).build();
    }

    /**
     * Starts a builder for a tenant budget policy.
     *
     * @param tenantId tenant identifier
     * @return policy builder
     */
    public static Builder builder(String tenantId) {
        return new Builder(tenantId);
    }

    public static final class Builder {
        private final String tenantId;
        private Optional<String> scopeId = Optional.empty();
        private TenantAdmissionState admissionState = TenantAdmissionState.ACTIVE;
        private OptionalLong maxWindowWorkerWallMs = OptionalLong.empty();
        private OptionalLong maxWindowWorkerMbMs = OptionalLong.empty();
        private OptionalLong maxWindowFinishedItems = OptionalLong.empty();
        private OptionalLong maxWindowTransitions = OptionalLong.empty();
        private OptionalInt maxStepsPerExecution = OptionalInt.empty();
        private OptionalInt maxRetriesPerStep = OptionalInt.empty();
        private OptionalInt maxConsecutiveFailures = OptionalInt.empty();
        private Optional<Duration> consecutiveFailurePauseDuration = Optional.empty();
        private OptionalInt maxInFlightTransitions = OptionalInt.empty();
        private Optional<Duration> maxStepTimeout = Optional.empty();
        private OptionalInt maxTransitionPayloadBytes = OptionalInt.empty();
        private OptionalInt defaultWorkerMemoryMb = OptionalInt.empty();

        private Builder(String tenantId) {
            this.tenantId = requireNonBlank(tenantId, "tenantId");
        }

        public Builder scopeId(Optional<String> scopeId) {
            this.scopeId = Objects.requireNonNull(scopeId, "scopeId must not be null");
            return this;
        }

        public Builder admissionState(TenantAdmissionState admissionState) {
            this.admissionState = Objects.requireNonNull(admissionState, "admissionState must not be null");
            return this;
        }

        public Builder maxWindowWorkerWallMs(long value) {
            this.maxWindowWorkerWallMs = OptionalLong.of(value);
            return this;
        }

        public Builder maxWindowWorkerWallMs(OptionalLong value) {
            this.maxWindowWorkerWallMs = Objects.requireNonNull(value, "maxWindowWorkerWallMs must not be null");
            return this;
        }

        public Builder maxWindowWorkerMbMs(long value) {
            this.maxWindowWorkerMbMs = OptionalLong.of(value);
            return this;
        }

        public Builder maxWindowWorkerMbMs(OptionalLong value) {
            this.maxWindowWorkerMbMs = Objects.requireNonNull(value, "maxWindowWorkerMbMs must not be null");
            return this;
        }

        public Builder maxWindowWorkerGbSeconds(long gbSeconds) {
            if (gbSeconds <= 0L) {
                throw new IllegalArgumentException("gbSeconds must be positive");
            }
            long mbMs = gbSeconds > Long.MAX_VALUE / StepUsageRecord.MB_MS_PER_GB_SECOND
                ? Long.MAX_VALUE
                : gbSeconds * StepUsageRecord.MB_MS_PER_GB_SECOND;
            this.maxWindowWorkerMbMs = OptionalLong.of(mbMs);
            return this;
        }

        public Builder maxWindowFinishedItems(long value) {
            this.maxWindowFinishedItems = OptionalLong.of(value);
            return this;
        }

        public Builder maxWindowFinishedItems(OptionalLong value) {
            this.maxWindowFinishedItems = Objects.requireNonNull(value, "maxWindowFinishedItems must not be null");
            return this;
        }

        public Builder maxWindowTransitions(long value) {
            this.maxWindowTransitions = OptionalLong.of(value);
            return this;
        }

        public Builder maxWindowTransitions(OptionalLong value) {
            this.maxWindowTransitions = Objects.requireNonNull(value, "maxWindowTransitions must not be null");
            return this;
        }

        public Builder maxStepsPerExecution(int value) {
            this.maxStepsPerExecution = OptionalInt.of(value);
            return this;
        }

        public Builder maxStepsPerExecution(OptionalInt value) {
            this.maxStepsPerExecution = Objects.requireNonNull(value, "maxStepsPerExecution must not be null");
            return this;
        }

        public Builder maxRetriesPerStep(int value) {
            this.maxRetriesPerStep = OptionalInt.of(value);
            return this;
        }

        public Builder maxRetriesPerStep(OptionalInt value) {
            this.maxRetriesPerStep = Objects.requireNonNull(value, "maxRetriesPerStep must not be null");
            return this;
        }

        public Builder maxConsecutiveFailures(int value) {
            this.maxConsecutiveFailures = OptionalInt.of(value);
            return this;
        }

        public Builder maxConsecutiveFailures(OptionalInt value) {
            this.maxConsecutiveFailures = Objects.requireNonNull(value, "maxConsecutiveFailures must not be null");
            return this;
        }

        public Builder consecutiveFailurePauseDuration(Duration value) {
            this.consecutiveFailurePauseDuration = Optional.of(Objects.requireNonNull(value));
            return this;
        }

        public Builder consecutiveFailurePauseDuration(Optional<Duration> value) {
            this.consecutiveFailurePauseDuration = Objects.requireNonNull(value);
            return this;
        }

        public Builder maxInFlightTransitions(int value) {
            this.maxInFlightTransitions = OptionalInt.of(value);
            return this;
        }

        public Builder maxInFlightTransitions(OptionalInt value) {
            this.maxInFlightTransitions = Objects.requireNonNull(value, "maxInFlightTransitions must not be null");
            return this;
        }

        public Builder maxStepTimeout(Duration value) {
            this.maxStepTimeout = Optional.of(Objects.requireNonNull(value));
            return this;
        }

        public Builder maxStepTimeout(Optional<Duration> value) {
            this.maxStepTimeout = Objects.requireNonNull(value);
            return this;
        }

        public Builder maxTransitionPayloadBytes(int value) {
            this.maxTransitionPayloadBytes = OptionalInt.of(value);
            return this;
        }

        public Builder maxTransitionPayloadBytes(OptionalInt value) {
            this.maxTransitionPayloadBytes = Objects.requireNonNull(
                value, "maxTransitionPayloadBytes must not be null");
            return this;
        }

        public Builder defaultWorkerMemoryMb(int value) {
            this.defaultWorkerMemoryMb = OptionalInt.of(value);
            return this;
        }

        public Builder defaultWorkerMemoryMb(OptionalInt value) {
            this.defaultWorkerMemoryMb = Objects.requireNonNull(value, "defaultWorkerMemoryMb must not be null");
            return this;
        }

        public TenantBudgetPolicy build() {
            return new TenantBudgetPolicy(
                tenantId,
                scopeId,
                admissionState,
                maxWindowWorkerWallMs,
                maxWindowWorkerMbMs,
                maxWindowFinishedItems,
                maxWindowTransitions,
                maxStepsPerExecution,
                maxRetriesPerStep,
                maxConsecutiveFailures,
                consecutiveFailurePauseDuration,
                maxInFlightTransitions,
                maxStepTimeout,
                maxTransitionPayloadBytes,
                defaultWorkerMemoryMb);
        }
    }

    private static OptionalLong requirePositiveLong(OptionalLong value, String name) {
        Objects.requireNonNull(value, name + " must not be null");
        if (value.isPresent() && value.getAsLong() <= 0L) {
            throw new IllegalArgumentException(name + " must be positive when present");
        }
        return value;
    }

    private static OptionalInt requirePositiveInt(OptionalInt value, String name) {
        Objects.requireNonNull(value, name + " must not be null");
        if (value.isPresent() && value.getAsInt() <= 0) {
            throw new IllegalArgumentException(name + " must be positive when present");
        }
        return value;
    }

    private static OptionalInt requireNonNegativeInt(OptionalInt value, String name) {
        Objects.requireNonNull(value, name + " must not be null");
        if (value.isPresent() && value.getAsInt() < 0) {
            throw new IllegalArgumentException(name + " must be non-negative when present");
        }
        return value;
    }

    private static Optional<Duration> requirePositiveDuration(Optional<Duration> value, String name) {
        Objects.requireNonNull(value, name + " must not be null");
        if (value.isPresent() && (value.get().isZero() || value.get().isNegative())) {
            throw new IllegalArgumentException(name + " must be positive when present");
        }
        return value;
    }

    private static String requireNonBlank(String value, String name) {
        if (Objects.requireNonNull(value, name + " must not be null").isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
