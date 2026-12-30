package org.pipelineframework.runtime.core.resilience;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Thread-safe in-memory implementation of {@link SharedCircuitStateStore} preserving the exact state
 * transitions, policy-fingerprint validation, half-open probe leasing, and proactive maintenance
 * hold semantics of the durable DynamoDB store.
 */
public final class InMemorySharedCircuitStateStore implements SharedCircuitStateStore {
    private final Clock clock;
    private final ConcurrentMap<CircuitIdentity, CircuitEntry> circuits = new ConcurrentHashMap<>();

    public InMemorySharedCircuitStateStore() {
        this(Clock.systemUTC());
    }

    public InMemorySharedCircuitStateStore(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Override
    public CompletionStage<SharedCircuitSnapshot> read(CircuitIdentity identity, CircuitPolicy policy) {
        return read(identity, policy, clock.instant());
    }

    @Override
    public CompletionStage<SharedCircuitSnapshot> read(
        CircuitIdentity identity,
        CircuitPolicy policy,
        Instant now
    ) {
        Objects.requireNonNull(identity, "identity must not be null");
        Objects.requireNonNull(policy, "policy must not be null");
        Objects.requireNonNull(now, "now must not be null");
        CircuitEntry entry = circuits.computeIfAbsent(identity, ignored -> new CircuitEntry());
        synchronized (entry) {
            try {
                validatePolicyFingerprint(identity, entry, policy);
                reconcileExpiredHold(entry, now);
                return CompletableFuture.completedFuture(entry.snapshot);
            } catch (RuntimeException error) {
                return CompletableFuture.failedFuture(error);
            }
        }
    }

    @Override
    public CompletionStage<SharedCircuitSnapshot> readState(CircuitIdentity identity, Instant now) {
        Objects.requireNonNull(identity, "identity must not be null");
        Objects.requireNonNull(now, "now must not be null");
        CircuitEntry entry = circuits.get(identity);
        if (entry == null) {
            return CompletableFuture.completedFuture(SharedCircuitSnapshot.closed());
        }
        synchronized (entry) {
            reconcileExpiredHold(entry, now);
            return CompletableFuture.completedFuture(entry.snapshot);
        }
    }

    @Override
    public CompletionStage<SharedCircuitSnapshot> placeMaintenanceHold(
        CircuitIdentity identity,
        SharedCircuitHoldRequest request,
        Instant now
    ) {
        Objects.requireNonNull(identity, "identity must not be null");
        Objects.requireNonNull(request, "request must not be null");
        Objects.requireNonNull(now, "now must not be null");
        Instant nowMillis = now.truncatedTo(ChronoUnit.MILLIS);
        CircuitEntry entry = circuits.computeIfAbsent(identity, ignored -> new CircuitEntry());
        synchronized (entry) {
            reconcileExpiredHold(entry, nowMillis);
            Instant expiresAt = nowMillis.plus(request.ttl()).truncatedTo(ChronoUnit.MILLIS);
            if (!expiresAt.isAfter(nowMillis)) {
                expiresAt = nowMillis.plusMillis(1L);
            }
            if (entry.snapshot.status() == SharedCircuitStatus.HELD) {
                SharedCircuitHold active = entry.snapshot.hold().orElseThrow();
                if (!active.holdId().equals(request.holdId())) {
                    return CompletableFuture.failedFuture(new SharedCircuitHoldConflictException(
                        "Circuit '" + identity.value() + "' is already under maintenance hold '" + active.holdId() + "'"));
                }
                Instant renewedExpiry = expiresAt.isAfter(active.expiresAt()) ? expiresAt : active.expiresAt();
                Optional<Instant> requestedCeiling = request.maxCumulativeDuration()
                    .map(limit -> active.heldAt().plus(limit).truncatedTo(ChronoUnit.MILLIS));
                Optional<Instant> effectiveCeiling = tighterCeiling(entry.holdMaxExpiresAt, requestedCeiling);
                if (effectiveCeiling.isPresent() && renewedExpiry.isAfter(effectiveCeiling.orElseThrow())) {
                    return CompletableFuture.failedFuture(new IllegalArgumentException(
                        "Maintenance hold renewal for '" + identity.value()
                            + "' exceeds maximum cumulative hold duration"));
                }
                SharedCircuitHold renewed = new SharedCircuitHold(
                    active.holdId(),
                    request.owner(),
                    request.reason(),
                    active.heldAt(),
                    renewedExpiry);
                entry.holdMaxExpiresAt = effectiveCeiling;
                entry.snapshot = new SharedCircuitSnapshot(
                    SharedCircuitStatus.HELD,
                    entry.snapshot.epoch(),
                    entry.snapshot.version() + 1L,
                    renewedExpiry,
                    Optional.of(renewed));
                return CompletableFuture.completedFuture(entry.snapshot);
            }
            SharedCircuitHold hold = new SharedCircuitHold(
                request.holdId(),
                request.owner(),
                request.reason(),
                nowMillis,
                expiresAt);
            entry.holdMaxExpiresAt = request.maxCumulativeDuration()
                .map(limit -> nowMillis.plus(limit).truncatedTo(ChronoUnit.MILLIS));
            entry.failureEvents.clear();
            entry.probes.clear();
            entry.snapshot = new SharedCircuitSnapshot(
                SharedCircuitStatus.HELD,
                entry.snapshot.epoch() + 1L,
                entry.snapshot.version() + 1L,
                expiresAt,
                Optional.of(hold));
            return CompletableFuture.completedFuture(entry.snapshot);
        }
    }

    @Override
    public CompletionStage<SharedCircuitSnapshot> releaseMaintenanceHold(
        CircuitIdentity identity,
        Optional<String> expectedHoldId,
        Instant now
    ) {
        Objects.requireNonNull(identity, "identity must not be null");
        Objects.requireNonNull(expectedHoldId, "expectedHoldId must not be null");
        Optional<String> normalizedExpected;
        if (expectedHoldId.isPresent()) {
            String trimmed = expectedHoldId.orElseThrow().trim();
            if (trimmed.isEmpty()) {
                return CompletableFuture.failedFuture(
                    new IllegalArgumentException("expectedHoldId must not be blank when present"));
            }
            normalizedExpected = Optional.of(trimmed);
        } else {
            normalizedExpected = Optional.empty();
        }
        Objects.requireNonNull(now, "now must not be null");
        CircuitEntry entry = circuits.get(identity);
        if (entry == null) {
            return CompletableFuture.completedFuture(SharedCircuitSnapshot.closed());
        }
        synchronized (entry) {
            reconcileExpiredHold(entry, now);
            if (entry.snapshot.status() != SharedCircuitStatus.HELD) {
                return CompletableFuture.completedFuture(entry.snapshot);
            }
            SharedCircuitHold active = entry.snapshot.hold().orElseThrow();
            if (normalizedExpected.isPresent() && !active.holdId().equals(normalizedExpected.orElseThrow())) {
                return CompletableFuture.failedFuture(new SharedCircuitHoldConflictException(
                    "Circuit '" + identity.value() + "' is held by '" + active.holdId()
                        + "', not '" + normalizedExpected.orElseThrow() + "'"));
            }
            entry.holdMaxExpiresAt = Optional.empty();
            entry.failureEvents.clear();
            entry.probes.clear();
            entry.snapshot = new SharedCircuitSnapshot(
                SharedCircuitStatus.CLOSED,
                entry.snapshot.epoch() + 1L,
                entry.snapshot.version() + 1L,
                Instant.MIN,
                Optional.empty());
            return CompletableFuture.completedFuture(entry.snapshot);
        }
    }

    @Override
    public CompletionStage<SharedCircuitSnapshot> recordHealthFailures(
        CircuitIdentity identity,
        CircuitPolicy policy,
        int failures,
        Instant observedAt
    ) {
        Objects.requireNonNull(identity, "identity must not be null");
        Objects.requireNonNull(policy, "policy must not be null");
        Objects.requireNonNull(observedAt, "observedAt must not be null");
        if (failures < 1) {
            return read(identity, policy, observedAt);
        }
        CircuitEntry entry = circuits.computeIfAbsent(identity, ignored -> new CircuitEntry());
        synchronized (entry) {
            try {
                validatePolicyFingerprint(identity, entry, policy);
            } catch (RuntimeException error) {
                return CompletableFuture.failedFuture(error);
            }
            reconcileExpiredHold(entry, observedAt);
            if (entry.snapshot.status() != SharedCircuitStatus.CLOSED) {
                return CompletableFuture.completedFuture(entry.snapshot);
            }
            validateAndBindPolicyFingerprint(identity, entry, policy);
            pruneFailureEvents(entry.failureEvents, policy, observedAt);
            entry.failureEvents.addLast(new FailureEvent(observedAt, failures));
            long totalFailures = 0L;
            for (FailureEvent event : entry.failureEvents) {
                totalFailures += event.count();
            }
            if (totalFailures >= policy.failureThreshold()) {
                entry.failureEvents.clear();
                entry.snapshot = new SharedCircuitSnapshot(
                    SharedCircuitStatus.OPEN,
                    entry.snapshot.epoch() + 1L,
                    entry.snapshot.version() + 1L,
                    observedAt.plus(policy.openDuration()),
                    Optional.empty());
            } else {
                entry.snapshot = new SharedCircuitSnapshot(
                    SharedCircuitStatus.CLOSED,
                    entry.snapshot.epoch(),
                    entry.snapshot.version() + 1L,
                    Instant.MIN,
                    Optional.empty());
            }
            return CompletableFuture.completedFuture(entry.snapshot);
        }
    }

    @Override
    public CompletionStage<SharedCircuitProbeDecision> acquireHalfOpenProbe(
        CircuitIdentity identity,
        CircuitPolicy policy,
        String owner,
        Instant now
    ) {
        Objects.requireNonNull(identity, "identity must not be null");
        Objects.requireNonNull(policy, "policy must not be null");
        Objects.requireNonNull(owner, "owner must not be null");
        Objects.requireNonNull(now, "now must not be null");
        CircuitEntry entry = circuits.computeIfAbsent(identity, ignored -> new CircuitEntry());
        synchronized (entry) {
            try {
                validatePolicyFingerprint(identity, entry, policy);
            } catch (RuntimeException error) {
                return CompletableFuture.failedFuture(error);
            }
            reconcileExpiredHold(entry, now);
            if (entry.snapshot.status() == SharedCircuitStatus.HELD) {
                return CompletableFuture.completedFuture(new SharedCircuitProbeDecision(
                    entry.snapshot, Optional.empty(), entry.snapshot.openUntil()));
            }
            if (entry.snapshot.status() == SharedCircuitStatus.CLOSED) {
                return CompletableFuture.completedFuture(new SharedCircuitProbeDecision(
                    entry.snapshot, Optional.empty(), now));
            }
            if (entry.snapshot.status() == SharedCircuitStatus.OPEN && now.isBefore(entry.snapshot.openUntil())) {
                return CompletableFuture.completedFuture(new SharedCircuitProbeDecision(
                    entry.snapshot, Optional.empty(), entry.snapshot.openUntil()));
            }
            validateAndBindPolicyFingerprint(identity, entry, policy);
            if (entry.snapshot.status() == SharedCircuitStatus.OPEN) {
                entry.probes.clear();
                entry.snapshot = new SharedCircuitSnapshot(
                    SharedCircuitStatus.HALF_OPEN,
                    entry.snapshot.epoch() + 1L,
                    entry.snapshot.version() + 1L,
                    Instant.MIN,
                    Optional.empty());
            }
            for (int slot = 0; slot < policy.halfOpenMaxPermits(); slot++) {
                SharedCircuitProbe existing = entry.probes.get(slot);
                if (existing == null || existing.epoch() != entry.snapshot.epoch() || !existing.expiresAt().isAfter(now)) {
                    SharedCircuitProbe probe = new SharedCircuitProbe(
                        entry.snapshot.epoch(),
                        slot,
                        UUID.randomUUID().toString(),
                        now.plus(policy.halfOpenProbeLeaseDuration()));
                    entry.probes.put(slot, probe);
                    return CompletableFuture.completedFuture(new SharedCircuitProbeDecision(
                        entry.snapshot, Optional.of(probe), now));
                }
            }
            Optional<Instant> earliestExpiry = entry.probes.values().stream()
                .filter(probe -> probe.epoch() == entry.snapshot.epoch() && probe.expiresAt().isAfter(now))
                .map(SharedCircuitProbe::expiresAt)
                .min(Instant::compareTo);
            Instant retryAfter = now.plus(policy.halfOpenRetryDelay());
            Instant notBefore = earliestExpiry.filter(expiry -> expiry.isAfter(retryAfter)).orElse(retryAfter);
            return CompletableFuture.completedFuture(new SharedCircuitProbeDecision(
                entry.snapshot, Optional.empty(), notBefore));
        }
    }

    @Override
    public CompletionStage<Void> completeProbe(
        CircuitIdentity identity,
        CircuitPolicy policy,
        SharedCircuitProbe probe,
        CircuitOutcome outcome,
        Instant completedAt
    ) {
        Objects.requireNonNull(identity, "identity must not be null");
        Objects.requireNonNull(policy, "policy must not be null");
        Objects.requireNonNull(probe, "probe must not be null");
        Objects.requireNonNull(outcome, "outcome must not be null");
        Objects.requireNonNull(completedAt, "completedAt must not be null");
        CircuitEntry entry = circuits.get(identity);
        if (entry == null) {
            return CompletableFuture.completedFuture(null);
        }
        synchronized (entry) {
            if (entry.snapshot.status() != SharedCircuitStatus.HALF_OPEN
                || entry.snapshot.epoch() != probe.epoch()) {
                return CompletableFuture.completedFuture(null);
            }
            SharedCircuitProbe active = entry.probes.get(probe.slot());
            if (active == null || !active.leaseToken().equals(probe.leaseToken())) {
                return CompletableFuture.completedFuture(null);
            }
            if (outcome == CircuitOutcome.NEUTRAL) {
                entry.probes.remove(probe.slot());
                return CompletableFuture.completedFuture(null);
            }
            if (completedAt.isAfter(active.expiresAt())) {
                return CompletableFuture.completedFuture(null);
            }
            entry.probes.remove(probe.slot());
            if (outcome == CircuitOutcome.SUCCESS) {
                entry.failureEvents.clear();
                entry.probes.clear();
                entry.snapshot = new SharedCircuitSnapshot(
                    SharedCircuitStatus.CLOSED,
                    entry.snapshot.epoch() + 1L,
                    entry.snapshot.version() + 1L,
                    Instant.MIN,
                    Optional.empty());
            } else if (outcome == CircuitOutcome.HEALTH_FAILURE) {
                entry.probes.clear();
                entry.snapshot = new SharedCircuitSnapshot(
                    SharedCircuitStatus.OPEN,
                    entry.snapshot.epoch() + 1L,
                    entry.snapshot.version() + 1L,
                    completedAt.plus(policy.openDuration()),
                    Optional.empty());
            }
            return CompletableFuture.completedFuture(null);
        }
    }

    private static void reconcileExpiredHold(CircuitEntry entry, Instant now) {
        if (entry.snapshot.status() == SharedCircuitStatus.HELD && !now.isBefore(entry.snapshot.openUntil())) {
            entry.holdMaxExpiresAt = Optional.empty();
            entry.failureEvents.clear();
            entry.probes.clear();
            entry.snapshot = new SharedCircuitSnapshot(
                SharedCircuitStatus.CLOSED,
                entry.snapshot.epoch() + 1L,
                entry.snapshot.version() + 1L,
                Instant.MIN,
                Optional.empty());
        }
    }

    private static Optional<Instant> tighterCeiling(Optional<Instant> first, Optional<Instant> second) {
        if (first.isEmpty()) {
            return second;
        }
        if (second.isEmpty()) {
            return first;
        }
        Instant firstInstant = first.orElseThrow();
        Instant secondInstant = second.orElseThrow();
        return Optional.of(firstInstant.isBefore(secondInstant) ? firstInstant : secondInstant);
    }

    private static void validatePolicyFingerprint(
        CircuitIdentity identity,
        CircuitEntry entry,
        CircuitPolicy policy
    ) {
        String expected = fingerprint(policy);
        if (!entry.fingerprint.isEmpty() && !entry.fingerprint.equals(expected)) {
            throw new IllegalStateException("Shared circuit policy fingerprint mismatch for " + identity.value());
        }
    }

    private static void validateAndBindPolicyFingerprint(
        CircuitIdentity identity,
        CircuitEntry entry,
        CircuitPolicy policy
    ) {
        String expected = fingerprint(policy);
        if (entry.fingerprint.isEmpty()) {
            entry.fingerprint = expected;
        } else if (!entry.fingerprint.equals(expected)) {
            throw new IllegalStateException("Shared circuit policy fingerprint mismatch for " + identity.value());
        }
    }

    private static void pruneFailureEvents(Deque<FailureEvent> events, CircuitPolicy policy, Instant now) {
        Instant cutoff = now.minus(policy.failureWindow());
        events.removeIf(event -> event.observedAt().isBefore(cutoff) || event.count() <= 0);
    }

    private static String fingerprint(CircuitPolicy policy) {
        String value = policy.requiredScope() + "|" + policy.failureThreshold() + "|" + policy.failureWindow()
            + "|" + policy.openDuration() + "|" + policy.halfOpenMaxPermits() + "|"
            + policy.halfOpenRetryDelay() + "|" + policy.halfOpenProbeLeaseDuration();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(digest.length * 2);
            for (byte valueByte : digest) {
                result.append(String.format("%02x", valueByte));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private record FailureEvent(Instant observedAt, int count) {
    }

    private static final class CircuitEntry {
        private SharedCircuitSnapshot snapshot = SharedCircuitSnapshot.closed();
        private String fingerprint = "";
        private Optional<Instant> holdMaxExpiresAt = Optional.empty();
        private final Deque<FailureEvent> failureEvents = new ArrayDeque<>();
        private final Map<Integer, SharedCircuitProbe> probes = new HashMap<>();
    }
}
