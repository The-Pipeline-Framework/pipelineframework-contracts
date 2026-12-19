package org.pipelineframework.runtime.core.resilience;

import java.time.Clock;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Bounded-staleness shared dependency circuit admission.
 *
 * <p>CLOSED admissions use a fresh local snapshot. OPEN visibility is therefore bounded by the
 * configured staleness interval; transitions and HALF_OPEN leases always use the store authority.
 * Store failures never degrade a shared policy to process-local protection.</p>
 */
public final class SharedCircuitBreaker implements CircuitBreaker {
    private final SharedCircuitStateStore store;
    private final Clock clock;
    private final java.time.Duration maxStateStaleness;
    private final java.time.Duration backendRetryDelay;
    private final String owner;
    private final CircuitBreakerListener listener;
    private final ConcurrentMap<CacheKey, CachedSnapshot> cache = new ConcurrentHashMap<>();
    private final ConcurrentMap<CacheKey, FailureFlush> failureFlushes = new ConcurrentHashMap<>();
    private final Object failureFlushLock = new Object();

    public SharedCircuitBreaker(
        SharedCircuitStateStore store,
        Clock clock,
        java.time.Duration maxStateStaleness,
        java.time.Duration backendRetryDelay,
        CircuitBreakerListener listener
    ) {
        this.store = Objects.requireNonNull(store, "store must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.maxStateStaleness = positive(maxStateStaleness, "maxStateStaleness");
        this.backendRetryDelay = positive(backendRetryDelay, "backendRetryDelay");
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
        CachedSnapshot cached = cache.get(key);
        if (cached != null && cached.isFresh(startedAt, maxStateStaleness)) {
            return decisionForFreshSnapshot(key, cached.snapshot(), startedAt);
        }
        long readGen = cached == null ? 0L : cached.invalidationGen();
        CompletionStage<SharedCircuitSnapshot> readStage;
        try {
            readStage = store.read(identity, policy);
        } catch (RuntimeException error) {
            return CompletableFuture.completedFuture(unavailable(identity, startedAt));
        }
        if (readStage == null) {
            return CompletableFuture.completedFuture(unavailable(identity, startedAt));
        }
        return readStage
            .thenCompose(snapshot -> {
                CachedSnapshot effective = cache(key, snapshot, startedAt, readGen);
                Instant decisionNow = clock.instant();
                if (effective.snapshot().status() == SharedCircuitStatus.CLOSED
                    && !effective.isFresh(decisionNow, maxStateStaleness)) {
                    return CompletableFuture.completedFuture(unavailable(identity, decisionNow));
                }
                return decisionForFreshSnapshot(key, effective.snapshot(), decisionNow);
            })
            .exceptionally(error -> unavailable(identity, clock.instant()));
    }

    private CompletionStage<CircuitDecision> decisionForFreshSnapshot(
        CacheKey key,
        SharedCircuitSnapshot snapshot,
        Instant now
    ) {
        return switch (snapshot.status()) {
            case CLOSED -> CompletableFuture.completedFuture(permitted(key));
            case OPEN -> now.isBefore(snapshot.openUntil())
                ? CompletableFuture.completedFuture(rejected(key.identity(), key.policy(), snapshot.openUntil()))
                : acquireProbe(key, now);
            case HALF_OPEN -> acquireProbe(key, now);
        };
    }

    private CompletionStage<CircuitDecision> acquireProbe(CacheKey key, Instant startedAt) {
        CompletionStage<SharedCircuitProbeDecision> probeStage;
        try {
            probeStage = store.acquireHalfOpenProbe(key.identity(), key.policy(), owner, startedAt);
        } catch (RuntimeException error) {
            return CompletableFuture.completedFuture(unavailable(key.identity(), startedAt));
        }
        if (probeStage == null) {
            return CompletableFuture.completedFuture(unavailable(key.identity(), startedAt));
        }
        CachedSnapshot beforeProbe = cache.get(key);
        long probeGen = beforeProbe == null ? 0L : beforeProbe.invalidationGen();
        return probeStage
            .thenApply(decision -> {
                CachedSnapshot effective = cache(key, decision.snapshot(), startedAt, probeGen);
                if (decision.permitted()) {
                    return new CircuitDecision.Permitted(new SharedPermit(
                        key, decision.probe().orElseThrow()));
                }
                Instant decisionNow = clock.instant();
                if (effective.snapshot().status() == SharedCircuitStatus.CLOSED) {
                    if (!effective.isFresh(decisionNow, maxStateStaleness)) {
                        return unavailable(key.identity(), decisionNow);
                    }
                    return permitted(key);
                }
                return rejected(key.identity(), key.policy(), decision.notBefore());
            })
            .exceptionally(error -> unavailable(key.identity(), clock.instant()));
    }

    private CircuitDecision permitted(CacheKey key) {
        return new CircuitDecision.Permitted(new ClosedPermit(key));
    }

    private static CircuitDecision rejected(CircuitIdentity identity, CircuitPolicy policy, Instant notBefore) {
        return new CircuitDecision.Rejected(new CircuitOpen(identity, policy.requiredScope(), notBefore));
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

    private CachedSnapshot cache(CacheKey key, SharedCircuitSnapshot snapshot, Instant observedAt) {
        return cache(key, snapshot, observedAt, Long.MAX_VALUE);
    }

    private CachedSnapshot cache(CacheKey key, SharedCircuitSnapshot snapshot, Instant observedAt, long startedAtGen) {
        Objects.requireNonNull(snapshot, "snapshot must not be null");
        AtomicReference<CircuitStateTransition> change = new AtomicReference<>();
        CachedSnapshot result = cache.compute(key, (ignored, previous) -> {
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
            return new CachedSnapshot(snapshot, observedAt, true, previous.invalidationGen());
        });
        CircuitStateTransition observedChange = change.get();
        if (observedChange != null) {
            notifyTransition(key.identity(), observedChange);
        }
        return result;
    }

    private void invalidateCache(CacheKey key) {
        cache.computeIfPresent(key, (ignored, previous) ->
            new CachedSnapshot(previous.snapshot(), Instant.MIN, false, previous.invalidationGen() + 1L));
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
            case CLOSED -> current == SharedCircuitStatus.OPEN
                ? Optional.of(CircuitStateTransition.CLOSED_TO_OPEN) : Optional.empty();
            case OPEN -> current == SharedCircuitStatus.HALF_OPEN
                ? Optional.of(CircuitStateTransition.OPEN_TO_HALF_OPEN) : Optional.empty();
            case HALF_OPEN -> switch (current) {
                case CLOSED -> Optional.of(CircuitStateTransition.HALF_OPEN_TO_CLOSED);
                case OPEN -> Optional.of(CircuitStateTransition.HALF_OPEN_TO_OPEN);
                case HALF_OPEN -> Optional.empty();
            };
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
                CompletionStage<SharedCircuitSnapshot> stage;
                try {
                    stage = store.recordHealthFailures(
                        key.identity(), key.policy(), batch.failures(), batch.observedAt());
                } catch (RuntimeException error) {
                    batch = finishBatchAndClaimNext(batch, null, error, startedAt);
                    continue;
                }
                if (stage == null) {
                    batch = finishBatchAndClaimNext(
                        batch, null, new IllegalStateException("store returned null stage"), startedAt);
                    continue;
                }
                FailureBatch currentBatch = batch;
                AtomicReference<FailureBatch> inlineNext = new AtomicReference<>();
                AtomicBoolean handedOff = new AtomicBoolean(false);
                stage.whenComplete((snapshot, error) -> {
                    FailureBatch next = finishBatchAndClaimNext(currentBatch, snapshot, error, startedAt);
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
            Instant startedAt
        ) {
            if (error == null && snapshot != null) {
                cache(key, snapshot, startedAt);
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
