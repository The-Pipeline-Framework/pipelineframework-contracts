package org.pipelineframework.runtime.core.resilience;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Bounded-staleness shared dependency circuit admission.
 *
 * <p>CLOSED admissions use a fresh local snapshot. OPEN and HELD visibility are therefore bounded by
 * the configured staleness interval; transitions and HALF_OPEN leases always use the store authority.
 * Proactive HELD state strictly suppresses HALF_OPEN probes until explicitly released or until its
 * fail-safe lease expires, and cached HELD expiry always re-reads authoritatively so renewed holds
 * cannot leak calls. Store failures never degrade a shared policy to process-local protection.</p>
 */
public final class SharedCircuitBreaker implements CircuitBreaker, SharedCircuitMaintenanceSupport {
    private static final Duration DEFAULT_MAINTENANCE_RETRY_DELAY = Duration.ofSeconds(3);

    private final SharedCircuitStateStore store;
    private final Clock clock;
    private final Duration maxStateStaleness;
    private final Duration backendRetryDelay;
    private final Duration maintenanceRetryDelay;
    private final String owner;
    private final CircuitBreakerListener listener;
    private final ConcurrentMap<CircuitIdentity, CachedSnapshot> identityStates = new ConcurrentHashMap<>();
    private final ConcurrentMap<CacheKey, Instant> validatedPolicies = new ConcurrentHashMap<>();
    private final ConcurrentMap<CacheKey, FailureFlush> failureFlushes = new ConcurrentHashMap<>();
    private final Object failureFlushLock = new Object();

    public SharedCircuitBreaker(
        SharedCircuitStateStore store,
        Clock clock,
        Duration maxStateStaleness,
        Duration backendRetryDelay,
        CircuitBreakerListener listener
    ) {
        this(store, clock, maxStateStaleness, backendRetryDelay, DEFAULT_MAINTENANCE_RETRY_DELAY, listener);
    }

