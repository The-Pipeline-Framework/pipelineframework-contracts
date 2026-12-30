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

    @Test
    void storeOutageAtCachedHoldExpiryFailsClosedAndNonReconcilingExpiredHoldFailsClosed() {
        MutableClock clock = new MutableClock(Instant.parse("2026-07-19T10:00:00Z"));
        FakeStore store = new FakeStore(clock);
        Instant heldAt = clock.instant();
        Instant expiresAt = heldAt.plusSeconds(10);
        store.state = new SharedCircuitSnapshot(
            SharedCircuitStatus.HELD,
            1L,
            1L,
            expiresAt,
            Optional.of(new SharedCircuitHold("hold-1", "ops", "cutover", heldAt, expiresAt)));
        SharedCircuitBreaker breaker = new SharedCircuitBreaker(
            store, clock, Duration.ofSeconds(5), Duration.ofSeconds(2), Duration.ofSeconds(3),
            CircuitBreakerListener.NOOP);

        CircuitDecision.Rejected heldDecision = assertInstanceOf(
            CircuitDecision.Rejected.class, decision(breaker.acquire(IDENTITY, POLICY)));
        assertEquals(CircuitOpenReason.MAINTENANCE_HOLD, heldDecision.open().reason());

        // Advance past expiresAt while cache would still be fresh; simulate store outage -> must fail closed.
        clock.advance(Duration.ofSeconds(11));
        store.failReads = true;
        assertInstanceOf(CircuitDecision.Unavailable.class, decision(breaker.acquire(IDENTITY, POLICY)));
        assertInstanceOf(CircuitDecision.Unavailable.class,
            breaker.checkMaintenanceHold(IDENTITY).toCompletableFuture().join().orElseThrow());

        // Even if a non-reconciling store returns an already-expired HELD snapshot, breaker fails closed without looping.
        store.failReads = false;
        assertInstanceOf(CircuitDecision.Unavailable.class, decision(breaker.acquire(IDENTITY, POLICY)));
    }

    @Test
    void coldAcquireCannotLeakPermitWhenHoldObservedOrInvalidatedWhileReadIsInFlight() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-30T15:00:00Z"));
        FakeStore store = new FakeStore(clock);
        store.holdReads = true;
        List<CircuitStateTransition> transitions = new ArrayList<>();
        SharedCircuitBreaker breaker = new SharedCircuitBreaker(
            store, clock, Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(3),
            (id, scope, transition) -> transitions.add(transition));

        // 1. Cold acquire read is in flight while authoritative HELD is observed -> must reject, not permit.
        CompletableFuture<CircuitDecision> inflightAcquire = breaker.acquire(IDENTITY, POLICY).toCompletableFuture();
        Instant heldAt = clock.instant();
        Instant expiresAt = heldAt.plusSeconds(30);
        SharedCircuitSnapshot held = new SharedCircuitSnapshot(
            SharedCircuitStatus.HELD, 1L, 1L, expiresAt,
            Optional.of(new SharedCircuitHold("hold-1", "ops", "cutover", heldAt, expiresAt)));
        breaker.observeAuthoritativeState(IDENTITY, held);
        store.pendingReads.get(0).complete(SharedCircuitSnapshot.closed());

        CircuitDecision.Rejected rejected = assertInstanceOf(CircuitDecision.Rejected.class, inflightAcquire.join());
        assertEquals(CircuitOpenReason.MAINTENANCE_HOLD, rejected.open().reason());
        assertInstanceOf(CircuitDecision.Rejected.class, decision(breaker.acquire(IDENTITY, POLICY)));

        // 2. Cold invalidate on a second identity fences an in-flight read so it cannot populate as fresh.
        CircuitIdentity coldId = new CircuitIdentity("inventory");
        CompletableFuture<CircuitDecision> coldRead = breaker.acquire(coldId, POLICY).toCompletableFuture();
        breaker.invalidate(coldId);
        store.pendingReads.get(1).complete(SharedCircuitSnapshot.closed());
        assertInstanceOf(CircuitDecision.Unavailable.class, coldRead.join());

        // 3. Warm invalidate is NOT un-invalidated by a pre-invalidation acquire reply.
        CircuitIdentity warmId = new CircuitIdentity("shipping");
        store.holdReads = false;
        assertInstanceOf(CircuitDecision.Permitted.class, decision(breaker.acquire(warmId, POLICY)));
        clock.advance(Duration.ofSeconds(2)); // stale
        store.holdReads = true;
        CompletableFuture<CircuitDecision> preInvalidationRead = breaker.acquire(warmId, POLICY).toCompletableFuture();
        breaker.invalidate(warmId);
        store.pendingReads.get(2).complete(SharedCircuitSnapshot.closed());
        assertInstanceOf(CircuitDecision.Unavailable.class, preInvalidationRead.join());
        // Subsequent checkMaintenanceHold MUST consult store (not hit an un-invalidated cache).
        store.holdReads = false;
        store.state = held;
        Optional<CircuitDecision> holdCheck = breaker.checkMaintenanceHold(warmId).toCompletableFuture().join();
        assertTrue(holdCheck.isPresent());
        assertEquals(CircuitOpenReason.MAINTENANCE_HOLD,
            assertInstanceOf(CircuitDecision.Rejected.class, holdCheck.orElseThrow()).open().reason());
    }

    @Test
    void checkMaintenanceHoldFailsClosedOnStaleOpenAndEmitsSingleTransitionNotification() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-30T15:00:00Z"));
        FakeStore store = new FakeStore(clock);
        List<CircuitStateTransition> transitions = new ArrayList<>();
        SharedCircuitBreaker breaker = new SharedCircuitBreaker(
            store, clock, Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(3),
            (id, scope, transition) -> transitions.add(transition));

        // Warm CLOSED first.
        assertInstanceOf(CircuitDecision.Permitted.class, decision(breaker.acquire(IDENTITY, POLICY)));
        // Remote places HELD -> checkMaintenanceHold followed by acquire emits CLOSED_TO_HELD exactly ONCE.
        Instant heldAt = clock.instant();
        store.state = new SharedCircuitSnapshot(
            SharedCircuitStatus.HELD, 1L, 1L, heldAt.plusSeconds(60),
            Optional.of(new SharedCircuitHold("hold-1", "ops", "cutover", heldAt, heldAt.plusSeconds(60))));
        clock.advance(Duration.ofSeconds(2));
        assertTrue(breaker.checkMaintenanceHold(IDENTITY).toCompletableFuture().join().isPresent());
        assertInstanceOf(CircuitDecision.Rejected.class, decision(breaker.acquire(IDENTITY, POLICY)));
        assertEquals(List.of(CircuitStateTransition.CLOSED_TO_HELD), transitions);

        // checkMaintenanceHold on OPEN whose store read takes longer than maxStateStaleness fails closed (Unavailable).
        CircuitIdentity openId = new CircuitIdentity("slow-open");
        store.holdReads = true;
        CompletableFuture<Optional<CircuitDecision>> slowCheck = breaker.checkMaintenanceHold(openId).toCompletableFuture();
        clock.advance(Duration.ofSeconds(2));
        store.pendingReads.getFirst().complete(
            new SharedCircuitSnapshot(SharedCircuitStatus.OPEN, 1L, 1L, clock.instant().plusSeconds(30)));
        assertInstanceOf(CircuitDecision.Unavailable.class, slowCheck.join().orElseThrow());
    }

    @Test
    void acquireProbeRejectsSupersededHoldOrExpiredLeaseAndHandlesExtremeExpiresAtWithoutOverflow() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-30T15:00:00Z"));
        FakeStore store = new FakeStore(clock);
        SharedCircuitBreaker breaker = new SharedCircuitBreaker(
            store, clock, Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(3),
            CircuitBreakerListener.NOOP);

        // Open circuit reactively, advance past openDuration, hold probe response while HELD arrives.
        permit(breaker.acquire(IDENTITY, POLICY)).healthFailure().toCompletableFuture().join();
        clock.advance(Duration.ofSeconds(11));
        store.holdProbes = true;
        CompletableFuture<CircuitDecision> probeAttempt = breaker.acquire(IDENTITY, POLICY).toCompletableFuture();
        Instant heldAt = clock.instant();
        SharedCircuitSnapshot held = new SharedCircuitSnapshot(
            SharedCircuitStatus.HELD, 10L, 10L, Instant.MAX,
            Optional.of(new SharedCircuitHold("hold-sup", "ops", "cutover", heldAt, Instant.MAX)));
        breaker.observeAuthoritativeState(IDENTITY, held);
        SharedCircuitSnapshot halfOpen = new SharedCircuitSnapshot(SharedCircuitStatus.HALF_OPEN, 2L, 2L, Instant.MIN);
        store.pendingProbes.getFirst().complete(new SharedCircuitProbeDecision(
            halfOpen,
            Optional.of(new SharedCircuitProbe(2L, 0, "tok-1", clock.instant().plusSeconds(30))),
            clock.instant()));

        // Must reject with MAINTENANCE_HOLD (and Instant.MAX must not overflow maintenanceNotBefore).
        CircuitDecision.Rejected rejected = assertInstanceOf(CircuitDecision.Rejected.class, probeAttempt.join());
        assertEquals(CircuitOpenReason.MAINTENANCE_HOLD, rejected.open().reason());
        assertEquals(1, store.neutralProbeCompletions);
    }

    @Test
    void acquireProbeFailsClosedAndReleasesProbeWhenInvalidatedOrStaleWhileInFlight() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-30T15:00:00Z"));
        FakeStore store = new FakeStore(clock);
        SharedCircuitBreaker breaker = new SharedCircuitBreaker(
            store, clock, Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(3),
            CircuitBreakerListener.NOOP);

        // 1. Invalidate while acquireHalfOpenProbe is in flight -> effective is not fresh -> Unavailable + NEUTRAL release.
        permit(breaker.acquire(IDENTITY, POLICY)).healthFailure().toCompletableFuture().join();
        clock.advance(Duration.ofSeconds(11));
        store.holdProbes = true;
        CompletableFuture<CircuitDecision> invalidatedProbeAttempt = breaker.acquire(IDENTITY, POLICY).toCompletableFuture();
        breaker.invalidate(IDENTITY);
        SharedCircuitSnapshot halfOpen = new SharedCircuitSnapshot(SharedCircuitStatus.HALF_OPEN, 2L, 2L, Instant.MIN);
        SharedCircuitProbe leased = new SharedCircuitProbe(2L, 0, "tok-inv", clock.instant().plusSeconds(30));
        store.state = halfOpen;
        store.probes.put(0, leased);
        store.pendingProbes.get(0).complete(new SharedCircuitProbeDecision(halfOpen, Optional.of(leased), clock.instant()));

        assertInstanceOf(CircuitDecision.Unavailable.class, invalidatedProbeAttempt.join());
        assertEquals(1, store.neutralProbeCompletions);
        assertTrue(store.probes.isEmpty(), "Undelivered probe slot should be released neutrally");

        // 2. Delayed probe response past maxStateStaleness -> Unavailable + NEUTRAL release.
        CircuitIdentity slowId = new CircuitIdentity("slow-probe");
        store.holdProbes = false;
        store.state = SharedCircuitSnapshot.closed();
        permit(breaker.acquire(slowId, POLICY)).healthFailure().toCompletableFuture().join();
        clock.advance(Duration.ofSeconds(11));
        store.holdProbes = true;
        CompletableFuture<CircuitDecision> slowProbeAttempt = breaker.acquire(slowId, POLICY).toCompletableFuture();
        clock.advance(Duration.ofSeconds(2)); // > maxStateStaleness (1s) while probe lease is still unexpired (30s)
        SharedCircuitSnapshot slowHalfOpen = new SharedCircuitSnapshot(SharedCircuitStatus.HALF_OPEN, 2L, 2L, Instant.MIN);
        SharedCircuitProbe slowLeased = new SharedCircuitProbe(2L, 0, "tok-slow", clock.instant().plusSeconds(30));
        store.state = slowHalfOpen;
        store.probes.put(0, slowLeased);
        store.pendingProbes.get(1).complete(new SharedCircuitProbeDecision(slowHalfOpen, Optional.of(slowLeased), clock.instant()));

        assertInstanceOf(CircuitDecision.Unavailable.class, slowProbeAttempt.join());
        assertEquals(2, store.neutralProbeCompletions);
        assertTrue(store.probes.isEmpty(), "Delayed undelivered probe slot should be released neutrally");
    }

    @Test
    void delayedAuthoritativeClosedCannotBreachDrainFenceAndColdPolicyValidationExpires() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-30T15:00:00Z"));
        InMemorySharedCircuitStateStore store = new InMemorySharedCircuitStateStore(clock);
        SharedCircuitBreaker breaker = new SharedCircuitBreaker(
            store, clock, Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(3),
            CircuitBreakerListener.NOOP);

        // 1. Pre-call observedAt=t0 arrives after cache fence (t0 + 2.5s) while HELD exists in store:
        //    must NOT appear fresh as CLOSED!
        Instant startedAt = clock.instant();
        clock.advance(Duration.ofMillis(500));
        store.placeMaintenanceHold(
            IDENTITY,
            new SharedCircuitHoldRequest("hold-1", "ops", "cutover", Duration.ofSeconds(60)),
            clock.instant()).toCompletableFuture().join();
        clock.advance(Duration.ofSeconds(2)); // t0 + 2.5s (> startedAt + 1s staleness)
        breaker.observeAuthoritativeState(IDENTITY, SharedCircuitSnapshot.closed(), startedAt);
        assertTrue(breaker.checkMaintenanceHold(IDENTITY).toCompletableFuture().join().isPresent(),
            "Delayed authoritative CLOSED stamped at t0 must not be fresh at t0+2.5s");

        // 2. Same-version authoritative CLOSED must NOT un-invalidate an explicitly invalidated entry.
        CircuitIdentity invId = new CircuitIdentity("inv-target");
        breaker.observeAuthoritativeState(invId, SharedCircuitSnapshot.closed(), clock.instant());
        breaker.invalidate(invId);
        breaker.observeAuthoritativeState(invId, SharedCircuitSnapshot.closed(), clock.instant());
        store.placeMaintenanceHold(
            invId,
            new SharedCircuitHoldRequest("hold-inv", "ops", "cutover", Duration.ofSeconds(60)),
            clock.instant()).toCompletableFuture().join();
        assertTrue(breaker.checkMaintenanceHold(invId).toCompletableFuture().join().isPresent(),
            "Same-version observeAuthoritativeState must not re-freshen an invalidated entry");

        // 3. Cold policy validation expires after maxStateStaleness even under continuous checkMaintenanceHold traffic.
        CircuitIdentity policyId = new CircuitIdentity("policy-bound");
        CircuitPolicy policyA = POLICY;
        CircuitPolicy policyB = new CircuitPolicy(
            CircuitScope.SHARED_DEPENDENCY, 9, Duration.ofMinutes(2), Duration.ofSeconds(30), 2,
            Duration.ofSeconds(1), Duration.ofSeconds(30));
        assertInstanceOf(CircuitDecision.Permitted.class, decision(breaker.acquire(policyId, policyA)));
        // Another replica binds policyB via reactive write.
        store.recordHealthFailures(policyId, policyB, 1, clock.instant()).toCompletableFuture().join();
        // Advance past maxStateStaleness and keep identityStates fresh via policy-free checkMaintenanceHold.
        clock.advance(Duration.ofSeconds(2));
        assertTrue(breaker.checkMaintenanceHold(policyId).toCompletableFuture().join().isEmpty());
        // acquire(policyId, policyA) MUST re-validate against store and fail closed (Unavailable) on mismatch!
        assertInstanceOf(CircuitDecision.Unavailable.class, decision(breaker.acquire(policyId, policyA)));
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
        private final List<CompletableFuture<SharedCircuitProbeDecision>> pendingProbes = new ArrayList<>();
        private final List<CompletableFuture<SharedCircuitSnapshot>> pendingFailureWrites = new ArrayList<>();
        private final List<Instant> observedFailureTimes = new ArrayList<>();
        private int reads;
        private int failureWrites;
        private int neutralProbeCompletions;
        private boolean failReads;
        private boolean holdReads;
        private boolean holdProbes;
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
        public synchronized CompletionStage<SharedCircuitSnapshot> readState(CircuitIdentity identity, Instant now) {
            return read(identity, POLICY);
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
            if (holdProbes) {
                CompletableFuture<SharedCircuitProbeDecision> pending = new CompletableFuture<>();
                pendingProbes.add(pending);
                return pending;
            }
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
            if (outcome == CircuitOutcome.NEUTRAL) {
                neutralProbeCompletions++;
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
