package org.pipelineframework.runtime.core.resilience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Optional;
import java.util.concurrent.CompletionStage;
import org.junit.jupiter.api.Test;

class ScopeRoutingCircuitBreakerTest {

    @Test
    void forwardsMaintenanceHoldHooksThroughDecoratorImplementingSupportInterface() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-30T15:00:00Z"), ZoneId.of("UTC"));
        InMemorySharedCircuitStateStore store = new InMemorySharedCircuitStateStore(clock);
        SharedCircuitBreaker shared = new SharedCircuitBreaker(
            store, clock, Duration.ofSeconds(5), Duration.ofSeconds(1), Duration.ofSeconds(3),
            CircuitBreakerListener.NOOP);
        DecoratingSharedBreaker decorator = new DecoratingSharedBreaker(shared);
        ScopeRoutingCircuitBreaker router = new ScopeRoutingCircuitBreaker(new InMemoryCircuitBreaker(clock), decorator);
        CircuitIdentity id = new CircuitIdentity("orders-db");

        assertTrue(router.checkMaintenanceHold(id).toCompletableFuture().join().isEmpty());

        SharedCircuitSnapshot held = store.placeMaintenanceHold(
            id,
            new SharedCircuitHoldRequest("hold-1", "ops", "cutover", Duration.ofSeconds(30)),
            clock.instant()).toCompletableFuture().join();
        router.observeAuthoritativeState(id, held);

        CircuitDecision decision = router.checkMaintenanceHold(id).toCompletableFuture().join().orElseThrow();
        CircuitDecision.Rejected rejected = assertInstanceOf(CircuitDecision.Rejected.class, decision);
        assertEquals(CircuitOpenReason.MAINTENANCE_HOLD, rejected.open().reason());

        store.releaseMaintenanceHold(id, Optional.of("hold-1"), clock.instant()).toCompletableFuture().join();
        router.invalidateShared(id);
        assertTrue(router.checkMaintenanceHold(id).toCompletableFuture().join().isEmpty());

        // Verify the 3-arg observeAuthoritativeState preserves pre-call observedAt through decorators.
        // Use a fresh identity so version ordering cannot mask timestamp loss: if the decorator fell
        // back to the 2-arg overload, CLOSED would be cached fresh at clock.instant() and hide HELD.
        CircuitIdentity freshId = new CircuitIdentity("orders-db-stale");
        Instant staleObservedAt = clock.instant().minusSeconds(10);
        store.placeMaintenanceHold(
            freshId,
            new SharedCircuitHoldRequest("hold-2", "ops", "cutover-2", Duration.ofSeconds(30)),
            clock.instant()).toCompletableFuture().join();
        router.observeAuthoritativeState(freshId, SharedCircuitSnapshot.closed(), staleObservedAt);
        CircuitDecision afterStaleObservation = router.checkMaintenanceHold(freshId).toCompletableFuture().join().orElseThrow();
        assertEquals(
            CircuitOpenReason.MAINTENANCE_HOLD,
            assertInstanceOf(CircuitDecision.Rejected.class, afterStaleObservation).open().reason());
    }

    private static final class DecoratingSharedBreaker implements CircuitBreaker, SharedCircuitMaintenanceSupport {
        private final SharedCircuitBreaker delegate;

        private DecoratingSharedBreaker(SharedCircuitBreaker delegate) {
            this.delegate = delegate;
        }

        @Override
        public CompletionStage<CircuitDecision> acquire(CircuitIdentity identity, CircuitPolicy policy) {
            return delegate.acquire(identity, policy);
        }

        @Override
        public CompletionStage<Optional<CircuitDecision>> checkMaintenanceHold(CircuitIdentity identity) {
            return delegate.checkMaintenanceHold(identity);
        }

        @Override
        public void observeAuthoritativeState(
            CircuitIdentity identity,
            SharedCircuitSnapshot snapshot,
            Instant observedAt
        ) {
            delegate.observeAuthoritativeState(identity, snapshot, observedAt);
        }

        @Override
        public void observeAuthoritativeState(CircuitIdentity identity, SharedCircuitSnapshot snapshot) {
            delegate.observeAuthoritativeState(identity, snapshot);
        }

        @Override
        public void invalidateShared(CircuitIdentity identity) {
            delegate.invalidateShared(identity);
        }
    }
}