    public SharedCircuitBreaker(
        SharedCircuitStateStore store,
        Clock clock,
        Duration maxStateStaleness,
        Duration backendRetryDelay,
        Duration maintenanceRetryDelay,
        CircuitBreakerListener listener
    ) {
        this.store = Objects.requireNonNull(store, "store must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.maxStateStaleness = positive(maxStateStaleness, "maxStateStaleness");
        this.backendRetryDelay = positive(backendRetryDelay, "backendRetryDelay");
        this.maintenanceRetryDelay = positive(maintenanceRetryDelay, "maintenanceRetryDelay");
        this.listener = Objects.requireNonNull(listener, "listener must not be null");
        this.owner = UUID.randomUUID().toString();
    }

    @Override
    public CompletionStage<CircuitDecision> acquire(CircuitIdentity identity, CircuitPolicy policy) {
        Objects.requireNonNull(identity, "identity must not be null");
        Objects.requireNonNull(policy, "policy must not be null");
        if (policy.requiredScope() != CircuitScope.SHARED_DEPENDENCY) {
            return CompletableFuture.failedFuture(new IllegalArgumentException(
                "SharedCircuitBreaker only guarantees " + CircuitScope.SHARED_DEPENDENCY));
        }
        CacheKey key = new CacheKey(identity, policy);
        Instant startedAt = clock.instant();
        CachedSnapshot cached = identityStates.get(identity);
        Instant validatedAt = validatedPolicies.get(key);
        if (validatedAt != null
            && !validatedAt.plus(maxStateStaleness).isBefore(startedAt)
            && cached != null
            && isUsableCachedSnapshot(cached, startedAt)) {
            return decisionForSnapshot(key, cached.snapshot(), startedAt);
        }
        long readGen = currentGeneration(identity);
        CompletionStage<SharedCircuitSnapshot> readStage;
        try {
            readStage = store.read(identity, policy, startedAt);
        } catch (RuntimeException error) {
            return CompletableFuture.completedFuture(unavailable(identity, startedAt));
        }
        if (readStage == null) {
            return CompletableFuture.completedFuture(unavailable(identity, startedAt));
        }
        return readStage
            .thenCompose(snapshot -> {
                validatedPolicies.merge(key, startedAt, (a, b) -> a.isAfter(b) ? a : b);
                CachedSnapshot effective = reconcile(identity, snapshot, startedAt, readGen);
                Instant decisionNow = clock.instant();
                if (effective.snapshot().status() == SharedCircuitStatus.CLOSED
                    && !effective.isFresh(decisionNow, maxStateStaleness)) {
                    return CompletableFuture.completedFuture(unavailable(identity, decisionNow));
                }
                return decisionForSnapshot(key, effective.snapshot(), decisionNow);
            })
            .exceptionally(error -> unavailable(identity, clock.instant()));
    }

    /**
     * Checks whether {@code identity} is currently under an active proactive maintenance hold without
     * acquiring a permit, starting a half-open probe, or requiring a {@link CircuitPolicy}.
     *
     * @return {@link Optional#empty()} when no active maintenance hold applies, a
     *         {@link CircuitDecision.Rejected} with {@link CircuitOpenReason#MAINTENANCE_HOLD} when
     *         held, or {@link CircuitDecision.Unavailable} if the shared authority cannot be safely read
     */
    @Override
    public CompletionStage<Optional<CircuitDecision>> checkMaintenanceHold(CircuitIdentity identity) {
        Objects.requireNonNull(identity, "identity must not be null");
        Instant startedAt = clock.instant();
        CachedSnapshot cached = identityStates.get(identity);
        if (cached != null && isUsableCachedSnapshot(cached, startedAt)) {
            return CompletableFuture.completedFuture(holdDecisionForSnapshot(identity, cached.snapshot(), startedAt));
        }
        long readGen = currentGeneration(identity);
        CompletionStage<SharedCircuitSnapshot> readStage;
        try {
            readStage = store.readState(identity, startedAt);
        } catch (RuntimeException error) {
            return CompletableFuture.completedFuture(Optional.of(unavailable(identity, startedAt)));
        }
        if (readStage == null) {
            return CompletableFuture.completedFuture(Optional.of(unavailable(identity, startedAt)));
        }
        return readStage
            .thenApply(snapshot -> {
                CachedSnapshot effective = reconcile(identity, snapshot, startedAt, readGen);
                Instant decisionNow = clock.instant();
                if (effective.snapshot().status() != SharedCircuitStatus.HELD
                    && !effective.isFresh(decisionNow, maxStateStaleness)) {
                    return Optional.<CircuitDecision>of(unavailable(identity, decisionNow));
                }
                return holdDecisionForSnapshot(identity, effective.snapshot(), decisionNow);
            })
            .exceptionally(error -> Optional.of(unavailable(identity, clock.instant())));
    }

    /**
     * Invalidates local freshness for {@code identity} while preserving monotonic epoch/version floors.
     */
    public void invalidate(CircuitIdentity identity) {
        Objects.requireNonNull(identity, "identity must not be null");
        validatedPolicies.keySet().removeIf(key -> key.identity().equals(identity));
        identityStates.compute(identity, (ignored, previous) -> previous == null
            ? new CachedSnapshot(SharedCircuitSnapshot.closed(), Instant.MIN, false, 1L)
            : new CachedSnapshot(previous.snapshot(), Instant.MIN, false, previous.invalidationGen() + 1L));
    }

    @Override
    public void invalidateShared(CircuitIdentity identity) {
        invalidate(identity);
    }

    /**
     * Records a freshly persisted authoritative snapshot (for example, immediately after placing or
     * releasing a maintenance hold on this process) so local admission observes it immediately and
     * any in-flight older read cannot roll state backwards.
     */
    @Override
    public void observeAuthoritativeState(CircuitIdentity identity, SharedCircuitSnapshot snapshot) {
        observeAuthoritativeState(identity, snapshot, clock.instant());
    }

    @Override
    public void observeAuthoritativeState(
        CircuitIdentity identity,
        SharedCircuitSnapshot snapshot,
        Instant observedAt
    ) {
        Objects.requireNonNull(identity, "identity must not be null");
        Objects.requireNonNull(snapshot, "snapshot must not be null");
        Objects.requireNonNull(observedAt, "observedAt must not be null");
        AtomicReference<CircuitStateTransition> change = new AtomicReference<>();
        identityStates.compute(identity, (ignored, previous) -> {
            if (previous == null) {
                return new CachedSnapshot(snapshot, observedAt, true, 1L);
            }
            long nextGen = previous.invalidationGen() + 1L;
            if (isOlder(snapshot, previous.snapshot())) {
                return new CachedSnapshot(previous.snapshot(), Instant.MIN, false, nextGen);
            }
            if (sameVersion(snapshot, previous.snapshot())) {
                if (!previous.fresh()) {
                    return new CachedSnapshot(previous.snapshot(), Instant.MIN, false, nextGen);
                }
                Instant freshest = observedAt.isAfter(previous.observedAt()) ? observedAt : previous.observedAt();
                return new CachedSnapshot(previous.snapshot(), freshest, true, nextGen);
            }
            transition(previous.snapshot().status(), snapshot.status()).ifPresent(change::set);
            return new CachedSnapshot(snapshot, observedAt, true, nextGen);
        });
        CircuitStateTransition observedChange = change.get();
        if (observedChange != null) {
            notifyTransition(identity, observedChange);
        }
    }

    private long currentGeneration(CircuitIdentity identity) {
        CachedSnapshot current = identityStates.get(identity);
        return current == null ? 0L : current.invalidationGen();
    }

    private boolean isUsableCachedSnapshot(CachedSnapshot cached, Instant now) {
        if (!cached.isFresh(now, maxStateStaleness)) {
            return false;
        }
        // Never assume a cached HELD lease has expired locally; always re-read authoritatively so a
        // renewed hold on another caller cannot be bypassed.
        return cached.snapshot().status() != SharedCircuitStatus.HELD
            || now.isBefore(cached.snapshot().openUntil());
    }

    private Optional<CircuitDecision> holdDecisionForSnapshot(
        CircuitIdentity identity,
        SharedCircuitSnapshot snapshot,
        Instant now
    ) {
        if (snapshot.status() != SharedCircuitStatus.HELD) {
            return Optional.empty();
        }
        if (now.isBefore(snapshot.openUntil())) {
            return Optional.of(rejectedMaintenance(identity, now, snapshot.openUntil()));
        }
        return Optional.of(unavailable(identity, now));
    }

    private CompletionStage<CircuitDecision> decisionForSnapshot(
        CacheKey key,
        SharedCircuitSnapshot snapshot,
        Instant now
    ) {
        return switch (snapshot.status()) {
            case CLOSED -> CompletableFuture.completedFuture(permitted(key));
            case OPEN -> now.isBefore(snapshot.openUntil())
                ? CompletableFuture.completedFuture(
                    rejected(key.identity(), key.policy(), snapshot.openUntil(), CircuitOpenReason.REACTIVE_OPEN))
                : acquireProbe(key, now);
            case HALF_OPEN -> acquireProbe(key, now);
            case HELD -> now.isBefore(snapshot.openUntil())
                ? CompletableFuture.completedFuture(rejectedMaintenance(key.identity(), now, snapshot.openUntil()))
                : CompletableFuture.completedFuture(unavailable(key.identity(), now));
        };
    }

    private CompletionStage<CircuitDecision> acquireProbe(CacheKey key, Instant startedAt) {
        long probeGen = currentGeneration(key.identity());
        CompletionStage<SharedCircuitProbeDecision> probeStage;
        try {
            probeStage = store.acquireHalfOpenProbe(key.identity(), key.policy(), owner, startedAt);
        } catch (RuntimeException error) {
            return CompletableFuture.completedFuture(unavailable(key.identity(), startedAt));
        }
        if (probeStage == null) {
            return CompletableFuture.completedFuture(unavailable(key.identity(), startedAt));
        }
        return probeStage
            .thenApply(decision -> {
                CachedSnapshot effective = reconcile(key.identity(), decision.snapshot(), startedAt, probeGen);
                Instant decisionNow = clock.instant();
                SharedCircuitStatus effectiveStatus = effective.snapshot().status();
                if (effectiveStatus == SharedCircuitStatus.HELD) {
                    if (decision.permitted()) {
                        releaseUndeliveredProbe(key, decision.probe().orElseThrow(), decisionNow);
                    }
                    return decisionNow.isBefore(effective.snapshot().openUntil())
                        ? rejectedMaintenance(key.identity(), decisionNow, effective.snapshot().openUntil())
                        : unavailable(key.identity(), decisionNow);
                }
                if (decision.permitted()) {
                    SharedCircuitProbe probe = decision.probe().orElseThrow();
                    if (!effective.isFresh(decisionNow, maxStateStaleness)
                        || effective.snapshot().epoch() != decision.snapshot().epoch()
                        || !decisionNow.isBefore(probe.expiresAt())) {
                        releaseUndeliveredProbe(key, probe, decisionNow);
                        return unavailable(key.identity(), decisionNow);
                    }
                    return new CircuitDecision.Permitted(new SharedPermit(key, probe));
                }
                if (effectiveStatus == SharedCircuitStatus.CLOSED) {
                    if (!effective.isFresh(decisionNow, maxStateStaleness)) {
                        return unavailable(key.identity(), decisionNow);
                    }
                    return permitted(key);
                }
                CircuitOpenReason reason = effectiveStatus == SharedCircuitStatus.HALF_OPEN
                    ? CircuitOpenReason.HALF_OPEN_SATURATED
                    : CircuitOpenReason.REACTIVE_OPEN;
                return rejected(key.identity(), key.policy(), decision.notBefore(), reason);
            })
            .exceptionally(error -> unavailable(key.identity(), clock.instant()));
    }

    private void releaseUndeliveredProbe(CacheKey key, SharedCircuitProbe probe, Instant now) {
        try {
            CompletionStage<Void> release = store.completeProbe(
                key.identity(), key.policy(), probe, CircuitOutcome.NEUTRAL, now);
            if (release != null) {
                release.exceptionally(ignored -> null);
            }
        } catch (RuntimeException ignored) {
            // Best-effort cleanup of an undelivered probe lease.
        }
    }

    private CircuitDecision permitted(CacheKey key) {
        return new CircuitDecision.Permitted(new ClosedPermit(key));
    }

    private static CircuitDecision rejected(
        CircuitIdentity identity,
        CircuitPolicy policy,
        Instant notBefore,
        CircuitOpenReason reason
    ) {
        return new CircuitDecision.Rejected(new CircuitOpen(identity, policy.requiredScope(), notBefore, reason));
    }

    private CircuitDecision rejectedMaintenance(CircuitIdentity identity, Instant now, Instant expiresAt) {
        return new CircuitDecision.Rejected(new CircuitOpen(
            identity,
            CircuitScope.SHARED_DEPENDENCY,
            maintenanceNotBefore(now, expiresAt),
            CircuitOpenReason.MAINTENANCE_HOLD));
    }

    private Instant maintenanceNotBefore(Instant now, Instant expiresAt) {
        Instant base = now.plus(maintenanceRetryDelay);
        if (!base.isBefore(expiresAt)) {
            return expiresAt;
        }
        long quarterMs = maintenanceRetryDelay.toMillis() / 4L;
        if (quarterMs <= 0L) {
            return base;
        }
        Instant maxCap = base.plusMillis(quarterMs);
        long maxJitterMs = expiresAt.isBefore(maxCap)
            ? Duration.between(base, expiresAt).toMillis()
            : quarterMs;
        if (maxJitterMs <= 0L) {
            return base;
        }
        long jitterMs = ThreadLocalRandom.current().nextLong(maxJitterMs + 1L);
        return base.plusMillis(jitterMs);
    }

    private CircuitDecision unavailable(CircuitIdentity identity, Instant now) {
        return new CircuitDecision.Unavailable(new CircuitProtectionUnavailable(
            identity, CircuitScope.SHARED_DEPENDENCY, now.plus(backendRetryDelay)));
    }

    private CompletionStage<Void> recordHealthFailure(CacheKey key) {
        Instant observedAt = clock.instant();
        synchronized (failureFlushLock) {
            FailureFlush flush = failureFlushes.get(key);
            if (flush == null) {
                flush = new FailureFlush(key);
                failureFlushes.put(key, flush);
            }
            return flush.record(observedAt);
        }
    }

    private CachedSnapshot reconcile(
        CircuitIdentity identity,
        SharedCircuitSnapshot snapshot,
        Instant observedAt,
        long startedAtGen
    ) {
        Objects.requireNonNull(snapshot, "snapshot must not be null");
        AtomicReference<CircuitStateTransition> change = new AtomicReference<>();
        CachedSnapshot result = identityStates.compute(identity, (ignored, previous) -> {
            if (previous == null) {
                return new CachedSnapshot(snapshot, observedAt, true, 0L);
            }
            if (isOlder(snapshot, previous.snapshot())) {
                return previous;
            }
            if (sameVersion(snapshot, previous.snapshot())) {
                if (startedAtGen < previous.invalidationGen()) {
                    return previous;
                }
                Instant freshest = observedAt.isAfter(previous.observedAt()) ? observedAt : previous.observedAt();
                return new CachedSnapshot(previous.snapshot(), freshest, true, previous.invalidationGen());
            }
            transition(previous.snapshot().status(), snapshot.status()).ifPresent(change::set);
            if (startedAtGen < previous.invalidationGen()) {
                return new CachedSnapshot(snapshot, Instant.MIN, false, previous.invalidationGen());
            }
            return new CachedSnapshot(snapshot, observedAt, true, previous.invalidationGen());
        });
        CircuitStateTransition observedChange = change.get();
        if (observedChange != null) {
            notifyTransition(identity, observedChange);
        }
        return result;
    }

    private void invalidateCache(CacheKey key) {
        invalidate(key.identity());
    }

    private static boolean isOlder(SharedCircuitSnapshot candidate, SharedCircuitSnapshot current) {
        if (candidate.epoch() != current.epoch()) {
            return candidate.epoch() < current.epoch();
        }
        return candidate.version() < current.version();
    }

    private static boolean sameVersion(SharedCircuitSnapshot candidate, SharedCircuitSnapshot current) {
        return candidate.epoch() == current.epoch() && candidate.version() == current.version();
    }

    private void notifyTransition(CircuitIdentity identity, CircuitStateTransition transition) {
        try {
            listener.onTransition(identity, CircuitScope.SHARED_DEPENDENCY, transition);
        } catch (RuntimeException ignored) {
            // Telemetry is best effort and cannot affect admission.
        }
    }

    private static Optional<CircuitStateTransition> transition(
        SharedCircuitStatus previous,
        SharedCircuitStatus current
    ) {
        if (previous == current) {
            return Optional.empty();
        }
        return switch (previous) {
            case CLOSED -> switch (current) {
                case OPEN -> Optional.of(CircuitStateTransition.CLOSED_TO_OPEN);
                case HELD -> Optional.of(CircuitStateTransition.CLOSED_TO_HELD);
                case CLOSED, HALF_OPEN -> Optional.empty();
            };
            case OPEN -> switch (current) {
                case HALF_OPEN -> Optional.of(CircuitStateTransition.OPEN_TO_HALF_OPEN);
                case HELD -> Optional.of(CircuitStateTransition.OPEN_TO_HELD);
                case CLOSED, OPEN -> Optional.empty();
            };
            case HALF_OPEN -> switch (current) {
                case CLOSED -> Optional.of(CircuitStateTransition.HALF_OPEN_TO_CLOSED);
                case OPEN -> Optional.of(CircuitStateTransition.HALF_OPEN_TO_OPEN);
                case HELD -> Optional.of(CircuitStateTransition.HALF_OPEN_TO_HELD);
                case HALF_OPEN -> Optional.empty();
            };
            case HELD -> current == SharedCircuitStatus.CLOSED
                ? Optional.of(CircuitStateTransition.HELD_TO_CLOSED) : Optional.empty();
        };
    }

    private final class ClosedPermit implements CircuitPermit {
        private final CacheKey key;
        private final AtomicBoolean completed = new AtomicBoolean();

        private ClosedPermit(CacheKey key) {
            this.key = key;
        }

        @Override
        public CompletionStage<Void> complete(CircuitOutcome outcome) {
            Objects.requireNonNull(outcome, "outcome must not be null");
            if (completed.compareAndSet(false, true) && outcome == CircuitOutcome.HEALTH_FAILURE) {
                return recordHealthFailure(key);
            }
            return CompletableFuture.completedFuture(null);
        }
    }

    private final class SharedPermit implements CircuitPermit {
        private final CacheKey key;
        private final SharedCircuitProbe probe;
        private final AtomicBoolean completed = new AtomicBoolean();

        private SharedPermit(CacheKey key, SharedCircuitProbe probe) {
            this.key = key;
            this.probe = probe;
        }

        @Override
        public CompletionStage<Void> complete(CircuitOutcome outcome) {
            Objects.requireNonNull(outcome, "outcome must not be null");
            if (!completed.compareAndSet(false, true)) {
                return CompletableFuture.completedFuture(null);
            }
            Instant now = clock.instant();
            CompletionStage<Void> completion;
            try {
                completion = store.completeProbe(key.identity(), key.policy(), probe, outcome, now);
            } catch (RuntimeException error) {
                invalidateCache(key);
                return CompletableFuture.completedFuture(null);
            }
            if (completion == null) {
                invalidateCache(key);
                return CompletableFuture.completedFuture(null);
            }
            return completion.handle((ignored, error) -> {
                invalidateCache(key);
                return null;
            });
        }
    }

    /** Coalesces concurrently observed closed-state failures at the same observation time; the first one flushes immediately. */
    private final class FailureFlush {
        private final CacheKey key;
        private final Deque<PendingBucket> pendingBuckets = new ArrayDeque<>();
        private boolean flushing;

        private FailureFlush(CacheKey key) {
            this.key = key;
        }

        private CompletionStage<Void> record(Instant observedAt) {
            FailureBatch batch = null;
            CompletableFuture<Void> result;
            synchronized (this) {
                PendingBucket tail = pendingBuckets.peekLast();
                if (tail != null && tail.observedAt.equals(observedAt)) {
                    tail.count++;
                    result = tail.completion;
                } else {
                    PendingBucket bucket = new PendingBucket(observedAt);
                    pendingBuckets.addLast(bucket);
                    result = bucket.completion;
                }
                if (!flushing) {
                    flushing = true;
                    batch = claimPending();
                }
            }
            if (batch != null) {
                flush(batch);
            }
            return result;
        }

        private FailureBatch claimPending() {
            PendingBucket head = pendingBuckets.pollFirst();
            return new FailureBatch(head.count, head.observedAt, head.completion);
        }

        private void flush(FailureBatch initialBatch) {
            FailureBatch batch = initialBatch;
            while (batch != null) {
                Instant startedAt = clock.instant();
                long flushGen = currentGeneration(key.identity());
                CompletionStage<SharedCircuitSnapshot> stage;
                try {
                    stage = store.recordHealthFailures(
                        key.identity(), key.policy(), batch.failures(), batch.observedAt());
                } catch (RuntimeException error) {
                    batch = finishBatchAndClaimNext(batch, null, error, startedAt, flushGen);
                    continue;
                }
                if (stage == null) {
                    batch = finishBatchAndClaimNext(
                        batch, null, new IllegalStateException("store returned null stage"), startedAt, flushGen);
                    continue;
                }
                FailureBatch currentBatch = batch;
                AtomicReference<FailureBatch> inlineNext = new AtomicReference<>();
                AtomicBoolean handedOff = new AtomicBoolean(false);
                stage.whenComplete((snapshot, error) -> {
                    FailureBatch next = finishBatchAndClaimNext(currentBatch, snapshot, error, startedAt, flushGen);
                    inlineNext.set(next);
                    if (!handedOff.compareAndSet(false, true) && next != null) {
                        flush(next);
                    }
                });
                if (handedOff.compareAndSet(false, true)) {
                    return;
                }
                batch = inlineNext.get();
            }
        }

        private FailureBatch finishBatchAndClaimNext(
            FailureBatch batch,
            SharedCircuitSnapshot snapshot,
            Throwable error,
            Instant startedAt,
            long flushGen
        ) {
            if (error == null && snapshot != null) {
                reconcile(key.identity(), snapshot, startedAt, flushGen);
            } else {
                // Invalidate freshness while preserving snapshot epoch/version ordering baseline.
                invalidateCache(key);
            }
            // Bookkeeping errors must not replace the caller's workload result.
            batch.completion().complete(null);
            FailureBatch next = null;
            synchronized (this) {
                if (!pendingBuckets.isEmpty()) {
                    next = claimPending();
                } else {
                    flushing = false;
                }
            }
            if (next == null) {
                removeWhenIdle();
            }
            return next;
        }

        private void removeWhenIdle() {
            synchronized (failureFlushLock) {
                synchronized (this) {
                    if (!flushing && pendingBuckets.isEmpty()) {
                        failureFlushes.remove(key, this);
                    }
                }
            }
        }

        private static final class PendingBucket {
            private final Instant observedAt;
            private int count = 1;
            private final CompletableFuture<Void> completion = new CompletableFuture<>();

            private PendingBucket(Instant observedAt) {
                this.observedAt = observedAt;
            }
        }

        private record FailureBatch(int failures, Instant observedAt, CompletableFuture<Void> completion) {
        }
    }

    private record CacheKey(CircuitIdentity identity, CircuitPolicy policy) {
    }

    private record CachedSnapshot(
        SharedCircuitSnapshot snapshot,
        Instant observedAt,
        boolean fresh,
        long invalidationGen
    ) {
        private boolean isFresh(Instant now, java.time.Duration maxStaleness) {
            return fresh && !observedAt.plus(maxStaleness).isBefore(now);
        }
    }

    private static java.time.Duration positive(java.time.Duration value, String name) {
        Objects.requireNonNull(value, name + " must not be null");
        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(name + " must be greater than zero");
        }
        return value;
    }
}
