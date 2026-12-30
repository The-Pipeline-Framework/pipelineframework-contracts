package org.pipelineframework.runtime.core.resilience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class InMemorySharedCircuitStateStoreTest {
    private static final CircuitIdentity IDENTITY = new CircuitIdentity("orders-db");
    private static final CircuitPolicy POLICY = new CircuitPolicy(
        CircuitScope.SHARED_DEPENDENCY, 1, Duration.ofMinutes(1), Duration.ofSeconds(10), 1,
        Duration.ofSeconds(1), Duration.ofSeconds(30));

    @Test
    void maintenanceHoldStrictlySuppressesHalfOpenProbesAndFencesPreHoldCompletions() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-30T15:00:00Z"));
        InMemorySharedCircuitStateStore store = new InMemorySharedCircuitStateStore(clock);
        List<CircuitStateTransition> transitions = new CopyOnWriteArrayList<>();
        SharedCircuitBreaker replicaA = new SharedCircuitBreaker(
            store, clock, Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(3),
            (id, scope, transition) -> transitions.add(transition));
        SharedCircuitBreaker replicaB = new SharedCircuitBreaker(
            store, clock, Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(3),
            CircuitBreakerListener.NOOP);

        // Open circuit reactively and enter HALF_OPEN with an in-flight probe.
        CircuitPermit initial = ((CircuitDecision.Permitted) replicaA.acquire(IDENTITY, POLICY).toCompletableFuture().join()).permit();
        initial.healthFailure().toCompletableFuture().join();
        clock.advance(Duration.ofSeconds(11));
        CircuitPermit halfOpenProbe = ((CircuitDecision.Permitted) replicaA.acquire(IDENTITY, POLICY).toCompletableFuture().join()).permit();

        // Place proactive maintenance hold while HALF_OPEN.
        Instant heldAt = clock.instant();
        SharedCircuitSnapshot held = store.placeMaintenanceHold(
            IDENTITY,
            new SharedCircuitHoldRequest("hold-1", "cutover-bot", "pg-upgrade", Duration.ofSeconds(60)),
            heldAt).toCompletableFuture().join();
        assertEquals(SharedCircuitStatus.HELD, held.status());
        assertEquals(heldAt.plusSeconds(60), held.openUntil());
        replicaA.observeAuthoritativeState(IDENTITY, held);
        replicaB.invalidate(IDENTITY);

        // Late completion from pre-hold HALF_OPEN probe must NOT flip HELD back to CLOSED or OPEN.
        halfOpenProbe.succeed().toCompletableFuture().join();
        assertEquals(SharedCircuitStatus.HELD, store.readState(IDENTITY, clock.instant()).toCompletableFuture().join().status());

        // Direct acquireHalfOpenProbe race must strictly grant 0 probes during hold.
        SharedCircuitProbeDecision probeDecision = store.acquireHalfOpenProbe(
            IDENTITY, POLICY, "stale-worker", clock.instant()).toCompletableFuture().join();
        assertFalse(probeDecision.permitted());
        assertEquals(SharedCircuitStatus.HELD, probeDecision.snapshot().status());

        // Both replicas reject with MAINTENANCE_HOLD and bounded recheck notBefore <= expiresAt.
        clock.advance(Duration.ofSeconds(2));
        for (SharedCircuitBreaker breaker : List.of(replicaA, replicaB)) {
            CircuitDecision decision = breaker.acquire(IDENTITY, POLICY).toCompletableFuture().join();
            CircuitDecision.Rejected rejected = assertInstanceOf(CircuitDecision.Rejected.class, decision);
            assertEquals(CircuitOpenReason.MAINTENANCE_HOLD, rejected.open().reason());
            assertTrue(rejected.open().isMaintenanceHold());
            assertFalse(rejected.open().notBefore().isAfter(heldAt.plusSeconds(60)));
            assertFalse(rejected.open().notBefore().isBefore(clock.instant().plusSeconds(3)));
        }
        assertTrue(transitions.contains(CircuitStateTransition.HALF_OPEN_TO_HELD));
    }

    @Test
    void cachedHoldExpiryReReadsAuthoritativelyAndRespectsRenewal() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-30T15:00:00Z"));
        InMemorySharedCircuitStateStore store = new InMemorySharedCircuitStateStore(clock);
        SharedCircuitBreaker replicaB = new SharedCircuitBreaker(
            store, clock, Duration.ofSeconds(5), Duration.ofSeconds(1), Duration.ofSeconds(3),
            CircuitBreakerListener.NOOP);

        Instant t0 = clock.instant();
        store.placeMaintenanceHold(
            IDENTITY,
            new SharedCircuitHoldRequest("hold-1", "cutover-bot", "pg-upgrade", Duration.ofSeconds(30)),
            t0).toCompletableFuture().join();

        // Replica B caches HELD (expires at t0 + 30s) with 5s staleness window.
        clock.advance(Duration.ofSeconds(29));
        assertInstanceOf(CircuitDecision.Rejected.class, replicaB.acquire(IDENTITY, POLICY).toCompletableFuture().join());
        assertTrue(replicaB.checkMaintenanceHold(IDENTITY).toCompletableFuture().join().isPresent());

        // Cutover automation renews same holdId to t0 + 89s before original expiry.
        SharedCircuitSnapshot renewed = store.placeMaintenanceHold(
            IDENTITY,
            new SharedCircuitHoldRequest("hold-1", "cutover-bot", "pg-upgrade-extended", Duration.ofSeconds(60)),
            clock.instant()).toCompletableFuture().join();
        assertEquals(t0, renewed.hold().orElseThrow().heldAt());
        assertEquals(t0.plusSeconds(89), renewed.openUntil());

        // Advance past original expiry (t0 + 31s) while Replica B's 5s cache would still be "fresh".
        // Replica B MUST re-read authoritatively and continue rejecting!
        clock.advance(Duration.ofSeconds(2));
        CircuitDecision afterOriginalExpiry = replicaB.acquire(IDENTITY, POLICY).toCompletableFuture().join();
        CircuitDecision.Rejected rejected = assertInstanceOf(CircuitDecision.Rejected.class, afterOriginalExpiry);
        assertEquals(CircuitOpenReason.MAINTENANCE_HOLD, rejected.open().reason());
        assertTrue(replicaB.checkMaintenanceHold(IDENTITY).toCompletableFuture().join().isPresent());

        // Advance past renewed expiry (t0 + 90s): fail-safe automatic release -> CLOSED.
        clock.advance(Duration.ofSeconds(59));
        assertInstanceOf(CircuitDecision.Permitted.class, replicaB.acquire(IDENTITY, POLICY).toCompletableFuture().join());
        assertTrue(replicaB.checkMaintenanceHold(IDENTITY).toCompletableFuture().join().isEmpty());
    }

    @Test
    void coldCircuitHoldPreservesUnboundPolicyFingerprintAndAllowsReactiveTrafficAfterRelease() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-30T15:00:00Z"));
        InMemorySharedCircuitStateStore store = new InMemorySharedCircuitStateStore(clock);

        // Place hold on a cold circuit before any reactive traffic touched it.
        SharedCircuitSnapshot held = store.placeMaintenanceHold(
            IDENTITY,
            new SharedCircuitHoldRequest("hold-cold", "ops", "rotation", Duration.ofSeconds(30)),
            clock.instant()).toCompletableFuture().join();
        assertEquals(SharedCircuitStatus.HELD, held.status());

        // Reactive read with any valid policy succeeds (no fingerprint mismatch).
        assertEquals(SharedCircuitStatus.HELD, store.read(IDENTITY, POLICY, clock.instant()).toCompletableFuture().join().status());

        // Explicit release is idempotent and allows subsequent reactive traffic + immediate re-hold.
        SharedCircuitSnapshot released = store.releaseMaintenanceHold(
            IDENTITY, Optional.of("hold-cold"), clock.instant()).toCompletableFuture().join();
        assertEquals(SharedCircuitStatus.CLOSED, released.status());
        assertTrue(released.hold().isEmpty());

        SharedCircuitSnapshot releasedAgain = store.releaseMaintenanceHold(
            IDENTITY, Optional.of("hold-cold"), clock.instant()).toCompletableFuture().join();
        assertEquals(SharedCircuitStatus.CLOSED, releasedAgain.status());
        assertEquals(released.version(), releasedAgain.version());

        // Reactive write binds policy fingerprint cleanly.
        SharedCircuitSnapshot opened = store.recordHealthFailures(IDENTITY, POLICY, 1, clock.instant())
            .toCompletableFuture().join();
        assertEquals(SharedCircuitStatus.OPEN, opened.status());

        // Immediate re-hold supersedes OPEN and preserves policy fingerprint.
        SharedCircuitSnapshot reheld = store.placeMaintenanceHold(
            IDENTITY,
            new SharedCircuitHoldRequest("hold-2", "ops", "second-pass", Duration.ofSeconds(30)),
            clock.instant()).toCompletableFuture().join();
        assertEquals(SharedCircuitStatus.HELD, reheld.status());
        assertTrue(reheld.epoch() > opened.epoch());
        assertEquals(SharedCircuitStatus.HELD, store.read(IDENTITY, POLICY, clock.instant()).toCompletableFuture().join().status());
    }

    @Test
    void conflictingHoldAndMismatchedReleaseFailClosed() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-30T15:00:00Z"));
        InMemorySharedCircuitStateStore store = new InMemorySharedCircuitStateStore(clock);

        store.placeMaintenanceHold(
            IDENTITY,
            new SharedCircuitHoldRequest("hold-A", "operator-a", "upgrade", Duration.ofSeconds(45)),
            clock.instant()).toCompletableFuture().join();

        CompletionException holdConflict = assertThrows(CompletionException.class, () ->
            store.placeMaintenanceHold(
                IDENTITY,
                new SharedCircuitHoldRequest("hold-B", "operator-b", "other", Duration.ofSeconds(15)),
                clock.instant()).toCompletableFuture().join());
        assertInstanceOf(SharedCircuitHoldConflictException.class, holdConflict.getCause());

        CompletionException releaseConflict = assertThrows(CompletionException.class, () ->
            store.releaseMaintenanceHold(IDENTITY, Optional.of("hold-B"), clock.instant())
                .toCompletableFuture().join());
        assertInstanceOf(SharedCircuitHoldConflictException.class, releaseConflict.getCause());

        // Force release (Optional.empty()) succeeds cleanly.
        SharedCircuitSnapshot forced = store.releaseMaintenanceHold(IDENTITY, Optional.empty(), clock.instant())
            .toCompletableFuture().join();
        assertEquals(SharedCircuitStatus.CLOSED, forced.status());
    }

    @Test
    void concurrentWorkersObserveZeroLeakedPermitsDuringActiveHold() throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-30T15:00:00Z"));
        InMemorySharedCircuitStateStore store = new InMemorySharedCircuitStateStore(clock);
        store.placeMaintenanceHold(
            IDENTITY,
            new SharedCircuitHoldRequest("hold-conc", "automation", "cutover", Duration.ofSeconds(60)),
            clock.instant()).toCompletableFuture().join();

        int workers = 8;
        int attemptsPerWorker = 50;
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        CountDownLatch ready = new CountDownLatch(workers);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger permitsGranted = new AtomicInteger();
        AtomicInteger maintenanceRejections = new AtomicInteger();
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < workers; i++) {
                SharedCircuitBreaker breaker = new SharedCircuitBreaker(
                    store, clock, Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(3),
                    CircuitBreakerListener.NOOP);
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    for (int j = 0; j < attemptsPerWorker; j++) {
                        CircuitDecision decision = breaker.acquire(IDENTITY, POLICY).toCompletableFuture().join();
                        if (decision instanceof CircuitDecision.Permitted) {
                            permitsGranted.incrementAndGet();
                        } else if (decision instanceof CircuitDecision.Rejected rejected
                            && rejected.open().reason() == CircuitOpenReason.MAINTENANCE_HOLD) {
                            maintenanceRejections.incrementAndGet();
                        }
                    }
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            for (Future<?> future : futures) {
                future.get(5, TimeUnit.SECONDS);
            }
            assertEquals(0, permitsGranted.get());
            assertEquals(workers * attemptsPerWorker, maintenanceRejections.get());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void executionScopeCircuitIdentityIsCollisionFreeAndParsesStrictly() {
        CircuitIdentity normal = CircuitIdentity.forExecutionScope("tenant-a", "orders");
        assertEquals("execution:tenant-a:orders", normal.value());
        assertEquals(Optional.of(new CircuitIdentity.ExecutionScope("tenant-a", "orders")),
            CircuitIdentity.parseExecutionScope(normal));

        CircuitIdentity leftColon = CircuitIdentity.forExecutionScope("a:b", "c");
        CircuitIdentity rightColon = CircuitIdentity.forExecutionScope("a", "b:c");
        assertFalse(leftColon.equals(rightColon));
        assertEquals(Optional.of(new CircuitIdentity.ExecutionScope("a:b", "c")),
            CircuitIdentity.parseExecutionScope(leftColon));
        assertEquals(Optional.of(new CircuitIdentity.ExecutionScope("a", "b:c")),
            CircuitIdentity.parseExecutionScope(rightColon));

        CircuitIdentity escapedColon = CircuitIdentity.forExecutionScope("a%3Ab", "c");
        assertFalse(escapedColon.equals(leftColon));
        assertEquals(Optional.of(new CircuitIdentity.ExecutionScope("a%3Ab", "c")),
            CircuitIdentity.parseExecutionScope(escapedColon));

        CircuitIdentity escapedPercent = CircuitIdentity.forExecutionScope("a%25", "b");
        CircuitIdentity literalPercent = CircuitIdentity.forExecutionScope("a%", "b");
        assertFalse(escapedPercent.equals(literalPercent));
        assertEquals(Optional.of(new CircuitIdentity.ExecutionScope("a%25", "b")),
            CircuitIdentity.parseExecutionScope(escapedPercent));

        assertTrue(CircuitIdentity.parseExecutionScope(new CircuitIdentity("orders-db")).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> CircuitIdentity.forExecutionScope(" ", "orders"));
        assertThrows(IllegalArgumentException.class, () -> CircuitIdentity.forExecutionScope("tenant-a", " "));
        assertThrows(IllegalArgumentException.class, () -> CircuitIdentity.parseExecutionScope(new CircuitIdentity("execution:a:b:c")));
        assertThrows(IllegalArgumentException.class, () -> CircuitIdentity.parseExecutionScope(new CircuitIdentity("execution:a%2F:b")));
        assertThrows(IllegalArgumentException.class, () -> CircuitIdentity.parseExecutionScope(new CircuitIdentity("execution: tenant-a :orders")));
    }

    @Test
    void blankExpectedHoldIdSubMillisecondTtlAndCumulativeRenewalBreachFailClosed() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-30T15:00:00Z"));
        InMemorySharedCircuitStateStore store = new InMemorySharedCircuitStateStore(clock);

        // Sub-millisecond TTL is rejected at request construction.
        assertThrows(IllegalArgumentException.class, () -> new SharedCircuitHoldRequest(
            "hold-tiny", "ops", "cutover", Duration.ofNanos(500_000)));

        // Place hold with cumulative duration cap of 60s and initial TTL of 40s.
        store.placeMaintenanceHold(
            IDENTITY,
            new SharedCircuitHoldRequest("hold-cap", "ops", "cutover", Duration.ofSeconds(40),
                Optional.of(Duration.ofSeconds(60))),
            clock.instant()).toCompletableFuture().join();

        // Blank expectedHoldId MUST fail closed, never downgrade to force-release!
        CompletionException blankRelease = assertThrows(CompletionException.class, () ->
            store.releaseMaintenanceHold(IDENTITY, Optional.of("   "), clock.instant())
                .toCompletableFuture().join());
        assertInstanceOf(IllegalArgumentException.class, blankRelease.getCause());
        assertEquals(SharedCircuitStatus.HELD, store.readState(IDENTITY, clock.instant()).toCompletableFuture().join().status());

        // Renewal at T+30s with TTL=40s would extend to T+70s > T+60s cap -> rejected!
        clock.advance(Duration.ofSeconds(30));
        CompletionException overCap = assertThrows(CompletionException.class, () ->
            store.placeMaintenanceHold(
                IDENTITY,
                new SharedCircuitHoldRequest("hold-cap", "ops", "cutover", Duration.ofSeconds(40),
                    Optional.of(Duration.ofSeconds(60))),
                clock.instant()).toCompletableFuture().join());
        assertInstanceOf(IllegalArgumentException.class, overCap.getCause());

        // Renewal within T+60s cap succeeds cleanly (T+30s + 30s = T+60s).
        SharedCircuitSnapshot renewed = store.placeMaintenanceHold(
            IDENTITY,
            new SharedCircuitHoldRequest("hold-cap", "ops", "cutover", Duration.ofSeconds(30),
                Optional.of(Duration.ofSeconds(60))),
            clock.instant()).toCompletableFuture().join();
        assertEquals(Instant.parse("2026-12-30T15:01:00Z"), renewed.openUntil());

        // Subsequent 4-arg renewal (omitting maxCumulativeDuration) MUST still honour the persisted T+60s ceiling.
        clock.advance(Duration.ofSeconds(10));
        CompletionException uncappedRenewal = assertThrows(CompletionException.class, () ->
            store.placeMaintenanceHold(
                IDENTITY,
                new SharedCircuitHoldRequest("hold-cap", "ops", "cutover", Duration.ofSeconds(30)),
                clock.instant()).toCompletableFuture().join());
        assertInstanceOf(IllegalArgumentException.class, uncappedRenewal.getCause());

        // Fenced HELD read/acquireHalfOpenProbe on cold held circuit does NOT bind fingerprint prematurely.
        CircuitPolicy altPolicy = new CircuitPolicy(
            CircuitScope.SHARED_DEPENDENCY, 5, Duration.ofMinutes(2), Duration.ofSeconds(20), 2,
            Duration.ofSeconds(2), Duration.ofSeconds(45));
        assertFalse(store.acquireHalfOpenProbe(IDENTITY, POLICY, "w1", clock.instant())
            .toCompletableFuture().join().permitted());
        assertEquals(SharedCircuitStatus.HELD,
            store.read(IDENTITY, altPolicy, clock.instant()).toCompletableFuture().join().status());
    }

    @Test
    void failureWindowUsesExactTimestampsWithoutBucketBoundaryUnderCounting() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-30T15:00:00.900Z"));
        InMemorySharedCircuitStateStore store = new InMemorySharedCircuitStateStore(clock);
        CircuitPolicy twoInSixty = new CircuitPolicy(
            CircuitScope.SHARED_DEPENDENCY, 2, Duration.ofSeconds(60), Duration.ofSeconds(10), 1,
            Duration.ofSeconds(1), Duration.ofSeconds(30));

        SharedCircuitSnapshot first = store.recordHealthFailures(IDENTITY, twoInSixty, 1, clock.instant())
            .toCompletableFuture().join();
        assertEquals(SharedCircuitStatus.CLOSED, first.status());

        // 59.2s later is strictly within the 60s window (even across a 1s bucket boundary).
        clock.advance(Duration.ofMillis(59_200));
        SharedCircuitSnapshot second = store.recordHealthFailures(IDENTITY, twoInSixty, 1, clock.instant())
            .toCompletableFuture().join();
        assertEquals(SharedCircuitStatus.OPEN, second.status());

        // Failures strictly outside the 60s window still expire cleanly.
        CircuitIdentity separate = new CircuitIdentity("separate-db");
        store.recordHealthFailures(separate, twoInSixty, 1, clock.instant()).toCompletableFuture().join();
        clock.advance(Duration.ofMillis(60_001));
        SharedCircuitSnapshot afterExpiry = store.recordHealthFailures(separate, twoInSixty, 1, clock.instant())
            .toCompletableFuture().join();
        assertEquals(SharedCircuitStatus.CLOSED, afterExpiry.status());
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
