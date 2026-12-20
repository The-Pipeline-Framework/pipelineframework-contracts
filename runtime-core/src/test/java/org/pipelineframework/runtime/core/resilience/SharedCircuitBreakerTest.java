package org.pipelineframework.runtime.core.resilience;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class SharedCircuitBreakerTest {
    private static final CircuitIdentity IDENTITY = new CircuitIdentity("payments");
    private static final CircuitPolicy POLICY = new CircuitPolicy(
        CircuitScope.SHARED_DEPENDENCY, 1, Duration.ofMinutes(1), Duration.ofSeconds(10), 1,
        Duration.ofSeconds(1), Duration.ofSeconds(30));

    @Test
    void freshClosedSnapshotAvoidsPerCallStoreReadsButOpenBecomesVisibleAfterStaleness() {
        MutableClock clock = new MutableClock(Instant.parse("2026-07-19T10:00:00Z"));
        FakeStore store = new FakeStore(clock);
        SharedCircuitBreaker first = breaker(store, clock);
        SharedCircuitBreaker second = breaker(store, clock);

        CircuitPermit firstPermit = permit(first.acquire(IDENTITY, POLICY));
        assertEquals(1, store.reads);
        assertInstanceOf(CircuitDecision.Permitted.class, decision(first.acquire(IDENTITY, POLICY)));
        assertEquals(1, store.reads);
        assertInstanceOf(CircuitDecision.Permitted.class, decision(second.acquire(IDENTITY, POLICY)));
        assertEquals(2, store.reads);

        firstPermit.healthFailure().toCompletableFuture().join();
        assertInstanceOf(CircuitDecision.Permitted.class, decision(second.acquire(IDENTITY, POLICY)));
        clock.advance(Duration.ofSeconds(2));
        assertInstanceOf(CircuitDecision.Rejected.class, decision(second.acquire(IDENTITY, POLICY)));
    }

    @Test
    void halfOpenLeaseIsGloballyBoundedAndSaturationReturnsAUsefulHint() {
        MutableClock clock = new MutableClock(Instant.parse("2026-07-19T10:00:00Z"));
        FakeStore store = new FakeStore(clock);
        SharedCircuitBreaker first = breaker(store, clock);
        SharedCircuitBreaker second = breaker(store, clock);

        permit(first.acquire(IDENTITY, POLICY)).healthFailure().toCompletableFuture().join();
        clock.advance(Duration.ofSeconds(11));
        assertInstanceOf(CircuitDecision.Permitted.class, decision(first.acquire(IDENTITY, POLICY)));
        CircuitOpen saturated = ((CircuitDecision.Rejected) decision(second.acquire(IDENTITY, POLICY))).open();

        assertEquals(clock.instant().plusSeconds(30), saturated.notBefore());
    }

    @Test
    void healthFailureCompletionWaitsForTheFlushContainingItsOwnFailure() throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-07-19T10:00:00Z"));
        FakeStore store = new FakeStore(clock);
        store.holdFailureWrites = true;
        SharedCircuitBreaker breaker = breaker(store, clock);
        CircuitPermit first = permit(breaker.acquire(IDENTITY, POLICY));
        CircuitPermit second = permit(breaker.acquire(IDENTITY, POLICY));

        CompletableFuture<Void> firstCompletion = first.healthFailure().toCompletableFuture();
        assertEquals(1, store.failureWrites);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<CompletionStage<Void>> secondRecorded = executor.submit(second::healthFailure);
            CompletableFuture<Void> secondCompletion = secondRecorded.get(2, TimeUnit.SECONDS).toCompletableFuture();
            assertFalse(secondCompletion.isDone());

            store.completeFailureWrite(0);
            firstCompletion.get(2, TimeUnit.SECONDS);
            assertEquals(2, store.failureWrites);
            assertFalse(secondCompletion.isDone());

            store.completeFailureWrite(1);
            secondCompletion.get(2, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void storeReadFailureProducesProtectionUnavailable() {
        MutableClock clock = new MutableClock(Instant.parse("2026-07-19T10:00:00Z"));
        FakeStore store = new FakeStore(clock);
        store.failReads = true;

        assertInstanceOf(CircuitDecision.Unavailable.class, decision(breaker(store, clock).acquire(IDENTITY, POLICY)));
    }

    @Test
    void differentPolicyConsultsStoreInsteadOfReusingCachedClosedSnapshot() {
        MutableClock clock = new MutableClock(Instant.parse("2026-07-19T10:00:00Z"));
        FakeStore store = new FakeStore(clock);
        SharedCircuitBreaker breaker = breaker(store, clock);
        CircuitPolicy stricter = new CircuitPolicy(
            CircuitScope.SHARED_DEPENDENCY, 2, Duration.ofMinutes(1), Duration.ofSeconds(30), 1,
            Duration.ofSeconds(1), Duration.ofSeconds(30));

        assertInstanceOf(CircuitDecision.Permitted.class, decision(breaker.acquire(IDENTITY, POLICY)));
        assertEquals(1, store.reads);
        assertInstanceOf(CircuitDecision.Permitted.class, decision(breaker.acquire(IDENTITY, stricter)));
        assertEquals(2, store.reads);
    }

    @Test
    void delayedOlderClosedReplyCannotOverwriteOpenOrAdmitStaleCall() {
        MutableClock clock = new MutableClock(Instant.parse("2026-07-19T10:00:00Z"));
        FakeStore store = new FakeStore(clock);
        store.holdReads = true;
        SharedCircuitBreaker breaker = breaker(store, clock);

        CompletableFuture<CircuitDecision> delayedRead = breaker.acquire(IDENTITY, POLICY).toCompletableFuture();
        // While read #0 is in flight, advance beyond maxStateStaleness (1s) and open the circuit.
        clock.advance(Duration.ofSeconds(2));
        store.holdReads = false;
        CompletableFuture<CircuitDecision> staleCaller = delayedRead;
        store.pendingReads.get(0).complete(SharedCircuitSnapshot.closed());
        // Delayed CLOSED reply is already stale at completion time -> fail closed Unavailable.
        assertInstanceOf(CircuitDecision.Unavailable.class, staleCaller.join());

        // Now test out-of-order older CLOSED arriving after newer OPEN within staleness.
        store.holdReads = true;
        CompletableFuture<CircuitDecision> racingRead = breaker.acquire(IDENTITY, POLICY).toCompletableFuture();
        SharedCircuitSnapshot olderClosed = SharedCircuitSnapshot.closed();
        // Simulate a newer OPEN written by a failure flush.
        store.state = new SharedCircuitSnapshot(SharedCircuitStatus.OPEN, 1, 1, clock.instant().plusSeconds(10));
        store.holdReads = false;
        assertInstanceOf(CircuitDecision.Rejected.class, decision(breaker.acquire(IDENTITY, POLICY)));
        // Now complete the earlier read with the stale CLOSED (epoch=0, version=0).
        store.pendingReads.get(1).complete(olderClosed);
        assertInstanceOf(CircuitDecision.Rejected.class, racingRead.join());
        // Subsequent call must still see OPEN, not the older CLOSED snapshot.
        assertInstanceOf(CircuitDecision.Rejected.class, decision(breaker.acquire(IDENTITY, POLICY)));
    }

    @Test
    void bookkeepingErrorsAreContainedAndSubsequentAdmissionsFailClosed() {
        MutableClock clock = new MutableClock(Instant.parse("2026-07-19T10:00:00Z"));
        FakeStore store = new FakeStore(clock);
        SharedCircuitBreaker breaker = breaker(store, clock);

        CircuitPermit closedPermit = permit(breaker.acquire(IDENTITY, POLICY));
        store.failFailureWrites = true;
        store.failReads = true;
        assertDoesNotThrow(() -> closedPermit.healthFailure().toCompletableFuture().join());
        // Cache was evicted on failure-write error, so next acquire hits store and fails closed.
        assertInstanceOf(CircuitDecision.Unavailable.class, decision(breaker.acquire(IDENTITY, POLICY)));

        // Half-open probe completion failure must also not escape permit.succeed().
        store.failReads = false;
        store.failFailureWrites = false;
        permit(breaker.acquire(IDENTITY, POLICY)).healthFailure().toCompletableFuture().join();
        clock.advance(Duration.ofSeconds(11));
        CircuitPermit probePermit = permit(breaker.acquire(IDENTITY, POLICY));
        store.failProbeCompletions = true;
        store.failReads = true;
        assertDoesNotThrow(() -> probePermit.succeed().toCompletableFuture().join());
        assertInstanceOf(CircuitDecision.Unavailable.class, decision(breaker.acquire(IDENTITY, POLICY)));
    }

    @Test
    void synchronousStoreThrowDoesNotStrandSubsequentFailureReports() {
        MutableClock clock = new MutableClock(Instant.parse("2026-07-19T10:00:00Z"));
        FakeStore store = new FakeStore(clock);
        SharedCircuitBreaker breaker = breaker(store, clock);
        CircuitPermit first = permit(breaker.acquire(IDENTITY, POLICY));
        CircuitPermit second = permit(breaker.acquire(IDENTITY, POLICY));

        store.throwOnFailureWrite = true;
        assertDoesNotThrow(() -> first.healthFailure().toCompletableFuture().join());
        assertEquals(1, store.failureWrites);

        store.throwOnFailureWrite = false;
        assertDoesNotThrow(() -> second.healthFailure().toCompletableFuture().join());
        assertEquals(2, store.failureWrites);
        assertInstanceOf(CircuitDecision.Rejected.class, decision(breaker.acquire(IDENTITY, POLICY)));
    }

    @Test
    void queuedFailuresPreserveObservationTimestampsAcrossWindow() throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-07-19T10:00:00Z"));
        FakeStore store = new FakeStore(clock);
        store.holdFailureWrites = true;
        SharedCircuitBreaker breaker = breaker(store, clock);
        CircuitPermit p1 = permit(breaker.acquire(IDENTITY, POLICY));
        CircuitPermit p2 = permit(breaker.acquire(IDENTITY, POLICY));
        CircuitPermit p3 = permit(breaker.acquire(IDENTITY, POLICY));

        Instant t0 = clock.instant();
        CompletableFuture<Void> f1 = p1.healthFailure().toCompletableFuture();
        clock.advance(Duration.ofSeconds(15));
        Instant t1 = clock.instant();
        CompletableFuture<Void> f2 = p2.healthFailure().toCompletableFuture();
        clock.advance(Duration.ofSeconds(75));
        Instant t2 = clock.instant();
        CompletableFuture<Void> f3 = p3.healthFailure().toCompletableFuture();

        store.completeFailureWrite(0);
        f1.get(2, TimeUnit.SECONDS);
        store.completeFailureWrite(1);
        f2.get(2, TimeUnit.SECONDS);
        store.completeFailureWrite(2);
        f3.get(2, TimeUnit.SECONDS);

        assertEquals(List.of(t0, t1, t2), store.observedFailureTimes);
        assertTrue(store.failureWrites == 3);
    }

    @Test
    void drainsLargeQueuedFailureBacklogWithoutStackOverflow() throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-07-19T10:00:00Z"));
        FakeStore store = new FakeStore(clock);
        SharedCircuitBreaker breaker = breaker(store, clock);

        int count = 5_000;
        List<CircuitPermit> permits = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            permits.add(permit(breaker.acquire(IDENTITY, POLICY)));
        }

        store.holdFailureWrites = true;
        CompletableFuture<Void> first = permits.getFirst().healthFailure().toCompletableFuture();
        List<CompletableFuture<Void>> rest = new ArrayList<>(count - 1);
        for (int i = 1; i < count; i++) {
            clock.advance(Duration.ofMillis(1));
            rest.add(permits.get(i).healthFailure().toCompletableFuture());
        }

        store.holdFailureWrites = false;
        store.completeFailureWrite(0);
        first.get(5, TimeUnit.SECONDS);
        for (CompletableFuture<Void> f : rest) {
            f.get(5, TimeUnit.SECONDS);
        }
        assertEquals(count, store.failureWrites);
    }

    @Test
    void failedWriteInvalidationPreservesVersionFloorAgainstDelayedClosedRead() throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-07-19T10:00:00Z"));
        FakeStore store = new FakeStore(clock);
        SharedCircuitBreaker breaker = breaker(store, clock);

        CircuitPermit p1 = permit(breaker.acquire(IDENTITY, POLICY));
        CircuitPermit p2 = permit(breaker.acquire(IDENTITY, POLICY));

        // Expire cache and start a delayed read that will later return stale CLOSED (epoch=0, version=0).
        clock.advance(Duration.ofSeconds(2));
        store.holdReads = true;
        CompletionStage<CircuitDecision> delayedRead = breaker.acquire(IDENTITY, POLICY);
        store.holdReads = false;

        // First failure write caches newer OPEN (epoch=1, version=1).
        p1.healthFailure().toCompletableFuture().get(2, TimeUnit.SECONDS);

        // Second failure write fails and invalidates cache freshness (must NOT erase epoch/version floor).
        store.failFailureWrites = true;
        p2.healthFailure().toCompletableFuture().get(2, TimeUnit.SECONDS);
        store.failFailureWrites = false;

        // Now complete the earlier delayed CLOSED read; it must NOT restore CLOSED admissions.
        store.pendingReads.getFirst().complete(SharedCircuitSnapshot.closed());
        CircuitDecision delayedDecision = delayedRead.toCompletableFuture().get(2, TimeUnit.SECONDS);
        assertInstanceOf(CircuitDecision.Rejected.class, delayedDecision);
    }

    private static SharedCircuitBreaker breaker(FakeStore store, Clock clock) {
        return new SharedCircuitBreaker(store, clock, Duration.ofSeconds(1), Duration.ofSeconds(2),
            CircuitBreakerListener.NOOP);
    }

    private static CircuitDecision decision(CompletionStage<CircuitDecision> stage) {
        return stage.toCompletableFuture().join();
    }

    private static CircuitPermit permit(CompletionStage<CircuitDecision> stage) {
        return ((CircuitDecision.Permitted) decision(stage)).permit();
    }

    private static final class FakeStore implements SharedCircuitStateStore {
        private final MutableClock clock;
        private SharedCircuitSnapshot state = SharedCircuitSnapshot.closed();
        private final Map<Integer, SharedCircuitProbe> probes = new HashMap<>();
        private final List<CompletableFuture<SharedCircuitSnapshot>> pendingReads = new ArrayList<>();
        private final List<CompletableFuture<SharedCircuitSnapshot>> pendingFailureWrites = new ArrayList<>();
        private final List<Instant> observedFailureTimes = new ArrayList<>();
        private int reads;
        private int failureWrites;
        private boolean failReads;
        private boolean holdReads;
        private boolean holdFailureWrites;
        private boolean failFailureWrites;
        private boolean throwOnFailureWrite;
        private boolean failProbeCompletions;

        private FakeStore(MutableClock clock) {
            this.clock = clock;
        }

        @Override
        public synchronized CompletionStage<SharedCircuitSnapshot> read(CircuitIdentity identity, CircuitPolicy policy) {
            reads++;
            if (failReads) {
                return CompletableFuture.failedFuture(new IllegalStateException("shared store unavailable"));
            }
            if (holdReads) {
                CompletableFuture<SharedCircuitSnapshot> pending = new CompletableFuture<>();
                pendingReads.add(pending);
                return pending;
            }
            return CompletableFuture.completedFuture(state);
        }

        @Override
        public synchronized CompletionStage<SharedCircuitSnapshot> recordHealthFailures(
            CircuitIdentity identity, CircuitPolicy policy, int failures, Instant observedAt) {
            failureWrites++;
            observedFailureTimes.add(observedAt);
            if (throwOnFailureWrite) {
                throw new IllegalStateException("synchronous failure write boom");
            }
            if (failFailureWrites) {
                return CompletableFuture.failedFuture(new IllegalStateException("async failure write error"));
            }
            state = new SharedCircuitSnapshot(SharedCircuitStatus.OPEN, state.epoch() + 1, state.version() + 1,
                observedAt.plus(policy.openDuration()));
            if (holdFailureWrites) {
                CompletableFuture<SharedCircuitSnapshot> pending = new CompletableFuture<>();
                pendingFailureWrites.add(pending);
                return pending;
            }
            return CompletableFuture.completedFuture(state);
        }

        private synchronized void completeFailureWrite(int index) {
            pendingFailureWrites.get(index).complete(state);
        }

        @Override
        public synchronized CompletionStage<SharedCircuitProbeDecision> acquireHalfOpenProbe(
            CircuitIdentity identity, CircuitPolicy policy, String owner, Instant now) {
            if (state.status() == SharedCircuitStatus.OPEN && now.isBefore(state.openUntil())) {
                return CompletableFuture.completedFuture(new SharedCircuitProbeDecision(state, Optional.empty(), state.openUntil()));
            }
            if (state.status() == SharedCircuitStatus.OPEN) {
                state = new SharedCircuitSnapshot(SharedCircuitStatus.HALF_OPEN, state.epoch() + 1,
                    state.version() + 1, Instant.MIN);
            }
            for (int slot = 0; slot < policy.halfOpenMaxPermits(); slot++) {
                SharedCircuitProbe existing = probes.get(slot);
                if (existing == null || !existing.expiresAt().isAfter(now)) {
                    SharedCircuitProbe probe = new SharedCircuitProbe(state.epoch(), slot, UUID.randomUUID().toString(),
                        now.plus(policy.halfOpenProbeLeaseDuration()));
                    probes.put(slot, probe);
                    return CompletableFuture.completedFuture(new SharedCircuitProbeDecision(state, Optional.of(probe), now));
                }
            }
            Instant earliest = probes.values().stream().map(SharedCircuitProbe::expiresAt).min(Instant::compareTo).orElseThrow();
            return CompletableFuture.completedFuture(new SharedCircuitProbeDecision(state, Optional.empty(),
                earliest.isAfter(now.plus(policy.halfOpenRetryDelay())) ? earliest : now.plus(policy.halfOpenRetryDelay())));
        }

        @Override
        public synchronized CompletionStage<Void> completeProbe(
            CircuitIdentity identity, CircuitPolicy policy, SharedCircuitProbe probe, CircuitOutcome outcome, Instant completedAt) {
            if (failProbeCompletions) {
                return CompletableFuture.failedFuture(new IllegalStateException("probe completion failed"));
            }
            SharedCircuitProbe current = probes.get(probe.slot());
            if (current != null && current.leaseToken().equals(probe.leaseToken()) && current.epoch() == state.epoch()) {
                probes.remove(probe.slot());
                if (outcome == CircuitOutcome.SUCCESS) {
                    state = new SharedCircuitSnapshot(SharedCircuitStatus.CLOSED, state.epoch() + 1, state.version() + 1, Instant.MIN);
                } else if (outcome == CircuitOutcome.HEALTH_FAILURE) {
                    state = new SharedCircuitSnapshot(SharedCircuitStatus.OPEN, state.epoch() + 1, state.version() + 1,
                        completedAt.plus(policy.openDuration()));
                }
            }
            return CompletableFuture.completedFuture(null);
        }
    }

    private static final class MutableClock extends Clock {
        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return instant; }
        private void advance(Duration duration) { instant = instant.plus(duration); }
    }
}
